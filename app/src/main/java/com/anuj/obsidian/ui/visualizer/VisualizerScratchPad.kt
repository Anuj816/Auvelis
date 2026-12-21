package com.anuj.obsidian.ui.visualizer

class VisualizerScratchPad {
    val telemetry = AudioTelemetrySnapshot()
    val snapshotScratch = VisualizerSnapshot.createScratch()
    val particleX = FloatArray(1024)
    val particleY = FloatArray(1024)
    val scratchPath1 = androidx.compose.ui.graphics.Path()
    val scratchPath2 = androidx.compose.ui.graphics.Path()
    val scratchPath3 = androidx.compose.ui.graphics.Path()

    val starX = FloatArray(1024)
    val starY = FloatArray(1024)
    val starZ = FloatArray(1024)

    val voronoiSitesX = FloatArray(256)
    val voronoiSitesY = FloatArray(256)

    val galaxyStarsRadius = FloatArray(512)
    val galaxyStarsAngle = FloatArray(512)
    val galaxyStarsArm = IntArray(512)

    val fluidNodesX = FloatArray(512)
    val fluidNodesY = FloatArray(512)

    val chladniParticlesX = FloatArray(512)
    val chladniParticlesY = FloatArray(512)

    val matrixDropsY = FloatArray(512)
    val matrixDropsSpeed = FloatArray(512)

    init {
        // Deterministic seeds so procedural visuals are rich on frame one instead of zero-initialized.
        var seed = 0x5EED1234
        fun nextUnit(): Float {
            seed = seed * 1664525 + 1013904223
            return ((seed ushr 8) and 0xFFFFFF) / 16777215f
        }
        for (i in galaxyStarsRadius.indices) {
            val t = nextUnit()
            galaxyStarsRadius[i] = 14f + t * t * 336f
            galaxyStarsAngle[i] = nextUnit() * 6.2831855f
            galaxyStarsArm[i] = i and 3
        }
        for (i in chladniParticlesX.indices) {
            chladniParticlesX[i] = (nextUnit() * 2f - 1f) * 195f
            chladniParticlesY[i] = (nextUnit() * 2f - 1f) * 195f
        }
        for (i in matrixDropsY.indices) {
            matrixDropsY[i] = -nextUnit() * 160f
            matrixDropsSpeed[i] = 2.5f + nextUnit() * 7.5f
        }
    }

    val tesseractOuterOffsets = Array(8) { androidx.compose.ui.geometry.Offset.Zero }
    val tesseractInnerOffsets = Array(8) { androidx.compose.ui.geometry.Offset.Zero }
    val tesseractEdges = listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 0,
        4 to 5, 5 to 6, 6 to 7, 7 to 4,
        0 to 4, 1 to 5, 2 to 6, 3 to 7
    )

    // Additional buffers for the 16 new high-performance canvas visualizers
    val fireworkX = FloatArray(512)
    val fireworkY = FloatArray(512)
    val fireworkVx = FloatArray(512)
    val fireworkVy = FloatArray(512)
    val fireworkAge = FloatArray(512)

    val neuralNodeX = FloatArray(256)
    val neuralNodeY = FloatArray(256)
    val neuralNodeLayer = IntArray(256)

    val circuitTraceX1 = FloatArray(256)
    val circuitTraceY1 = FloatArray(256)
    val circuitTraceX2 = FloatArray(256)
    val circuitTraceY2 = FloatArray(256)

    val lifeGrid = BooleanArray(1024)
    val lifeGridNext = BooleanArray(1024)

    val terrainHeights = FloatArray(1024)
    val terrainGridX = FloatArray(1024)
    val terrainGridY = FloatArray(1024)
    val terrainGridAlpha = FloatArray(128)

    // Adaptive performance hints populated each frame by renderObsidianVisualizer
    var detailScale: Float = 1.0f
    var isLowPowerMode: Boolean = false
    var isPotatoMode: Boolean = false

    // High-performance direct cache for Stroke, PathEffect, and Brush objects across 60fps rendering passes
    private val strokeCache = java.util.HashMap<Long, androidx.compose.ui.graphics.drawscope.Stroke>(64)
    private val pathEffectCache = java.util.HashMap<Int, androidx.compose.ui.graphics.PathEffect>(16)
    private val gradientCache = java.util.HashMap<Long, androidx.compose.ui.graphics.Brush>(64)

    fun getCornerPathEffect(radius: Float): androidx.compose.ui.graphics.PathEffect {
        val qRad = (radius * 2f).toInt().coerceAtLeast(1)
        return pathEffectCache.getOrPut(qRad) {
            if (pathEffectCache.size > 64) pathEffectCache.clear()
            androidx.compose.ui.graphics.PathEffect.cornerPathEffect(qRad / 2f)
        }
    }

    fun getStroke(
        width: Float,
        cap: androidx.compose.ui.graphics.StrokeCap = androidx.compose.ui.graphics.StrokeCap.Butt,
        join: androidx.compose.ui.graphics.StrokeJoin = androidx.compose.ui.graphics.StrokeJoin.Miter,
        cornerRadius: Float = 0f
    ): androidx.compose.ui.graphics.drawscope.Stroke {
        val safeWidth = if (width.isFinite()) width.coerceAtLeast(0.1f) else 1f
        val quantizedWidth = (safeWidth * 10f).toInt()
        val quantizedCorner = (cornerRadius * 2f).toInt().coerceAtLeast(0)
        val key = (quantizedWidth.toLong() shl 28) or
            ((quantizedCorner.toLong() and 0xFFFL) shl 16) or
            ((cap.hashCode() and 0xFF).toLong() shl 8) or
            (join.hashCode() and 0xFF).toLong()
        var stroke = strokeCache[key]
        if (stroke == null) {
            if (strokeCache.size > 256) {
                strokeCache.clear()
            }
            val effect = if (quantizedCorner > 0) getCornerPathEffect(quantizedCorner / 2f) else null
            stroke = androidx.compose.ui.graphics.drawscope.Stroke(
                width = safeWidth,
                cap = cap,
                join = join,
                pathEffect = effect
            )
            strokeCache[key] = stroke
        }
        return stroke
    }

    fun getRadialGradient(
        color1: androidx.compose.ui.graphics.Color,
        color2: androidx.compose.ui.graphics.Color,
        center: androidx.compose.ui.geometry.Offset,
        radius: Float
    ): androidx.compose.ui.graphics.Brush {
        val safeRad = if (radius.isFinite()) radius.coerceAtLeast(1f) else 1f
        val qRad = (safeRad / 4f).toInt()
        val qX = (center.x / 8f).toInt()
        val qY = (center.y / 8f).toInt()
        var key = color1.value.toLong() * 31L + color2.value.toLong()
        key = key * 31L + qRad.toLong()
        key = key * 31L + qX.toLong()
        key = key * 31L + qY.toLong()
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) {
                gradientCache.clear()
            }
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(color1, color2),
                center = center,
                radius = safeRad
            )
            gradientCache[key] = brush
        }
        return brush
    }

    fun getRadialGradient3(
        color1: androidx.compose.ui.graphics.Color,
        color2: androidx.compose.ui.graphics.Color,
        color3: androidx.compose.ui.graphics.Color,
        center: androidx.compose.ui.geometry.Offset,
        radius: Float
    ): androidx.compose.ui.graphics.Brush {
        val safeRad = if (radius.isFinite()) radius.coerceAtLeast(1f) else 1f
        val qRad = (safeRad / 4f).toInt()
        val qX = (center.x / 8f).toInt()
        val qY = (center.y / 8f).toInt()
        var key = color1.value.toLong() * 31L + color2.value.toLong()
        key = key * 31L + color3.value.toLong()
        key = key * 31L + qRad.toLong()
        key = key * 31L + (qX shl 16 xor qY).toLong()
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) gradientCache.clear()
            brush = androidx.compose.ui.graphics.Brush.radialGradient(
                colors = listOf(color1, color2, color3),
                center = center,
                radius = safeRad
            )
            gradientCache[key] = brush
        }
        return brush
    }

    fun getVerticalGradient(
        color1: androidx.compose.ui.graphics.Color,
        color2: androidx.compose.ui.graphics.Color,
        startY: Float,
        endY: Float
    ): androidx.compose.ui.graphics.Brush {
        val qStart = (startY / 4f).toInt()
        val qEnd = (endY / 4f).toInt()
        var key = color1.value.toLong() * 31L + color2.value.toLong()
        key = key * 31L + qStart.toLong()
        key = key * 31L + qEnd.toLong()
        key = key xor 0x55AA55AAL
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) gradientCache.clear()
            val safeEnd = if (endY > startY + 0.5f) endY else startY + 1f
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(color1, color2),
                startY = startY,
                endY = safeEnd
            )
            gradientCache[key] = brush
        }
        return brush
    }

    fun getVerticalGradient3(
        color1: androidx.compose.ui.graphics.Color,
        color2: androidx.compose.ui.graphics.Color,
        color3: androidx.compose.ui.graphics.Color,
        startY: Float,
        endY: Float
    ): androidx.compose.ui.graphics.Brush {
        val qStart = (startY / 4f).toInt()
        val qEnd = (endY / 4f).toInt()
        var key = color1.value.toLong() * 31L + color2.value.toLong()
        key = key * 31L + color3.value.toLong()
        key = key * 31L + qStart.toLong()
        key = key * 31L + qEnd.toLong()
        key = key xor 0x33CC33CCL
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) gradientCache.clear()
            val safeEnd = if (endY > startY + 0.5f) endY else startY + 1f
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(color1, color2, color3),
                startY = startY,
                endY = safeEnd
            )
            gradientCache[key] = brush
        }
        return brush
    }

    fun getLinearGradient(
        color1: androidx.compose.ui.graphics.Color,
        color2: androidx.compose.ui.graphics.Color,
        start: androidx.compose.ui.geometry.Offset,
        end: androidx.compose.ui.geometry.Offset
    ): androidx.compose.ui.graphics.Brush {
        val qSx = (start.x / 8f).toInt()
        val qSy = (start.y / 8f).toInt()
        val qEx = (end.x / 8f).toInt()
        val qEy = (end.y / 8f).toInt()
        var key = color1.value.toLong() * 31L + color2.value.toLong()
        key = key * 31L + ((qSx shl 16) xor qSy).toLong()
        key = key * 31L + ((qEx shl 16) xor qEy).toLong()
        key = key xor 0x1A2B3C4DL
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) gradientCache.clear()
            brush = androidx.compose.ui.graphics.Brush.linearGradient(
                colors = listOf(color1, color2),
                start = start,
                end = end
            )
            gradientCache[key] = brush
        }
        return brush
    }

    fun getSweepGradient4(
        c0: androidx.compose.ui.graphics.Color,
        c1: androidx.compose.ui.graphics.Color,
        c2: androidx.compose.ui.graphics.Color,
        c3: androidx.compose.ui.graphics.Color,
        center: androidx.compose.ui.geometry.Offset
    ): androidx.compose.ui.graphics.Brush {
        val qX = (center.x / 8f).toInt()
        val qY = (center.y / 8f).toInt()
        var key = c0.value.toLong() * 31L + c1.value.toLong()
        key = key * 31L + c2.value.toLong()
        key = key * 31L + c3.value.toLong()
        key = key * 31L + ((qX shl 16) xor qY).toLong()
        key = key xor 0x77EE77EEL
        var brush = gradientCache[key]
        if (brush == null) {
            if (gradientCache.size > 160) gradientCache.clear()
            brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                colors = listOf(c0, c1, c2, c3, c0),
                center = center
            )
            gradientCache[key] = brush
        }
        return brush
    }
}
