package com.anuj.obsidian.ui.visualizer

import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

fun DrawScope.renderObsidianVisualizer(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    progressFraction: Float = 0f,
    performanceMode: String = "smooth_60",
    scratchPad: VisualizerScratchPad
) {
    if (!alpha.isFinite() || alpha <= 0.001f || size.width <= 1f || size.height <= 1f) return
    val normMode = performanceMode.trim().lowercase()
    if (normMode == "disabled") return

    scratchPad.isPotatoMode = normMode == "potato"
    scratchPad.isLowPowerMode = normMode == "potato" || normMode == "ultra_low_power" || normMode == "low_30" || normMode == "minimalist"
    scratchPad.detailScale = when (normMode) {
        "potato" -> 0.30f
        "minimalist" -> 0.25f
        "ultra_low_power", "low_30" -> 0.50f
        else -> 1.0f
    }

    val clampedAlpha = alpha.coerceIn(0f, 1f)
    try {
        val snapshot = scratchPad.snapshotScratch
        HardwareVisualizerBuffer.readSnapshotInto(snapshot)
        val center = Offset(size.width / 2f, size.height / 2f)
        val alpha = clampedAlpha
        if (normMode == "minimalist") {
            renderMinimalAmbient(preset, time, isPlaying, alpha, snapshot, scratchPad)
            return
        }
        when (preset.category) {
            VisualizerCategory.SPECTRUM_BARS -> renderSpectrumBars(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CIRCULAR_RADIAL -> renderCircularRadial(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.WAVEFORMS_CURVES -> renderWaveforms(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.PARTICLES_CONSTELLATIONS -> renderParticles(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.RETRO_NEON -> renderRetroNeon(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.AUDIOPHILE_ANALOG -> renderAnalogMeter(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SACRED_GEOMETRY -> renderSacredGeometry(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.OBSIDIAN_MILKDROP -> renderMilkdrop(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SUPER_REALISTIC_3D -> {
                when (kotlin.math.abs(preset.id) % 5) {
                    0 -> draw3DTesseractCube(preset, size, center, snapshot, scratchPad)
                    1 -> draw3DAudioSphere(preset, size, center, snapshot, scratchPad)
                    2 -> draw3DEqualizerPillarField(preset, size, center, snapshot, scratchPad)
                    3 -> draw3DHyperdriveStarWarp(preset, size, center, snapshot, scratchPad)
                    else -> drawSuperRealistic3D(preset, size, center, snapshot, scratchPad)
                }
            }
            VisualizerCategory.OBSIDIAN_FLUID -> drawObsidianFluid(preset, size, center, snapshot, scratchPad)
            VisualizerCategory.GEOMETRIC_KALEIDO -> renderGeometricKaleido(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.COSMIC_NEBULA -> renderCosmicNebula(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.DIGITAL_MATRIX -> renderDigitalMatrix(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.ORGANIC_PLASMA -> renderOrganicPlasma(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.HARMONIC_RINGS -> renderHarmonicRings(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.MINIMAL_AMBIENT -> renderMinimalAmbient(preset, time, isPlaying, alpha, snapshot, scratchPad)
            
            VisualizerCategory.TUNNEL_ZOOM_WARP -> renderTunnelZoomWarp(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.ROTATING_STARFIELD -> renderRotatingStarfield(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.VORONOI_CELLULAR -> renderVoronoiCellular(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.FLAME_FIRE_FRACTAL -> renderFlameFireFractal(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.WATER_SURFACE_RIPPLE -> renderWaterSurfaceRipple(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.STROBING_GRID_TESSERACT -> renderStrobingGridTesseract(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SPIRAL_GALAXY_ARMS -> renderSpiralGalaxyArms(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.LISSAJOUS_PERSISTENCE -> renderLissajousPersistence(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.RORSCHACH_BUTTERFLY -> renderRorschachButterfly(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.BEAT_FLASH_BLOOM -> renderBeatFlashBloom(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.AURORA_PLASMA_CURTAINS -> renderAuroraPlasmaCurtains(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SACRED_MANDALA_MORPH -> renderSacredMandalaMorph(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.QUANTUM_INTERFERENCE -> renderQuantumInterference(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.ELECTRIC_TESLA_LIGHTNING -> renderElectricTeslaLightning(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CRYSTAL_PRISM_DISPERSION -> renderCrystalPrismDispersion(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.BLACK_HOLE_ACCRETION -> renderBlackHoleAccretion(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.MOBIUS_SOUNDWAVE_RIBBON -> renderMobiusSoundwaveRibbon(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SONAR_RADAR_SWEEP -> renderSonarRadarSweep(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CYBER_SPIROGRAPH_LASER -> renderCyberSpirographLaser(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CHLADNI_ACOUSTIC_PLATE -> renderChladniAcousticPlate(preset, time, isPlaying, alpha, snapshot, scratchPad)

            // 16 New Rendering Algorithms Dispatch
            VisualizerCategory.MANDELBROT_JULIA_ZOOM -> renderMandelbrotJuliaZoom(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.DNA_HELIX_ROTATION -> renderDnaHelixRotation(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.WIREFRAME_TERRAIN_FLYOVER -> renderWireframeTerrainFlyover(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.MOIRE_INTERFERENCE_RINGS -> renderMoireInterferenceRings(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.LIQUID_CHROME_MORPH -> renderLiquidChromeMorph(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.BEAT_FIREWORKS_BURST -> renderBeatFireworksBurst(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CELLULAR_AUTOMATON_LIFE -> renderCellularAutomatonLife(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.CIRCUIT_BOARD_PULSE -> renderCircuitBoardPulse(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SOLAR_FLARE_PLASMA -> renderSolarFlarePlasma(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.STAINED_GLASS_SHATTER -> renderStainedGlassShatter(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.WORMHOLE_PORTAL_RING -> renderWormholePortalRing(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.NEURAL_NETWORK_PULSE -> renderNeuralNetworkPulse(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.INK_DROP_DIFFUSION -> renderInkDropDiffusion(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.VIBRATING_STRING_HARMONICS -> renderVibratingStringHarmonics(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.ORIGAMI_GEOMETRIC_UNFOLD -> renderOrigamiGeometricUnfold(preset, time, isPlaying, alpha, snapshot, scratchPad)
            VisualizerCategory.SUPERNOVA_RADIAL_BURST -> renderSupernovaRadialBurst(preset, time, isPlaying, alpha, snapshot, scratchPad)
        }
    } catch (e: Throwable) {
        // Fail-safe protection against any arithmetic or draw exceptions
        runCatching {
            val fallbackSnap = scratchPad.snapshotScratch
            HardwareVisualizerBuffer.readSnapshotInto(fallbackSnap)
            renderSpectrumBars(preset, time, isPlaying, clampedAlpha, fallbackSnap, scratchPad)
        }
    }
}

// 1. Spectrum Bars
private fun DrawScope.renderSpectrumBars(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    if (snapshot.fftMagnitudes.isEmpty()) return
    val step = if (scratchPad.isPotatoMode) 3 else if (scratchPad.isLowPowerMode) 2 else 1
    val visibleCount = ((snapshot.fftMagnitudes.size + step - 1) / step).coerceAtLeast(1)
    val barWidth = size.width / visibleCount
    val gap = 2f.dp.toPx().coerceAtMost(barWidth * 0.35f)
    var drawIdx = 0
    var i = 0
    while (i < snapshot.fftMagnitudes.size) {
        val h = (snapshot.fftMagnitudes[i] * size.height * preset.sensitivity).coerceAtMost(size.height)
        val color = if (drawIdx % 2 == 0) preset.primaryColor else preset.secondaryColor
        drawRect(
            color.copy(alpha = alpha),
            topLeft = Offset(drawIdx * barWidth, size.height - h),
            size = Size((barWidth - gap).coerceAtLeast(1f), h)
        )
        drawIdx++
        i += step
    }
}

// 2. Circular Radial
private fun DrawScope.renderCircularRadial(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val baseR = minOf(size.width, size.height) * 0.25f
    val mags = snapshot.fftMagnitudes
    if (mags.isEmpty()) return
    val step = if (scratchPad.isLowPowerMode) 2 else 1
    scratchPad.scratchPath1.reset()
    var first = true
    var i = 0
    while (i <= mags.size) {
        val idx = i % mags.size
        val angle = (i * 2 * Math.PI / mags.size).toFloat() + time * preset.motionSpeed
        val r = baseR + mags[idx] * 100f.dp.toPx() * preset.sensitivity
        val x = center.x + kotlin.math.cos(angle) * r
        val y = center.y + kotlin.math.sin(angle) * r
        if (first) {
            scratchPad.scratchPath1.moveTo(x, y)
            first = false
        } else {
            scratchPad.scratchPath1.lineTo(x, y)
        }
        i += step
    }
    scratchPad.scratchPath1.close()
    drawPath(scratchPad.scratchPath1, color = preset.primaryColor.copy(alpha = alpha), style = scratchPad.getStroke(2f.dp.toPx()))
}

// 3. Waveforms & Oscilloscopes
private fun DrawScope.renderWaveforms(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val midY = size.height * 0.55f
    val step = if (scratchPad.isPotatoMode) 12 else if (scratchPad.isLowPowerMode) 8 else 5
    scratchPad.scratchPath1.reset()
    scratchPad.scratchPath2.reset()

    var first = true
    val waveLen = snapshot.waveform.size
    if (waveLen <= 0) return
    for (x in 0..size.width.toInt() step step) {
        val xNorm = x / size.width
        val sampleIdx1 = (xNorm * (waveLen - 1)).toInt().coerceIn(0, waveLen - 1)
        val sampleIdx2 = ((1f - xNorm) * (waveLen - 1)).toInt().coerceIn(0, waveLen - 1)

        val s1 = if (isPlaying) snapshot.waveform[sampleIdx1] * preset.sensitivity else sin(time * 3f + xNorm * 10f).toFloat() * 0.05f
        val s2 = if (isPlaying) snapshot.waveform[sampleIdx2] * preset.sensitivity else cos(time * 2f - xNorm * 7f).toFloat() * 0.04f

        val y1 = midY + s1 * (size.height * 0.28f)
        val y2 = midY + s2 * (size.height * 0.20f)

        if (first) {
            scratchPad.scratchPath1.moveTo(x.toFloat(), y1)
            scratchPad.scratchPath2.moveTo(x.toFloat(), y2)
            first = false
        } else {
            scratchPad.scratchPath1.lineTo(x.toFloat(), y1)
            scratchPad.scratchPath2.lineTo(x.toFloat(), y2)
        }
    }

    drawPath(scratchPad.scratchPath1, preset.primaryColor.copy(alpha = alpha * 0.9f), style = scratchPad.getStroke(2.5.dp.toPx()))
    if (!scratchPad.isPotatoMode) {
        drawPath(scratchPad.scratchPath2, preset.secondaryColor.copy(alpha = alpha * 0.65f), style = scratchPad.getStroke(1.6.dp.toPx()))
    }
}

// 4. Particles & Constellations
private fun DrawScope.renderParticles(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val scaledCount = (preset.particleCount.coerceIn(16, 64) * scratchPad.detailScale).toInt().coerceIn(8, 64)
    val beatScale = if (isPlaying) 1f + snapshot.beatPulse * 0.8f * preset.beatResponse else 1f
    val pRadiusDp = if (isPlaying) (2.2f + (snapshot.bassEnergy * 3.5f) * beatScale).dp.toPx() else 2.2f.dp.toPx()

    for (i in 0 until scaledCount) {
        val seed = i * 137.5
        val speedX = (sin(seed) * 0.35f * preset.motionSpeed).toFloat()
        val speedY = (cos(seed) * 0.35f * preset.motionSpeed).toFloat()

        val px = (abs(sin(seed + time * speedX)) * size.width).toFloat()
        val py = (abs(cos(seed * 1.5 + time * speedY)) * size.height).toFloat()
        scratchPad.particleX[i] = px
        scratchPad.particleY[i] = py

        drawCircle(
            color = if (i % 2 == 0) preset.primaryColor.copy(alpha = alpha * 0.85f) else preset.secondaryColor.copy(alpha = alpha * 0.85f),
            radius = pRadiusDp,
            center = Offset(px, py)
        )
    }

    if (scratchPad.isPotatoMode) return

    val maxDistPx = if (scratchPad.isLowPowerMode) 48.dp.toPx() else 65.dp.toPx()
    val maxDistSq = maxDistPx * maxDistPx
    val linkStroke = 1.dp.toPx()
    for (i in 0 until scaledCount) {
        for (j in i + 1 until scaledCount) {
            val dx = scratchPad.particleX[i] - scratchPad.particleX[j]
            val dy = scratchPad.particleY[i] - scratchPad.particleY[j]
            val distSq = dx * dx + dy * dy
            if (distSq < maxDistSq) {
                val lineAlpha = ((1f - distSq / maxDistSq) * alpha * 0.30f).coerceIn(0f, 1f)
                drawLine(
                    color = preset.primaryColor.copy(alpha = lineAlpha),
                    start = Offset(scratchPad.particleX[i], scratchPad.particleY[i]),
                    end = Offset(scratchPad.particleX[j], scratchPad.particleY[j]),
                    strokeWidth = linkStroke
                )
            }
        }
    }
}

// 5. Retro Neon & Synthwave
private fun DrawScope.renderRetroNeon(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val horizonY = size.height * 0.65f
    val sunPulse = if (isPlaying) snapshot.bassEnergy * 8.dp.toPx() * preset.beatResponse else 0f

    val vLines = if (scratchPad.isPotatoMode) 5 else if (scratchPad.isLowPowerMode) 7 else 10
    for (i in 0..vLines) {
        val xTop = (size.width / vLines) * i
        val xBottom = size.width / 2f + (xTop - size.width / 2f) * 2.2f
        drawLine(
            color = preset.secondaryColor.copy(alpha = alpha * 0.30f),
            start = Offset(xTop, horizonY),
            end = Offset(xBottom, size.height),
            strokeWidth = 1.dp.toPx()
        )
    }

    val hCount = if (scratchPad.isPotatoMode) 3 else 6
    for (i in 0 until hCount) {
        val progress = ((i + (time * 1.2f * preset.motionSpeed) % 1f) / hCount)
        val y = horizonY + (progress * progress) * (size.height - horizonY)
        drawLine(
            color = preset.primaryColor.copy(alpha = (progress * alpha * 0.45f).coerceIn(0f, 1f)),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1.2.dp.toPx()
        )
    }

    val sunR = (35.dp.toPx() + sunPulse).coerceAtLeast(1f)
    drawCircle(
        brush = scratchPad.getVerticalGradient(
            color1 = preset.primaryColor.copy(alpha = (alpha * 0.65f * preset.glowIntensity).coerceIn(0f, 1f)),
            color2 = preset.secondaryColor.copy(alpha = (alpha * 0.1f).coerceIn(0f, 1f)),
            startY = horizonY - (40.dp.toPx() + sunPulse),
            endY = horizonY
        ),
        radius = sunR,
        center = Offset(size.width / 2f, horizonY)
    )
}

// 6. Analog VU Meter
private fun DrawScope.renderAnalogMeter(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val centerPivot = Offset(size.width / 2f, size.height * 0.95f)
    val gaugeRadius = size.height * 0.70f

    drawArc(
        color = Color(0xFF1B2E22),
        startAngle = 210f,
        sweepAngle = 120f,
        useCenter = false,
        topLeft = Offset(centerPivot.x - gaugeRadius, centerPivot.y - gaugeRadius),
        size = Size(gaugeRadius * 2, gaugeRadius * 2),
        style = scratchPad.getStroke(8.dp.toPx())
    )

    drawArc(
        color = Color(0xFFFF334B).copy(alpha = alpha * 0.8f),
        startAngle = 300f,
        sweepAngle = 30f,
        useCenter = false,
        topLeft = Offset(centerPivot.x - gaugeRadius, centerPivot.y - gaugeRadius),
        size = Size(gaugeRadius * 2, gaugeRadius * 2),
        style = scratchPad.getStroke(8.dp.toPx())
    )

    val needleAngleDeg = if (isPlaying) {
        210f + 120f * (snapshot.peakAmplitude * preset.sensitivity).coerceIn(0.05f, 0.98f)
    } else {
        215f + sin(time * 2f) * 2f
    }
    val needleRad = (needleAngleDeg * PI / 180.0)
    val needleTip = Offset(
        (centerPivot.x + gaugeRadius * 0.92f * cos(needleRad)).toFloat(),
        (centerPivot.y + gaugeRadius * 0.92f * sin(needleRad)).toFloat()
    )

    drawLine(
        color = preset.primaryColor.copy(alpha = alpha),
        start = centerPivot,
        end = needleTip,
        strokeWidth = 2.5.dp.toPx()
    )

    drawCircle(
        color = Color(0xFF111111),
        radius = 12.dp.toPx(),
        center = centerPivot
    )
}

// 7. Sacred Geometry
private fun DrawScope.renderSacredGeometry(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val radius = minOf(size.width, size.height) * (0.28f + (if (isPlaying) snapshot.midEnergy * 0.08f * preset.sensitivity else 0f))
    val rings = preset.particleCount.coerceIn(3, 16)
    val overlap = preset.glowIntensity * 1.5f

    for (i in 0 until rings) {
        val angle = (i * 2 * Math.PI / rings) + (time * 0.18 * preset.motionSpeed)
        val offset = Offset(
            center.x + (radius * overlap * cos(angle)).toFloat(),
            center.y + (radius * overlap * sin(angle)).toFloat()
        )
        drawCircle(
            color = preset.primaryColor.copy(alpha = alpha * 0.35f),
            radius = radius * overlap,
            center = offset,
            style = scratchPad.getStroke(1.5.dp.toPx())
        )
    }

    drawCircle(
        color = preset.secondaryColor.copy(alpha = alpha * 0.6f),
        radius = radius * 0.75f,
        center = center,
        style = scratchPad.getStroke(1.8.dp.toPx())
    )
}

// 8. Obsidian Milkdrop
private fun DrawScope.renderMilkdrop(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    try {
        val parsed = VisualizerLibrary.getParsedPreset(preset.id)
        if (parsed?.doublePreset != null) {
            with(Milkdrop3BlendEngine) {
                renderDoublePreset(
                    doublePreset = parsed.doublePreset,
                    time = time,
                    isPlaying = isPlaying,
                    alpha = alpha,
                    liveRatioOverride = Milkdrop3Controller.liveBlendRatio.value,
                    livePatternOverride = Milkdrop3Controller.currentPattern.value,
                    livePlasmaSeedOverride = Milkdrop3Controller.plasmaSeed.value,
                    liveFlippedOverride = Milkdrop3Controller.isFlipped.value,
                    liveColorModulationOverride = Milkdrop3Controller.colorModulation.value,
                    snapshot = snapshot,
                    scratchPad = scratchPad
                )
            }
        } else {
            val activeDouble = if (Milkdrop3Controller.isDoublePresetMode.value) Milkdrop3Controller.activeDoublePreset.value else null
            if (activeDouble != null) {
                with(Milkdrop3BlendEngine) {
                    renderDoublePreset(
                        doublePreset = activeDouble,
                        time = time,
                        isPlaying = isPlaying,
                        alpha = alpha,
                        liveRatioOverride = Milkdrop3Controller.liveBlendRatio.value,
                        livePatternOverride = Milkdrop3Controller.currentPattern.value,
                        livePlasmaSeedOverride = Milkdrop3Controller.plasmaSeed.value,
                        liveFlippedOverride = Milkdrop3Controller.isFlipped.value,
                        liveColorModulationOverride = Milkdrop3Controller.colorModulation.value,
                        snapshot = snapshot,
                        scratchPad = scratchPad
                    )
                }
            } else if (parsed != null) {
                renderMilkdropEngine(
                    preset = parsed.preset,
                    time = time,
                    isPlaying = isPlaying,
                    alpha = alpha,
                    snapshot = snapshot,
                    scratchPad = scratchPad
                )
            } else {
                val milkdropPreset = MilkdropPresetLibrary.getPresetById(preset.id)
                renderMilkdropEngine(
                    preset = milkdropPreset,
                    time = time,
                    isPlaying = isPlaying,
                    alpha = alpha,
                    snapshot = snapshot,
                    scratchPad = scratchPad
                )
            }
        }
    } catch (e: Throwable) {
        Log.e("VisualizerEngine", "Error rendering Milkdrop preset ${preset.id} (${preset.name}): ${e.message}")
        // Safe fallback rendering using preset 1 to ensure animation never freezes or crashes
        try {
            val fallback = MilkdropPresetLibrary.getPresetById(1)
            renderMilkdropEngine(
                preset = fallback,
                time = time,
                isPlaying = isPlaying,
                alpha = alpha,
                snapshot = snapshot,
                scratchPad = scratchPad
            )
        } catch (f: Throwable) {
            Log.e("VisualizerEngine", "Fallback milkdrop render failed: ${f.message}")
        }
    }
}

// 9. 3D Super Realistic
private fun DrawScope.drawSuperRealistic3D(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val fft = snapshot.fftMagnitudes
    val maxRadius = (minOf(size.width, size.height) / 2f) * 0.9f
    val bass = snapshot.bassEnergy * preset.beatResponse
    val numLayers = if (scratchPad.isPotatoMode) 4 else if (scratchPad.isLowPowerMode) 7 else 12

    for (layer in numLayers downTo 1) {
        val depth = layer / numLayers.toFloat()
        val zScale = 1.0f + (bass * 0.5f * (1f - depth))
        val radius = maxRadius * depth * zScale
        val alpha = (1f - depth).coerceIn(0.1f, 1f)
        val rotationOffset = snapshot.timestampMs / 2000f * preset.motionSpeed + (depth * PI.toFloat())

        val strokeWidth = 2f + (bass * 8f * depth)
        val sides = 6
        scratchPad.scratchPath1.reset()
        for (i in 0..sides) {
            val angle = (i * 2 * PI / sides) + rotationOffset
            val fftMod = if (fft.size > 20) fft[((i * 4) + layer) % (fft.size / 2)] else 0f
            val r = radius + (fftMod * maxRadius * 0.2f * preset.sensitivity)
            val x = center.x + cos(angle.toDouble()).toFloat() * r
            val y = center.y + sin(angle.toDouble()).toFloat() * r
            if (i == 0) scratchPad.scratchPath1.moveTo(x, y) else scratchPad.scratchPath1.lineTo(x, y)
        }

        drawPath(
            path = scratchPad.scratchPath1,
            color = preset.primaryColor.copy(alpha = alpha),
            style = scratchPad.getStroke(width = strokeWidth, cornerRadius = 20f)
        )

        if (!scratchPad.isPotatoMode) {
            drawCircle(
                color = preset.secondaryColor.copy(alpha = (alpha * 0.1f * bass).coerceIn(0f, 1f)),
                radius = (radius * 1.2f).coerceAtLeast(1f),
                center = center
            )
        }
    }
}

private fun DrawScope.draw3DTesseractCube(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val time = snapshot.timestampMs / 1000f * preset.motionSpeed
    val bass = snapshot.bassEnergy * preset.beatResponse
    val mid = snapshot.midEnergy
    val rotX = time * 0.6f + bass * 0.2f
    val rotY = time * 0.8f
    val rotZ = time * 0.4f

    val cosX = cos(rotX.toDouble()).toFloat()
    val sinX = sin(rotX.toDouble()).toFloat()
    val cosY = cos(rotY.toDouble()).toFloat()
    val sinY = sin(rotY.toDouble()).toFloat()
    val cosZ = cos(rotZ.toDouble()).toFloat()
    val sinZ = sin(rotZ.toDouble()).toFloat()

    val outerSize = minOf(size.width, size.height) * 0.28f
    val innerSize = outerSize * (0.42f + bass * 0.28f)

    fun project(x: Float, y: Float, z: Float): Offset {
        val x1 = x * cosY + z * sinY
        val z1 = -x * sinY + z * cosY
        val y2 = y * cosX - z1 * sinX
        val z2 = y * sinX + z1 * cosX
        val x3 = x1 * cosZ - y2 * sinZ
        val y3 = x1 * sinZ + y2 * cosZ

        val f = 450f
        val p = f / (f + z2 + 220f)
        return Offset(center.x + x3 * p, center.y + y3 * p)
    }

    scratchPad.tesseractOuterOffsets[0] = project(-outerSize, -outerSize, -outerSize)
    scratchPad.tesseractOuterOffsets[1] = project(outerSize, -outerSize, -outerSize)
    scratchPad.tesseractOuterOffsets[2] = project(outerSize, outerSize, -outerSize)
    scratchPad.tesseractOuterOffsets[3] = project(-outerSize, outerSize, -outerSize)
    scratchPad.tesseractOuterOffsets[4] = project(-outerSize, -outerSize, outerSize)
    scratchPad.tesseractOuterOffsets[5] = project(outerSize, -outerSize, outerSize)
    scratchPad.tesseractOuterOffsets[6] = project(outerSize, outerSize, outerSize)
    scratchPad.tesseractOuterOffsets[7] = project(-outerSize, outerSize, outerSize)

    scratchPad.tesseractInnerOffsets[0] = project(-innerSize, -innerSize, -innerSize)
    scratchPad.tesseractInnerOffsets[1] = project(innerSize, -innerSize, -innerSize)
    scratchPad.tesseractInnerOffsets[2] = project(innerSize, innerSize, -innerSize)
    scratchPad.tesseractInnerOffsets[3] = project(-innerSize, innerSize, -innerSize)
    scratchPad.tesseractInnerOffsets[4] = project(-innerSize, -innerSize, innerSize)
    scratchPad.tesseractInnerOffsets[5] = project(innerSize, -innerSize, innerSize)
    scratchPad.tesseractInnerOffsets[6] = project(innerSize, innerSize, innerSize)
    scratchPad.tesseractInnerOffsets[7] = project(-innerSize, innerSize, innerSize)

    val outerVerts = scratchPad.tesseractOuterOffsets
    val innerVerts = scratchPad.tesseractInnerOffsets
    val edges = scratchPad.tesseractEdges

    val strokeWidthOuter = 2.5.dp.toPx() + bass * 4.dp.toPx()
    val strokeWidthInner = 1.8.dp.toPx() + mid * 3.dp.toPx()

    for ((a, b) in edges) {
        drawLine(
            color = preset.primaryColor.copy(alpha = 0.88f),
            start = outerVerts[a],
            end = outerVerts[b],
            strokeWidth = strokeWidthOuter
        )
        drawLine(
            color = preset.secondaryColor.copy(alpha = 0.78f),
            start = innerVerts[a],
            end = innerVerts[b],
            strokeWidth = strokeWidthInner
        )
        drawLine(
            color = Color.White.copy(alpha = (0.35f + bass * 0.45f).coerceIn(0f, 1f)),
            start = outerVerts[a],
            end = innerVerts[a],
            strokeWidth = 1.2.dp.toPx()
        )
    }

    for (v in outerVerts) {
        drawCircle(
            color = preset.primaryColor,
            radius = 3.5.dp.toPx() + bass * 3.dp.toPx(),
            center = v
        )
    }
}

private fun DrawScope.draw3DAudioSphere(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val time = snapshot.timestampMs / 1000f * preset.motionSpeed
    val bass = snapshot.bassEnergy * preset.beatResponse
    val fft = snapshot.fftMagnitudes
    val rotY = time * 0.5f
    val rotX = time * 0.3f

    val cosY = cos(rotY.toDouble()).toFloat()
    val sinY = sin(rotY.toDouble()).toFloat()
    val cosX = cos(rotX.toDouble()).toFloat()
    val sinX = sin(rotX.toDouble()).toFloat()

    val baseRadius = minOf(size.width, size.height) * 0.22f
    val latLines = if (scratchPad.isPotatoMode) 4 else if (scratchPad.isLowPowerMode) 6 else 10
    val lonLines = if (scratchPad.isPotatoMode) 8 else if (scratchPad.isLowPowerMode) 10 else 16
    val lineStroke = scratchPad.getStroke(1.2.dp.toPx())

    for (lat in 0..latLines) {
        val theta = (lat.toFloat() / latLines) * PI.toFloat()
        val sinTheta = sin(theta.toDouble()).toFloat()
        val cosTheta = cos(theta.toDouble()).toFloat()

        scratchPad.scratchPath1.reset()
        var moved = false

        for (lon in 0..lonLines) {
            val phi = (lon.toFloat() / lonLines) * 2f * PI.toFloat()
            val fftIndex = (lat * lonLines + lon) % maxOf(1, fft.size)
            val audioMod = if (fft.size > fftIndex) fft[fftIndex] else 0f
            val r = baseRadius * (1f + audioMod * 0.45f * preset.sensitivity + bass * 0.15f)

            val x0 = r * sinTheta * cos(phi.toDouble()).toFloat()
            val y0 = r * cosTheta
            val z0 = r * sinTheta * sin(phi.toDouble()).toFloat()

            val x1 = x0 * cosY + z0 * sinY
            val z1 = -x0 * sinY + z0 * cosY
            val y2 = y0 * cosX - z1 * sinX
            val z2 = y0 * sinX + z1 * cosX

            val f = 400f
            val p = f / (f + z2 + 200f)
            val sx = center.x + x1 * p
            val sy = center.y + y2 * p

            if (!moved) {
                scratchPad.scratchPath1.moveTo(sx, sy)
                moved = true
            } else {
                scratchPad.scratchPath1.lineTo(sx, sy)
            }

            if (!scratchPad.isPotatoMode) {
                val nodeAlpha = (0.35f + z2 / (baseRadius * 2.2f)).coerceIn(0.1f, 1f)
                drawCircle(
                    color = if (lon % 2 == 0) preset.primaryColor.copy(alpha = nodeAlpha) else preset.secondaryColor.copy(alpha = nodeAlpha),
                    radius = 2.dp.toPx() + audioMod * 4.dp.toPx(),
                    center = Offset(sx, sy)
                )
            }
        }

        drawPath(
            path = scratchPad.scratchPath1,
            color = preset.primaryColor.copy(alpha = 0.55f),
            style = lineStroke
        )
    }
}

private fun DrawScope.draw3DEqualizerPillarField(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val fft = snapshot.fftMagnitudes
    val bass = snapshot.bassEnergy * preset.beatResponse
    val gridRows = if (scratchPad.isPotatoMode) 3 else if (scratchPad.isLowPowerMode) 4 else 6
    val gridCols = if (scratchPad.isPotatoMode) 5 else if (scratchPad.isLowPowerMode) 6 else 8
    val spacing = minOf(size.width, size.height) * 0.065f

    val rotX = 0.65f
    val cosX = cos(rotX.toDouble()).toFloat()
    val sinX = sin(rotX.toDouble()).toFloat()

    for (r in gridRows - 1 downTo 0) {
        for (c in 0 until gridCols) {
            val fftIdx = (r * gridCols + c) % maxOf(1, fft.size)
            val audioVal = if (fft.size > fftIdx) fft[fftIdx] else 0.1f
            val h = (audioVal * 160.dp.toPx() * preset.sensitivity + bass * 35.dp.toPx()).coerceAtLeast(8.dp.toPx())

            val x0 = (c - gridCols / 2f + 0.5f) * spacing
            val z0 = (r - gridRows / 2f + 0.5f) * spacing

            val yBase = 70.dp.toPx()
            val yTop = yBase - h

            val yBaseProj = yBase * cosX - z0 * sinX
            val zBaseProj = yBase * sinX + z0 * cosX

            val yTopProj = yTop * cosX - z0 * sinX
            val zTopProj = yTop * sinX + z0 * cosX

            val f = 450f
            val pBase = f / (f + zBaseProj + 200f)
            val pTop = f / (f + zTopProj + 200f)

            val pxBase = center.x + x0 * pBase
            val pyBase = center.y + yBaseProj * pBase

            val pxTop = center.x + x0 * pTop
            val pyTop = center.y + yTopProj * pTop

            val w = 11.dp.toPx() * pBase

            val colColor = if ((r + c) % 2 == 0) preset.primaryColor else preset.secondaryColor
            val alpha = (1f - r / gridRows.toFloat()).coerceIn(0.2f, 1f)

            drawLine(
                color = colColor.copy(alpha = alpha * 0.85f),
                start = Offset(pxBase, pyBase),
                end = Offset(pxTop, pyTop),
                strokeWidth = w
            )

            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = w * 0.65f,
                center = Offset(pxTop, pyTop)
            )
        }
    }
}

private fun DrawScope.draw3DHyperdriveStarWarp(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val bass = snapshot.bassEnergy * preset.beatResponse
    val speed = (8f + bass * 35f) * preset.motionSpeed

    for (i in scratchPad.starX.indices) {
        scratchPad.starZ[i] -= speed
        if (scratchPad.starZ[i] <= 5f) {
            scratchPad.starZ[i] = 1000f
            scratchPad.starX[i] = ((Math.random() - 0.5) * 1000).toFloat()
            scratchPad.starY[i] = ((Math.random() - 0.5) * 1000).toFloat()
        }

        val z = scratchPad.starZ[i]
        val p = 400f / z
        val sx = center.x + scratchPad.starX[i] * p
        val sy = center.y + scratchPad.starY[i] * p

        val pPrev = 400f / (z + speed * 2.2f)
        val sxPrev = center.x + scratchPad.starX[i] * pPrev
        val syPrev = center.y + scratchPad.starY[i] * pPrev

        val alpha = (1f - z / 1000f).coerceIn(0.1f, 1f)
        val strokeW = (3f * p).coerceIn(1f, 6.dp.toPx())

        drawLine(
            color = if (i % 2 == 0) preset.primaryColor.copy(alpha = alpha) else preset.secondaryColor.copy(alpha = alpha),
            start = Offset(sxPrev, syPrev),
            end = Offset(sx, sy),
            strokeWidth = strokeW
        )
    }
}

// 10. Obsidian Fluid
private fun DrawScope.drawObsidianFluid(
    preset: VisualizerPreset,
    size: Size,
    center: Offset,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val fft = snapshot.fftMagnitudes
    val bass = snapshot.bassEnergy * preset.beatResponse
    val time = snapshot.timestampMs / 1000f * preset.motionSpeed

    val nodeCount = if (scratchPad.isPotatoMode) 5 else if (scratchPad.isLowPowerMode) 6 else 8
    val maxRadius = minOf(size.width, size.height) * 0.35f

    for (i in 0 until nodeCount) {
        val angle = (i.toFloat() / nodeCount) * 2f * PI.toFloat() + time * 0.5f
        val fftIdx = (i * 3) % maxOf(1, fft.size)
        val audioEnergy = if (fft.isNotEmpty()) fft[fftIdx] * preset.sensitivity else 0f

        val dist = maxRadius * 0.4f + audioEnergy * maxRadius * 0.8f + sin(time * 2f + i) * maxRadius * 0.2f
        val targetX = center.x + cos(angle) * dist
        val targetY = center.y + sin(angle) * dist

        scratchPad.fluidNodesX[i] += (targetX - scratchPad.fluidNodesX[i]) * 0.12f
        scratchPad.fluidNodesY[i] += (targetY - scratchPad.fluidNodesY[i]) * 0.12f

        val blobRadius = (maxRadius * 0.35f + bass * maxRadius * 0.2f).coerceAtLeast(1f)
        val blobCenter = Offset(scratchPad.fluidNodesX[i], scratchPad.fluidNodesY[i])
        val blobR = (blobRadius * 1.5f).coerceAtLeast(1f)
        if (scratchPad.isPotatoMode) {
            drawCircle(
                color = preset.primaryColor.copy(alpha = (0.32f * preset.glowIntensity).coerceIn(0f, 1f)),
                radius = blobR * 0.7f,
                center = blobCenter
            )
        } else {
            drawCircle(
                brush = scratchPad.getRadialGradient(
                    color1 = preset.primaryColor.copy(alpha = (0.85f * preset.glowIntensity).coerceIn(0f, 1f)),
                    color2 = Color.Transparent,
                    center = blobCenter,
                    radius = blobR
                ),
                radius = blobR,
                center = blobCenter
            )
        }
    }

    scratchPad.scratchPath1.reset()
    for (i in 0..nodeCount) {
        val idx = i % nodeCount
        val px = scratchPad.fluidNodesX[idx]
        val py = scratchPad.fluidNodesY[idx]

        val nextIdx = (i + 1) % nodeCount
        val nx = scratchPad.fluidNodesX[nextIdx]
        val ny = scratchPad.fluidNodesY[nextIdx]

        val midX = (px + nx) / 2f
        val midY = (py + ny) / 2f

        if (i == 0) {
            scratchPad.scratchPath1.moveTo(midX, midY)
        } else {
            scratchPad.scratchPath1.quadraticTo(px, py, midX, midY)
        }
    }
    drawPath(
        path = scratchPad.scratchPath1,
        color = preset.secondaryColor.copy(alpha = 0.6f),
        style = scratchPad.getStroke(4.dp.toPx(), join = StrokeJoin.Round)
    )
}

// 11. Geometric & Kaleido
private fun DrawScope.renderGeometricKaleido(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val maxRadius = minOf(size.width, size.height) * 0.45f
    val bass = snapshot.bassEnergy * preset.beatResponse
    val symmetrySegments = (preset.particleCount.coerceIn(4, 32) * scratchPad.detailScale).toInt().coerceIn(4, 32)
    val baseAngle = time * 0.2f * preset.motionSpeed
    val primaryStroke = scratchPad.getStroke(2.5.dp.toPx(), join = StrokeJoin.Round)
    val reflectStroke = scratchPad.getStroke(1.5.dp.toPx(), join = StrokeJoin.Round)
    val points = ((preset.glowIntensity * 16).toInt().coerceIn(3, 16) * (if (scratchPad.isPotatoMode) 0.5f else 1f)).toInt().coerceIn(3, 16)

    for (s in 0 until symmetrySegments) {
        val segAngle = (s * 2f * PI.toFloat() / symmetrySegments) + baseAngle
        rotate(degrees = (segAngle * 180f / PI.toFloat()), pivot = center) {
            scratchPad.scratchPath1.reset()
            for (p in 0..points) {
                val r = (maxRadius / points) * p
                val fftIdx = (p * 4) % maxOf(1, snapshot.fftMagnitudes.size)
                val audioMod = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 40.dp.toPx() * preset.sensitivity else 0f

                val fold = if (p % 2 == 0) 1f else -1f
                val px = center.x + r + audioMod
                val py = center.y + fold * (r * 0.35f + bass * 30.dp.toPx())

                if (p == 0) scratchPad.scratchPath1.moveTo(px, py) else scratchPad.scratchPath1.lineTo(px, py)
            }

            val pathColor = if (s % 2 == 0) preset.primaryColor else preset.secondaryColor
            drawPath(
                path = scratchPad.scratchPath1,
                color = pathColor.copy(alpha = alpha * 0.9f),
                style = primaryStroke
            )

            if (!scratchPad.isPotatoMode) {
                scratchPad.scratchPath2.reset()
                for (p in 0..points) {
                    val r = (maxRadius / points) * p
                    val fftIdx = (p * 4) % maxOf(1, snapshot.fftMagnitudes.size)
                    val audioMod = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 40.dp.toPx() * preset.sensitivity else 0f

                    val fold = if (p % 2 == 0) -1f else 1f
                    val px = center.x + r + audioMod
                    val py = center.y + fold * (r * 0.35f + bass * 30.dp.toPx())

                    if (p == 0) scratchPad.scratchPath2.moveTo(px, py) else scratchPad.scratchPath2.lineTo(px, py)
                }
                drawPath(
                    path = scratchPad.scratchPath2,
                    color = pathColor.copy(alpha = alpha * 0.5f),
                    style = reflectStroke
                )
            }
        }
    }
}

// 12. Cosmic & Nebula
private fun DrawScope.renderCosmicNebula(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val maxR = minOf(size.width, size.height) * 0.7f
    val speed = time * 0.4f * preset.motionSpeed

    val layers = if (scratchPad.isPotatoMode) 2 else if (scratchPad.isLowPowerMode) 3 else 5
    for (l in 0 until layers) {
        val lRadius = (maxR * (0.4f + l * 0.15f) + bass * 40.dp.toPx()).coerceAtLeast(1f)
        val driftX = sin(speed * 0.7f + l) * 80f
        val driftY = cos(speed * 0.5f - l) * 80f
        val cloudCenter = Offset(center.x + driftX, center.y + driftY)
        val lColor = if (l % 2 == 0) preset.primaryColor else preset.secondaryColor
        drawCircle(
            brush = scratchPad.getRadialGradient3(
                color1 = lColor.copy(alpha = ((0.4f - l * 0.05f) * alpha * preset.glowIntensity).coerceIn(0f, 1f)),
                color2 = lColor.copy(alpha = (0.1f * alpha).coerceIn(0f, 1f)),
                color3 = Color.Transparent,
                center = cloudCenter,
                radius = lRadius
            ),
            radius = lRadius,
            center = cloudCenter
        )
    }

    val starCount = (scratchPad.starX.size.coerceAtMost(80) * scratchPad.detailScale).toInt().coerceIn(16, 80)
    for (i in 0 until starCount) {
        scratchPad.starZ[i] -= speed * 20f
        if (scratchPad.starZ[i] <= 10f) {
            scratchPad.starZ[i] = 1000f
            scratchPad.starX[i] = ((Math.random() - 0.5) * 1200).toFloat()
            scratchPad.starY[i] = ((Math.random() - 0.5) * 1200).toFloat()
        }

        val z = scratchPad.starZ[i]
        val p = 400f / z
        val sx = center.x + scratchPad.starX[i] * p
        val sy = center.y + scratchPad.starY[i] * p

        val starAlpha = ((1f - z / 1000f) * alpha).coerceIn(0f, 1f)
        val audioTwinkle = if (isPlaying && i % 3 == 0) bass * 2.5f else 0f

        drawCircle(
            color = Color.White.copy(alpha = starAlpha),
            radius = (1.5.dp.toPx() * p + audioTwinkle).coerceIn(1f, 6.dp.toPx()),
            center = Offset(sx, sy)
        )
    }
}

// 13. Digital Matrix
private fun DrawScope.renderDigitalMatrix(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    // 512 micro-columns thrashed the gradient cache and smeared strokes; 48/24 columns render crisp.
    val cols = if (scratchPad.isPotatoMode) 24 else 48
    val step = if (scratchPad.isPotatoMode) 2 else 1
    val colWidth = size.width / cols
    val trebleBoost = if (isPlaying) 1f + snapshot.trebleEnergy * 2f else 1f
    val dropLen = 45.dp.toPx()
    val strokeW = 2.dp.toPx()

    var c = 0
    while (c < cols) {
        scratchPad.matrixDropsY[c] += scratchPad.matrixDropsSpeed[c] * trebleBoost * preset.motionSpeed
        if (scratchPad.matrixDropsY[c] > size.height) {
            scratchPad.matrixDropsY[c] = -40f
        }

        val x = c * colWidth + colWidth / 2f
        val y = scratchPad.matrixDropsY[c]

        drawLine(
            brush = scratchPad.getVerticalGradient3(
                Color.Transparent,
                preset.secondaryColor.copy(alpha = 0.4f * alpha),
                preset.primaryColor.copy(alpha = alpha),
                startY = y - dropLen,
                endY = y
            ),
            start = Offset(x, y - dropLen),
            end = Offset(x, y),
            strokeWidth = strokeW
        )

        drawCircle(
            color = Color.White.copy(alpha = alpha),
            radius = strokeW,
            center = Offset(x, y)
        )
        c += step
    }
}

// 14. Organic Plasma Blobs
private fun DrawScope.renderOrganicPlasma(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val baseR = minOf(size.width, size.height) * 0.24f
    scratchPad.scratchPath1.reset()

    val numSegments = if (scratchPad.isPotatoMode) 10 else 16
    for (i in 0..numSegments) {
        val angle = (i * 2 * PI / numSegments)
        val waveDeform = sin(angle * 3.0 + time * 2.2f * preset.motionSpeed).toFloat() * (20.dp.toPx() + bass * 35.dp.toPx())
        val r = baseR + waveDeform
        val x = center.x + cos(angle).toFloat() * r
        val y = center.y + sin(angle).toFloat() * r
        if (i == 0) scratchPad.scratchPath1.moveTo(x, y) else scratchPad.scratchPath1.lineTo(x, y)
    }
    scratchPad.scratchPath1.close()

    drawPath(
        path = scratchPad.scratchPath1,
        brush = scratchPad.getRadialGradient(
            color1 = preset.primaryColor.copy(alpha = (0.75f * alpha).coerceIn(0f, 1f)),
            color2 = preset.secondaryColor.copy(alpha = (0.25f * alpha).coerceIn(0f, 1f)),
            center = center,
            radius = (baseR * 1.5f).coerceAtLeast(1f)
        )
    )
    drawPath(
        path = scratchPad.scratchPath1,
        color = preset.primaryColor.copy(alpha = alpha),
        style = scratchPad.getStroke(3.dp.toPx())
    )
}

// 15. Harmonic Cymatics
private fun DrawScope.renderHarmonicRings(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val numRings = if (scratchPad.isPotatoMode) 4 else 7
    val maxRadius = minOf(size.width, size.height) * 0.40f

    for (r in 1..numRings) {
        val ringFraction = r.toFloat() / numRings
        val fftIdx = (r * 7) % maxOf(1, snapshot.fftMagnitudes.size)
        val mod = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 20.dp.toPx() * preset.sensitivity else 0f
        val rad = maxRadius * ringFraction + mod

        val strokeCol = if (r % 2 == 0) preset.primaryColor else preset.secondaryColor
        drawCircle(
            color = strokeCol.copy(alpha = (1f - ringFraction * 0.4f) * alpha * 0.75f),
            radius = rad,
            center = center,
            style = scratchPad.getStroke((1.5f + (1f - ringFraction)).dp.toPx())
        )
    }
}

// 16. Minimalist Ambient
private fun DrawScope.renderMinimalAmbient(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height * 0.65f)
    val radius = minOf(size.width, size.height) * 0.26f
    val subtlePulse = if (isPlaying) snapshot.bassEnergy * 6.dp.toPx() else sin(time * 1.5f).toFloat() * 3.dp.toPx()

    drawCircle(
        color = preset.primaryColor.copy(alpha = (0.25f * alpha * preset.glowIntensity).coerceIn(0f, 1f)),
        radius = (radius + subtlePulse * 1.5f).coerceAtLeast(1f),
        center = center
    )

    drawCircle(
        color = preset.primaryColor.copy(alpha = 0.65f * alpha),
        radius = radius + subtlePulse,
        center = center,
        style = scratchPad.getStroke(1.2.dp.toPx())
    )

    // Subtle horizontal horizon line
    drawLine(
        color = preset.secondaryColor.copy(alpha = 0.35f * alpha),
        start = Offset(center.x - radius * 1.8f, center.y),
        end = Offset(center.x + radius * 1.8f, center.y),
        strokeWidth = 1.dp.toPx()
    )
}
