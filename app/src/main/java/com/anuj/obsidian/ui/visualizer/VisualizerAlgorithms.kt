package com.anuj.obsidian.ui.visualizer

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 20 Distinct Milkdrop & Advanced Audio-Synthesized Rendering Algorithms.
 * Zero-allocation, high-performance GPU canvas renderers synchronized to real-time FFT audio telemetry.
 */

// 1. Tunnel / Perspective Zoom Warp Effect (Milkdrop Classic)
fun DrawScope.renderTunnelZoomWarp(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val mid = snapshot.midEnergy
    val maxR = size.width.coerceAtLeast(size.height) * 0.75f
    val tunnelRings = (14 * scratchPad.detailScale).toInt().coerceIn(5, 14)
    val speed = (time * 1.5f * preset.motionSpeed) + (if (isPlaying) bass * 0.4f else 0f)
    val sides = if (scratchPad.isPotatoMode) 6 else 8

    // Perspective depth rings pulling toward or away from camera
    for (i in 0 until tunnelRings) {
        val progress = ((i + speed) % tunnelRings) / tunnelRings
        val depth = progress * progress // Quadratic depth acceleration
        val r = depth * maxR + 6.dp.toPx()
        val ringAlpha = (progress * alpha * 0.9f).coerceIn(0f, 1f)

        scratchPad.scratchPath1.reset()
        val twist = (1f - progress) * 2.2f + (time * 0.5f)
        for (s in 0..sides) {
            val angle = (s * 2 * PI / sides) + twist
            val fftIdx = (s * 3 + i) % maxOf(1, snapshot.fftMagnitudes.size)
            val audioMod = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 18.dp.toPx() * preset.sensitivity else 0f
            val px = center.x + cos(angle).toFloat() * (r + audioMod)
            val py = center.y + sin(angle).toFloat() * (r + audioMod)
            if (s == 0) scratchPad.scratchPath1.moveTo(px, py) else scratchPad.scratchPath1.lineTo(px, py)
        }
        scratchPad.scratchPath1.close()

        val strokeColor = if (i % 2 == 0) preset.primaryColor else preset.secondaryColor
        drawPath(
            path = scratchPad.scratchPath1,
            color = strokeColor.copy(alpha = ringAlpha),
            style = scratchPad.getStroke((1.5f + (1f - progress) * 3f).dp.toPx())
        )
    }

    // Longitudinal perspective ribs
    val ribCount = sides
    val outerR = maxR * 0.95f
    val ribColor = preset.secondaryColor.copy(alpha = (alpha * 0.35f).coerceIn(0f, 1f))
    val ribStrokeW = 1.2.dp.toPx()
    for (r in 0 until ribCount) {
        val angle = (r * 2 * PI / ribCount) + (time * 0.5f)
        val endX = center.x + cos(angle).toFloat() * outerR
        val endY = center.y + sin(angle).toFloat() * outerR
        drawLine(
            color = ribColor,
            start = center,
            end = Offset(endX, endY),
            strokeWidth = ribStrokeW
        )
    }

    // Center Singularity Glow
    val coreR = ((16.dp.toPx() + (bass * 20.dp.toPx())) * 2.2f).coerceAtLeast(1f)
    drawCircle(
        brush = scratchPad.getRadialGradient(
            color1 = preset.primaryColor.copy(alpha = (alpha * 0.9f * preset.glowIntensity).coerceIn(0f, 1f)),
            color2 = Color.Transparent,
            center = center,
            radius = coreR
        ),
        radius = coreR,
        center = center
    )
}

// 2. Rotating Starfield / Warp Speed Effect
fun DrawScope.renderRotatingStarfield(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val warpSpeed = (12f + bass * 45f) * preset.motionSpeed
    val rollAngle = time * 0.4f * preset.motionSpeed
    val cosRoll = cos(rollAngle.toDouble()).toFloat()
    val sinRoll = sin(rollAngle.toDouble()).toFloat()

    val starCount = (scratchPad.starX.size.coerceAtMost(160) * scratchPad.detailScale).toInt().coerceIn(32, 160)
    for (i in 0 until starCount) {
        scratchPad.starZ[i] -= warpSpeed
        if (scratchPad.starZ[i] <= 8f) {
            scratchPad.starZ[i] = 1000f
            scratchPad.starX[i] = ((Math.random() - 0.5) * 1100).toFloat()
            scratchPad.starY[i] = ((Math.random() - 0.5) * 1100).toFloat()
        }

        val z = scratchPad.starZ[i]
        val rx = scratchPad.starX[i] * cosRoll - scratchPad.starY[i] * sinRoll
        val ry = scratchPad.starX[i] * sinRoll + scratchPad.starY[i] * cosRoll

        val fov = 420f
        val p = fov / z
        val sx = center.x + rx * p
        val sy = center.y + ry * p

        val pPrev = fov / (z + warpSpeed * 2.5f)
        val sxPrev = center.x + rx * pPrev
        val syPrev = center.y + ry * pPrev

        val starAlpha = ((1f - z / 1000f) * alpha).coerceIn(0.1f, 1f)
        val strokeW = (2.8f * p).coerceIn(1f, 5.dp.toPx())

        val starCol = if (i % 3 == 0) preset.primaryColor else if (i % 3 == 1) preset.secondaryColor else Color.White
        drawLine(
            color = starCol.copy(alpha = starAlpha),
            start = Offset(sxPrev, syPrev),
            end = Offset(sx, sy),
            strokeWidth = strokeW
        )

        if (z < 250f) {
            drawCircle(
                color = Color.White.copy(alpha = starAlpha),
                radius = (strokeW * 0.6f).coerceAtLeast(1.5.dp.toPx()),
                center = Offset(sx, sy)
            )
        }
    }
}

// 3. Voronoi / Cellular Pattern Generator
fun DrawScope.renderVoronoiCellular(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val numSites = (preset.particleCount.coerceIn(4, 64) * scratchPad.detailScale).toInt().coerceIn(6, 48)
    val maxRadius = minOf(size.width, size.height) * 0.44f

    // Update animated cellular nuclei sites
    for (i in 0 until numSites) {
        val angle = (i * 2 * PI / numSites) + (time * 0.25f * (if (i % 2 == 0) 1f else -0.8f))
        val dist = ((sin(i * 1.7 + time * 1.2) * 0.35f + 0.55f) * maxRadius).toFloat()
        val fftIdx = (i * 2) % maxOf(1, snapshot.fftMagnitudes.size)
        val audioBoost = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 25.dp.toPx() * preset.sensitivity else 0f
        scratchPad.voronoiSitesX[i] = center.x + cos(angle).toFloat() * (dist + audioBoost)
        scratchPad.voronoiSitesY[i] = center.y + sin(angle).toFloat() * (dist + audioBoost)
    }

    // Connect Voronoi triangulation edges
    val connectionDist = (150.dp.toPx() - (numSites * 1.2f).dp.toPx()) * (preset.glowIntensity * 1.5f + 0.2f)
    val maxDistSq = connectionDist * connectionDist
    for (i in 0 until numSites) {
        for (j in i + 1 until numSites) {
            val dx = scratchPad.voronoiSitesX[i] - scratchPad.voronoiSitesX[j]
            val dy = scratchPad.voronoiSitesY[i] - scratchPad.voronoiSitesY[j]
            val distSq = dx * dx + dy * dy
            if (distSq < maxDistSq) {
                val edgeAlpha = (1f - distSq / maxDistSq) * alpha * 0.75f
                drawLine(
                    color = if ((i + j) % 2 == 0) preset.primaryColor.copy(alpha = edgeAlpha) else preset.secondaryColor.copy(alpha = edgeAlpha),
                    start = Offset(scratchPad.voronoiSitesX[i], scratchPad.voronoiSitesY[i]),
                    end = Offset(scratchPad.voronoiSitesX[j], scratchPad.voronoiSitesY[j]),
                    strokeWidth = 1.6.dp.toPx()
                )
            }
        }
    }

    // Draw cell nuclei and harmonic pulses
    for (i in 0 until numSites) {
        val pCenter = Offset(scratchPad.voronoiSitesX[i], scratchPad.voronoiSitesY[i])
        val nodeR = 3.5.dp.toPx() + (if (i % 4 == 0) bass * 6.dp.toPx() else 0f)
        drawCircle(
            color = if (i % 2 == 0) preset.primaryColor.copy(alpha = alpha) else preset.secondaryColor.copy(alpha = alpha),
            radius = nodeR,
            center = pCenter
        )
        drawCircle(
            color = preset.primaryColor.copy(alpha = alpha * 0.25f),
            radius = nodeR * 2.2f,
            center = pCenter
        )
    }
}

// 4. Flame / Fire Fractal
fun DrawScope.renderFlameFireFractal(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val baseY = size.height * 0.90f
    val centerX = size.width / 2f
    val bass = snapshot.bassEnergy * preset.beatResponse
    val tongues = (preset.particleCount.coerceIn(5, 32) * scratchPad.detailScale).toInt().coerceIn(4, 28)
    val flameWidth = size.width * 0.65f
    val tipAlpha = (alpha * 0.9f).coerceIn(0f, 1f)
    val midAlpha = (alpha * 0.72f).coerceIn(0f, 1f)

    for (t in 0 until tongues) {
        val frac = (t.toFloat() / (tongues - 1).coerceAtLeast(1) - 0.5f)
        val xRoot = centerX + frac * flameWidth
        val fftIdx = (t * 3) % maxOf(1, snapshot.fftMagnitudes.size)
        val audioHeight = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * (size.height * 0.55f) * preset.sensitivity else size.height * 0.18f
        val flameH = (audioHeight + bass * 60.dp.toPx()).coerceAtLeast(30.dp.toPx())

        scratchPad.scratchPath1.reset()
        scratchPad.scratchPath1.moveTo(xRoot - 14.dp.toPx(), baseY)

        val midY = baseY - flameH * 0.55f
        val sway = sin(time * 3f * preset.motionSpeed + t * 1.5).toFloat() * preset.glowIntensity * 60.dp.toPx()
        val tipX = xRoot + sway
        val tipY = baseY - flameH

        scratchPad.scratchPath1.quadraticTo(xRoot - 20.dp.toPx() + sway * 0.5f, midY, tipX, tipY)
        scratchPad.scratchPath1.quadraticTo(xRoot + 20.dp.toPx() + sway * 0.5f, midY, xRoot + 14.dp.toPx(), baseY)
        scratchPad.scratchPath1.close()

        val flameBrush = scratchPad.getVerticalGradient3(
            color1 = Color.White.copy(alpha = tipAlpha),
            color2 = preset.primaryColor.copy(alpha = midAlpha),
            color3 = Color.Transparent,
            startY = tipY,
            endY = baseY
        )
        drawPath(scratchPad.scratchPath1, flameBrush)
    }

    // Glowing base coals
    val coalRadius = (flameWidth * 0.6f).coerceAtLeast(1f)
    val coalCenter = Offset(centerX, baseY)
    drawCircle(
        brush = scratchPad.getRadialGradient(
            color1 = preset.primaryColor.copy(alpha = (alpha * 0.65f * preset.glowIntensity).coerceIn(0f, 1f)),
            color2 = Color.Transparent,
            center = coalCenter,
            radius = coalRadius
        ),
        radius = coalRadius,
        center = coalCenter
    )
}

// 5. Rippling Water-Surface Simulation
fun DrawScope.renderWaterSurfaceRipple(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height * 0.58f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val maxRadius = minOf(size.width, size.height) * 0.48f
    val waveCount = (preset.particleCount.coerceIn(3, 20) * scratchPad.detailScale).toInt().coerceIn(3, 18)

    for (w in 0 until waveCount) {
        val waveProg = ((w + (time * 1.4f * preset.motionSpeed)) % waveCount) / waveCount
        val rX = waveProg * maxRadius
        val rY = rX * 0.52f // Elliptical perspective on water surface
        val waveAlpha = ((1f - waveProg) * alpha * 0.85f).coerceIn(0f, 1f)

        val fftIdx = (w * 3) % maxOf(1, snapshot.fftMagnitudes.size)
        val audioHeight = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 12.dp.toPx() * preset.sensitivity else 0f
        val strokeWidth = (2.2f + (1f - waveProg) * 3f).dp.toPx()

        drawOval(
            color = if (w % 2 == 0) preset.primaryColor.copy(alpha = waveAlpha) else preset.secondaryColor.copy(alpha = waveAlpha),
            topLeft = Offset(center.x - rX, center.y - (rY + audioHeight)),
            size = Size(rX * 2, (rY + audioHeight) * 2),
            style = scratchPad.getStroke(strokeWidth)
        )
    }

    // Water Drop Impact in Center
    val dropPulse = if (isPlaying) bass * 14.dp.toPx() else 4.dp.toPx()
    val dropRad = (24.dp.toPx() + dropPulse).coerceAtLeast(1f)
    drawCircle(
        brush = scratchPad.getRadialGradient3(
            color1 = Color.White.copy(alpha = (alpha * 0.8f).coerceIn(0f, 1f)),
            color2 = preset.primaryColor.copy(alpha = (alpha * 0.2f).coerceIn(0f, 1f)),
            color3 = Color.Transparent,
            center = center,
            radius = dropRad
        ),
        radius = dropRad,
        center = center
    )
}

// 6. Strobing Grid / Tesseract Warp
fun DrawScope.renderStrobingGridTesseract(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val mid = snapshot.midEnergy
    val gridLines = 12
    val span = minOf(size.width, size.height) * 0.42f

    // Nonlinear fish-eye warp factor modulated by bass
    val warpFactor = 1.0f + bass * 0.8f
    val rot = time * 0.35f * preset.motionSpeed

    rotate(degrees = (rot * 180f / PI.toFloat()), pivot = center) {
        // Vertical perspective grid lines
        for (i in -gridLines / 2..gridLines / 2) {
            val norm = i.toFloat() / (gridLines / 2)
            val warpedX = norm * span * (1f + (norm * norm) * 0.4f * warpFactor)
            val fftIdx = (abs(i) * 2) % maxOf(1, snapshot.fftMagnitudes.size)
            val lineAlpha = ((1f - abs(norm) * 0.6f) * alpha).coerceIn(0.1f, 1f)

            drawLine(
                color = preset.primaryColor.copy(alpha = lineAlpha * 0.75f),
                start = Offset(center.x + warpedX, center.y - span),
                end = Offset(center.x + warpedX, center.y + span),
                strokeWidth = (1.5f + if (abs(i) == 0) bass * 3f else 0f).dp.toPx()
            )
        }

        // Horizontal perspective grid lines
        for (j in -gridLines / 2..gridLines / 2) {
            val norm = j.toFloat() / (gridLines / 2)
            val warpedY = norm * span * (1f + (norm * norm) * 0.4f * warpFactor)
            val lineAlpha = ((1f - abs(norm) * 0.6f) * alpha).coerceIn(0.1f, 1f)

            drawLine(
                color = preset.secondaryColor.copy(alpha = lineAlpha * 0.75f),
                start = Offset(center.x - span, center.y + warpedY),
                end = Offset(center.x + span, center.y + warpedY),
                strokeWidth = (1.5f + if (abs(j) == 0) mid * 3f else 0f).dp.toPx()
            )
        }
    }

    // Strobe Pulse Outer Border
    val strobAlpha = if (isPlaying && bass > 0.6f) 0.9f else 0.2f
    drawRect(
        color = Color.White.copy(alpha = (strobAlpha * alpha).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }),
        topLeft = Offset(center.x - span, center.y - span),
        size = Size(span * 2, span * 2),
        style = scratchPad.getStroke(2.dp.toPx())
    )
}

// 7. Spiral Galaxy Arm Generator
fun DrawScope.renderSpiralGalaxyArms(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val numArms = preset.particleCount.coerceIn(2, 16)
    val totalStars = (scratchPad.galaxyStarsRadius.size.coerceAtMost(180) * scratchPad.detailScale).toInt().coerceIn(36, 180)
    val rotSpeed = time * 0.4f * preset.motionSpeed

    for (i in 0 until totalStars) {
        val arm = scratchPad.galaxyStarsArm[i] % numArms
        val armBaseAngle = (arm * 2 * PI / numArms)
        val r = scratchPad.galaxyStarsRadius[i] * (0.8f + bass * 0.25f)
        val theta = armBaseAngle + (ln(r.toDouble() / 15.0).toFloat() * preset.glowIntensity * 3f) + rotSpeed + (scratchPad.galaxyStarsAngle[i] * 0.15f)

        val sx = center.x + cos(theta).toFloat() * r
        val sy = center.y + sin(theta).toFloat() * r

        val starAlpha = ((1f - (r / 350f).coerceIn(0f, 0.85f)) * alpha).coerceIn(0.1f, 1f)
        val starSize = (1.8f + (1f - r / 350f) * 2.5f).dp.toPx()

        drawCircle(
            color = if (arm % 2 == 0) preset.primaryColor.copy(alpha = starAlpha) else preset.secondaryColor.copy(alpha = starAlpha),
            radius = starSize,
            center = Offset(sx, sy)
        )
    }

    // Supermassive Galactic Core Singularity
    val coreR = ((20.dp.toPx() + (bass * 16.dp.toPx())) * 2.5f).coerceAtLeast(1f)
    drawCircle(
        brush = scratchPad.getRadialGradient3(
            color1 = Color.White.copy(alpha = alpha.coerceIn(0f, 1f)),
            color2 = preset.primaryColor.copy(alpha = (alpha * 0.6f).coerceIn(0f, 1f)),
            color3 = Color.Transparent,
            center = center,
            radius = coreR
        ),
        radius = coreR,
        center = center
    )
}

// 8. Oscilloscope Lissajous with Trailing Persistence
fun DrawScope.renderLissajousPersistence(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val scale = minOf(size.width, size.height) * 0.38f
    val freqX = (preset.particleCount % 7 + 1).toDouble()
    val freqY = (preset.particleCount % 5 + 1).toDouble()
    val phaseDelta = time * 1.2 * preset.motionSpeed
    val steps = (preset.particleCount.coerceIn(30, 200) * scratchPad.detailScale).toInt().coerceIn(24, 160)

    scratchPad.scratchPath1.reset()
    val waveLen = snapshot.waveform.size

    for (i in 0..steps) {
        val tNorm = i.toDouble() / steps * 2 * PI
        val sampleIdx = ((i.toFloat() / steps) * (waveLen - 1)).toInt().coerceIn(0, maxOf(0, waveLen - 1))
        val audioMod = if (isPlaying && waveLen > 0) snapshot.waveform[sampleIdx] * 0.25f * preset.sensitivity else 0f

        val x = center.x + (sin(freqX * tNorm + phaseDelta + audioMod) * scale).toFloat()
        val y = center.y + (cos(freqY * tNorm) * scale).toFloat()

        if (i == 0) scratchPad.scratchPath1.moveTo(x, y) else scratchPad.scratchPath1.lineTo(x, y)
    }

    // Main laser beam
    drawPath(
        path = scratchPad.scratchPath1,
        color = preset.primaryColor.copy(alpha = alpha * 0.95f),
        style = scratchPad.getStroke(3.dp.toPx(), join = StrokeJoin.Round)
    )

    // Secondary persistence glow trail
    if (!scratchPad.isPotatoMode) {
        drawPath(
            path = scratchPad.scratchPath1,
            color = preset.secondaryColor.copy(alpha = (alpha * 0.35f * preset.glowIntensity).coerceIn(0f, 1f)),
            style = scratchPad.getStroke(8.dp.toPx(), join = StrokeJoin.Round)
        )
    }
}

// 9. Mirrored Butterfly / Rorschach Symmetry Generator
fun DrawScope.renderRorschachButterfly(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val wingScale = minOf(size.width, size.height) * 0.16f * (1f + bass * 0.35f)
    val steps = (preset.particleCount.coerceIn(40, 250) * scratchPad.detailScale).toInt().coerceIn(28, 180)

    scratchPad.scratchPath1.reset()
    scratchPad.scratchPath2.reset()

    for (i in 0..steps) {
        val theta = (i.toDouble() / steps) * 2 * PI
        val fftIdx = (i % maxOf(1, snapshot.fftMagnitudes.size))
        val audioBoost = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 0.4f * preset.sensitivity else 0f

        // Temple's Butterfly curve: r = exp(cos(theta)) - 2cos(4theta) + sin(theta/12)^5
        val r = (exp(cos(theta)) - 2.0 * cos(4.0 * theta) + sin(theta / 12.0).pow(5.0) + audioBoost) * wingScale
        val x = (sin(theta) * r).toFloat()
        val y = (-cos(theta) * r).toFloat()

        if (i == 0) {
            scratchPad.scratchPath1.moveTo(center.x + x, center.y + y)
            scratchPad.scratchPath2.moveTo(center.x - x, center.y + y) // Perfect Rorschach Bilateral Reflection
        } else {
            scratchPad.scratchPath1.lineTo(center.x + x, center.y + y)
            scratchPad.scratchPath2.lineTo(center.x - x, center.y + y)
        }
    }

    val gradRadius = (wingScale * 4f).coerceAtLeast(1f)
    drawPath(
        path = scratchPad.scratchPath1,
        brush = scratchPad.getRadialGradient(
            preset.primaryColor.copy(alpha = (alpha * 0.8f).coerceIn(0f, 1f)),
            Color.Transparent,
            center = center,
            radius = gradRadius
        )
    )
    drawPath(
        path = scratchPad.scratchPath2,
        brush = scratchPad.getRadialGradient(
            preset.secondaryColor.copy(alpha = (alpha * 0.8f).coerceIn(0f, 1f)),
            Color.Transparent,
            center = center,
            radius = gradRadius
        )
    )

    val outlineStroke = scratchPad.getStroke(2.dp.toPx())
    drawPath(path = scratchPad.scratchPath1, color = preset.primaryColor.copy(alpha = alpha), style = outlineStroke)
    drawPath(path = scratchPad.scratchPath2, color = preset.secondaryColor.copy(alpha = alpha), style = outlineStroke)
}

// 10. Beat-Triggered Flash Bloom / Supernova
fun DrawScope.renderBeatFlashBloom(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val isFlash = isPlaying && bass > 0.55f
    val maxRadius = minOf(size.width, size.height) * 0.48f

    // Concentric Supernova Shockwaves
    val shockwaves = if (scratchPad.isPotatoMode) 3 else 5
    for (s in 0 until shockwaves) {
        val sProgress = ((s + time * 2.0f * preset.motionSpeed) % shockwaves) / shockwaves
        val r = (sProgress * maxRadius + (bass * 25.dp.toPx())).coerceAtLeast(0.5f)
        val sAlpha = ((1f - sProgress) * (if (isFlash) 0.95f else 0.45f) * alpha).coerceIn(0f, 1f)

        drawCircle(
            color = if (s % 2 == 0) preset.primaryColor.copy(alpha = sAlpha) else preset.secondaryColor.copy(alpha = sAlpha),
            radius = r,
            center = center,
            style = scratchPad.getStroke((3.5f * (1f - sProgress)).coerceAtLeast(1f).dp.toPx())
        )
    }

    // Radial Supernova Light Beams
    val beams = if (scratchPad.isPotatoMode) 8 else 16
    for (b in 0 until beams) {
        val angle = (b * 2 * PI / beams) + (time * 0.3f)
        val beamLen = maxRadius * (0.6f + bass * 0.65f)
        val endX = center.x + cos(angle).toFloat() * beamLen
        val endY = center.y + sin(angle).toFloat() * beamLen
        drawLine(
            color = Color.White.copy(alpha = (if (isFlash) 0.9f else 0.4f) * alpha),
            start = center,
            end = Offset(endX, endY),
            strokeWidth = (2.dp.toPx() + if (isFlash) 3.dp.toPx() else 0f)
        )
    }

    // Core Flash Singularity
    val coreR = 15.dp.toPx() + (bass * 35.dp.toPx())
    drawCircle(
        color = Color.White.copy(alpha = alpha),
        radius = coreR,
        center = center
    )
}

// 11. Aurora Borealis / Plasma Ribbon Curtains
fun DrawScope.renderAuroraPlasmaCurtains(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val layers = if (scratchPad.isPotatoMode) 2 else if (scratchPad.isLowPowerMode) 3 else 4
    val steps = (preset.particleCount.coerceIn(20, 150) * scratchPad.detailScale).toInt().coerceIn(16, 120)
    val widthStep = size.width / steps

    for (l in 0 until layers) {
        scratchPad.scratchPath1.reset()
        val layerPhase = time * (0.8f + l * 0.25f) * preset.motionSpeed
        val baseY = size.height * (0.35f + l * 0.12f)

        for (i in 0..steps) {
            val x = i * widthStep
            val xNorm = i.toFloat() / steps
            val fftIdx = (i * 2 + l * 4) % maxOf(1, snapshot.fftMagnitudes.size)
            val audioMod = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 45.dp.toPx() * preset.sensitivity else 0f

            val wave = (sin(xNorm * 5.0 + layerPhase) * 25.dp.toPx() + cos(xNorm * 3.0 - layerPhase * 0.7) * 18.dp.toPx()).toFloat()
            val y = baseY + wave + audioMod

            if (i == 0) scratchPad.scratchPath1.moveTo(x, y) else scratchPad.scratchPath1.lineTo(x, y)
        }

        val curtainCol = if (l % 2 == 0) preset.primaryColor else preset.secondaryColor
        drawPath(
            path = scratchPad.scratchPath1,
            color = curtainCol.copy(alpha = (alpha * (0.75f - l * 0.12f)).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }),
            style = scratchPad.getStroke((5.dp.toPx() + (3 - l).dp.toPx()).coerceAtLeast(1f), cap = StrokeCap.Round)
        )
    }
}

// 12. Sacred Geometry Mandala / Sri Yantra Morpher
fun DrawScope.renderSacredMandalaMorph(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val maxR = minOf(size.width, size.height) * 0.40f * (1f + bass * 0.15f)
    val petallayers = 3

    for (l in 1..petallayers) {
        val petals = 6 * l
        val layerR = (maxR / petallayers) * l
        val rot = time * (0.2f / l) * preset.motionSpeed

        rotate(degrees = (rot * 180f / PI.toFloat()), pivot = center) {
            for (p in 0 until petals) {
                val angle = (p * 2 * PI / petals)
                val px = center.x + cos(angle).toFloat() * (layerR * 0.6f)
                val py = center.y + sin(angle).toFloat() * (layerR * 0.6f)

                drawCircle(
                    color = if (l % 2 == 0) preset.primaryColor.copy(alpha = alpha * 0.45f) else preset.secondaryColor.copy(alpha = alpha * 0.45f),
                    radius = layerR * 0.4f,
                    center = Offset(px, py),
                    style = scratchPad.getStroke(1.5.dp.toPx())
                )
            }
        }
    }

    // Outer Harmonic Ring
    drawCircle(
        color = preset.primaryColor.copy(alpha = alpha * 0.85f),
        radius = maxR,
        center = center,
        style = scratchPad.getStroke(2.dp.toPx())
    )
}

// 13. Quantum Wave Interference
fun DrawScope.renderQuantumInterference(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val slitSeparation = minOf(size.width, size.height) * 0.22f
    val slit1 = Offset(center.x - slitSeparation / 2f, center.y)
    val slit2 = Offset(center.x + slitSeparation / 2f, center.y)

    val maxR = minOf(size.width, size.height) * 0.44f
    val waveCount = preset.particleCount.coerceIn(3, 20)

    for (w in 1..waveCount) {
        val r = (w.toFloat() / waveCount) * maxR + (time * 15f * preset.motionSpeed) % (maxR / waveCount)
        val wAlpha = ((1f - (w.toFloat() / waveCount)) * alpha * 0.7f).coerceIn(0f, 1f)

        drawCircle(
            color = preset.primaryColor.copy(alpha = wAlpha),
            radius = r,
            center = slit1,
            style = scratchPad.getStroke(1.5.dp.toPx())
        )
        drawCircle(
            color = preset.secondaryColor.copy(alpha = wAlpha),
            radius = r,
            center = slit2,
            style = scratchPad.getStroke(1.5.dp.toPx())
        )
    }
}

// 14. Audio Electric Lightning / Tesla Coil Arcs
fun DrawScope.renderElectricTeslaLightning(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val numBolts = 6
    val maxReach = minOf(size.width, size.height) * 0.42f

    for (b in 0 until numBolts) {
        val baseAngle = (b * 2 * PI / numBolts) + (time * 0.5f)
        val endPoint = Offset(
            center.x + cos(baseAngle).toFloat() * maxReach,
            center.y + sin(baseAngle).toFloat() * maxReach
        )

        scratchPad.scratchPath1.reset()
        scratchPad.scratchPath1.moveTo(center.x, center.y)

        val segments = 6
        var curr = center
        for (s in 1..segments) {
            val frac = s.toFloat() / segments
            val target = Offset(
                center.x + (endPoint.x - center.x) * frac,
                center.y + (endPoint.y - center.y) * frac
            )
            val jitter = if (s < segments) (sin(b * 5.0 + s * 3.0 + time * 12.0) * 18.dp.toPx() * (1f + bass)).toFloat() else 0f
            val next = Offset(target.x - sin(baseAngle).toFloat() * jitter, target.y + cos(baseAngle).toFloat() * jitter)
            scratchPad.scratchPath1.lineTo(next.x, next.y)
            curr = next
        }

        drawPath(
            path = scratchPad.scratchPath1,
            color = if (b % 2 == 0) preset.primaryColor.copy(alpha = alpha) else Color.White.copy(alpha = alpha),
            style = scratchPad.getStroke((2.5.dp.toPx() + bass * 3.dp.toPx()), cap = StrokeCap.Round)
        )
    }

    // Tesla Central Plasma Sphere
    drawCircle(
        color = preset.secondaryColor.copy(alpha = alpha * 0.85f),
        radius = 16.dp.toPx() + bass * 12.dp.toPx(),
        center = center
    )
}

// 15. Crystal Prism & Chromatic Dispersion
fun DrawScope.renderCrystalPrismDispersion(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val prismRadius = minOf(size.width, size.height) * 0.28f
    val sides = 6
    val rot = time * 0.35f * preset.motionSpeed

    rotate(degrees = (rot * 180f / PI.toFloat()), pivot = center) {
        scratchPad.scratchPath1.reset()
        for (i in 0..sides) {
            val angle = i * 2 * PI / sides
            val px = center.x + cos(angle).toFloat() * prismRadius
            val py = center.y + sin(angle).toFloat() * prismRadius
            if (i == 0) scratchPad.scratchPath1.moveTo(px, py) else scratchPad.scratchPath1.lineTo(px, py)
        }
        scratchPad.scratchPath1.close()

        // Crystal Prism Face Refractions
        drawPath(
            path = scratchPad.scratchPath1,
            color = preset.primaryColor.copy(alpha = alpha * 0.25f)
        )
        drawPath(
            path = scratchPad.scratchPath1,
            color = Color.White.copy(alpha = alpha * 0.85f),
            style = scratchPad.getStroke(2.dp.toPx())
        )

        // Internal Dispersion Lines
        for (i in 0 until sides) {
            val angle1 = i * 2 * PI / sides
            val angle2 = ((i + 3) % sides) * 2 * PI / sides
            drawLine(
                color = preset.secondaryColor.copy(alpha = alpha * 0.55f),
                start = Offset(center.x + cos(angle1).toFloat() * prismRadius, center.y + sin(angle1).toFloat() * prismRadius),
                end = Offset(center.x + cos(angle2).toFloat() * prismRadius, center.y + sin(angle2).toFloat() * prismRadius),
                strokeWidth = 1.2.dp.toPx()
            )
        }
    }
}

// 16. Black Hole & Accretion Vortex
fun DrawScope.renderBlackHoleAccretion(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val bass = snapshot.bassEnergy * preset.beatResponse
    val eventHorizonR = minOf(size.width, size.height) * 0.16f
    val accretionR = eventHorizonR * (2.8f + bass * 0.6f)

    // Swirling Relativistic Accretion Disk
    val rings = preset.particleCount.coerceIn(3, 16)
    for (r in 1..rings) {
        val ringFraction = r.toFloat() / rings
        val rad = eventHorizonR + ringFraction * (accretionR - eventHorizonR)
        val swirlAngle = time * (2.5f / sqrt(r.toFloat())) * preset.motionSpeed

        rotate(degrees = (swirlAngle * 180f / PI.toFloat()), pivot = center) {
            val ovalAlpha = ((1f - ringFraction) * alpha * 0.85f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            drawOval(
                color = if (r % 2 == 0) preset.primaryColor.copy(alpha = ovalAlpha) else preset.secondaryColor.copy(alpha = ovalAlpha),
                topLeft = Offset(center.x - rad, center.y - rad * 0.42f),
                size = Size(rad * 2, rad * 0.84f),
                style = scratchPad.getStroke((2f + (1f - ringFraction) * 3f).dp.toPx().coerceAtLeast(1f))
            )
        }
    }

    // Pitch Black Singularity Event Horizon
    drawCircle(
        color = Color(0xFF050505),
        radius = eventHorizonR,
        center = center
    )
    drawCircle(
        color = preset.primaryColor.copy(alpha = alpha * 0.8f),
        radius = eventHorizonR,
        center = center,
        style = scratchPad.getStroke(2.dp.toPx())
    )
}

// 17. Möbius Soundwave Ribbon
fun DrawScope.renderMobiusSoundwaveRibbon(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val R = minOf(size.width, size.height) * 0.28f
    val vWidth = 24.dp.toPx()
    val steps = preset.particleCount.coerceIn(30, 150)
    val rot = time * 0.4f * preset.motionSpeed

    scratchPad.scratchPath1.reset()
    scratchPad.scratchPath2.reset()

    for (i in 0..steps) {
        val u = (i.toDouble() / steps) * 2 * PI
        val fftIdx = (i * 2) % maxOf(1, snapshot.fftMagnitudes.size)
        val audioWave = if (isPlaying && snapshot.fftMagnitudes.isNotEmpty()) snapshot.fftMagnitudes[fftIdx] * 16.dp.toPx() * preset.sensitivity else 0f

        val edge1 = vWidth + audioWave
        val edge2 = -vWidth - audioWave

        val x1 = (R + edge1 * cos(u / 2.0)) * cos(u + rot)
        val y1 = (R + edge1 * cos(u / 2.0)) * sin(u + rot)

        val x2 = (R + edge2 * cos(u / 2.0)) * cos(u + rot)
        val y2 = (R + edge2 * cos(u / 2.0)) * sin(u + rot)

        if (i == 0) {
            scratchPad.scratchPath1.moveTo(center.x + x1.toFloat(), center.y + y1.toFloat())
            scratchPad.scratchPath2.moveTo(center.x + x2.toFloat(), center.y + y2.toFloat())
        } else {
            scratchPad.scratchPath1.lineTo(center.x + x1.toFloat(), center.y + y1.toFloat())
            scratchPad.scratchPath2.lineTo(center.x + x2.toFloat(), center.y + y2.toFloat())
        }
    }

    drawPath(scratchPad.scratchPath1, preset.primaryColor.copy(alpha = alpha), style = scratchPad.getStroke(2.dp.toPx()))
    drawPath(scratchPad.scratchPath2, preset.secondaryColor.copy(alpha = alpha), style = scratchPad.getStroke(2.dp.toPx()))
}

// 18. Retro Radar & Sonar Sweep
fun DrawScope.renderSonarRadarSweep(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val maxRadius = minOf(size.width, size.height) * 0.42f
    val sweepAngle = ((time * 2.2f * preset.motionSpeed) % (2f * PI.toFloat()))

    // Concentric Range Rings
    val rings = preset.particleCount.coerceIn(2, 8)
    for (r in 1..rings) {
        val rad = (r.toFloat() / rings) * maxRadius
        drawCircle(
            color = preset.primaryColor.copy(alpha = alpha * 0.4f),
            radius = rad,
            center = center,
            style = scratchPad.getStroke(1.2.dp.toPx())
        )
    }

    // Crosshairs
    drawLine(color = preset.primaryColor.copy(alpha = alpha * 0.35f), start = Offset(center.x - maxRadius, center.y), end = Offset(center.x + maxRadius, center.y), strokeWidth = 1.dp.toPx())
    drawLine(color = preset.primaryColor.copy(alpha = alpha * 0.35f), start = Offset(center.x, center.y - maxRadius), end = Offset(center.x, center.y + maxRadius), strokeWidth = 1.dp.toPx())

    // Rotating Sweep Radar Line
    val sweepEnd = Offset(
        center.x + cos(sweepAngle).toFloat() * maxRadius,
        center.y + sin(sweepAngle).toFloat() * maxRadius
    )
    drawLine(
        color = Color.White.copy(alpha = alpha * 0.9f),
        start = center,
        end = sweepEnd,
        strokeWidth = 2.dp.toPx()
    )

    // Radar Phosphor Trail Sweep Arc
    drawArc(
        brush = scratchPad.getSweepGradient4(
            c0 = Color.Transparent,
            c1 = preset.primaryColor.copy(alpha = (alpha * 0.25f).coerceIn(0f, 1f)),
            c2 = preset.primaryColor.copy(alpha = (alpha * 0.4f).coerceIn(0f, 1f)),
            c3 = Color.Transparent,
            center = center
        ),
        startAngle = (sweepAngle * 180f / PI.toFloat()) - 45f,
        sweepAngle = 45f,
        useCenter = true,
        topLeft = Offset(center.x - maxRadius, center.y - maxRadius),
        size = Size(maxRadius * 2, maxRadius * 2)
    )
}

// 19. Cybernetic Laser Spirograph
fun DrawScope.renderCyberSpirographLaser(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val R = minOf(size.width, size.height) * 0.26f
    val r = R * 0.42f
    val d = r * (0.8f + (if (isPlaying) snapshot.bassEnergy * 0.4f else 0f))
    val steps = (preset.particleCount.coerceIn(40, 300) * scratchPad.detailScale).toInt().coerceIn(32, 220)
    val rot = time * 0.6f * preset.motionSpeed

    scratchPad.scratchPath1.reset()
    for (i in 0..steps) {
        val theta = (i.toDouble() / steps) * 4 * PI
        val x = (R - r) * cos(theta + rot) + d * cos((R - r) * (theta + rot) / r)
        val y = (R - r) * sin(theta + rot) - d * sin((R - r) * (theta + rot) / r)

        if (i == 0) scratchPad.scratchPath1.moveTo(center.x + x.toFloat(), center.y + y.toFloat())
        else scratchPad.scratchPath1.lineTo(center.x + x.toFloat(), center.y + y.toFloat())
    }

    drawPath(
        path = scratchPad.scratchPath1,
        color = preset.primaryColor.copy(alpha = alpha * 0.9f),
        style = scratchPad.getStroke(2.dp.toPx(), join = StrokeJoin.Round)
    )
    if (!scratchPad.isPotatoMode) {
        drawPath(
            path = scratchPad.scratchPath1,
            color = preset.secondaryColor.copy(alpha = (alpha * 0.35f * preset.glowIntensity).coerceIn(0f, 1f)),
            style = scratchPad.getStroke(6.dp.toPx(), join = StrokeJoin.Round)
        )
    }
}

// 20. Chladni Acoustic Resonance Plate
fun DrawScope.renderChladniAcousticPlate(
    preset: VisualizerPreset,
    time: Float,
    isPlaying: Boolean,
    alpha: Float,
    snapshot: VisualizerSnapshot,
    scratchPad: VisualizerScratchPad
) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val plateSize = minOf(size.width, size.height) * 0.42f
    val m = preset.geometryMode.ordinal.coerceIn(1, 6)
    val n = preset.particleCount.coerceIn(2, 16)
    val bass = snapshot.bassEnergy * preset.beatResponse

    // Draw Chladni Vibrational Plate Boundary
    drawRect(
        color = preset.primaryColor.copy(alpha = alpha * 0.5f),
        topLeft = Offset(center.x - plateSize, center.y - plateSize),
        size = Size(plateSize * 2, plateSize * 2),
        style = scratchPad.getStroke(2.dp.toPx())
    )

    // Chladni Sand Particles Settling Along Nodal Lines
    val particleCount = scratchPad.chladniParticlesX.size.coerceAtMost((preset.glowIntensity * 120).toInt().coerceAtLeast(20))
    for (i in 0 until particleCount) {
        val px = scratchPad.chladniParticlesX[i] * (plateSize / 200f)
        val py = scratchPad.chladniParticlesY[i] * (plateSize / 200f)

        // Nodal line equation: a*sin(n*pi*x)*sin(m*pi*y) - b*sin(m*pi*x)*sin(n*pi*y) = 0
        val nodalVal = (sin(n * PI * px / plateSize) * sin(m * PI * py / plateSize) - cos(m * PI * px / plateSize) * cos(n * PI * py / plateSize)).toFloat()
        val pAlpha = (abs(nodalVal) * alpha).coerceIn(0.2f, 1f)

        drawCircle(
            color = if (i % 2 == 0) preset.primaryColor.copy(alpha = pAlpha) else preset.secondaryColor.copy(alpha = pAlpha),
            radius = (1.8f + bass * 2f).dp.toPx(),
            center = Offset(center.x + px, center.y + py)
        )
    }
}
