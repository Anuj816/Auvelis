package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlin.math.roundToInt

@Composable
fun FrequencyResponseCurveCanvas(
    eqGains: List<Float>,
    bandCount: Int,
    freqLabels: List<String>,
    primaryColor: Color,
    secondaryColor: Color,
    gridColor: Color,
    backgroundColor: Color,
    gainRange: Float = 12f,
    onGainChange: (Int, Float) -> Unit
) {
    val currentOnGainChange by rememberUpdatedState(onGainChange)
    val currentGains by rememberUpdatedState(eqGains)
    val safeBandCount = bandCount.coerceIn(2, 31)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            shape = ObsidianShapes.Dp14,
            color = backgroundColor,
            border = BorderStroke(0.75.dp, gridColor),
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .pointerInput(safeBandCount) {
                    val padXPx = 12.dp.toPx()
                    val padYPx = 14.dp.toPx()
                    fun applyDrag(pos: Offset) {
                        val innerW = (size.width - padXPx * 2f).coerceAtLeast(1f)
                        val innerH = (size.height - padYPx * 2f).coerceAtLeast(1f)
                        val stepX = innerW / (safeBandCount - 1).toFloat()
                        val idx = (((pos.x - padXPx) / stepX).roundToInt()).coerceIn(0, safeBandCount - 1)
                        val normY = ((pos.y - padYPx) / innerH).coerceIn(0f, 1f)
                        val db = ((0.5f - normY) * 2f * gainRange).coerceIn(-gainRange, gainRange)
                        currentOnGainChange(idx, db)
                    }
                    // Scroll-friendly ownership: a drag only edits EQ when it starts near
                    // an actual curve point. Touches elsewhere on the graph are left
                    // unconsumed so the surrounding LazyColumn/page owns the scroll.
                    var eqMode = false
                    var dragStartPos = Offset.Zero
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragStartPos = offset
                            val innerW = (size.width - padXPx * 2f).coerceAtLeast(1f)
                            val innerH = (size.height - padYPx * 2f).coerceAtLeast(1f)
                            val stepX = innerW / (safeBandCount - 1).toFloat()
                            val gains = currentGains
                            var nearest = Float.MAX_VALUE
                            for (i in 0 until safeBandCount) {
                                val db = gains.getOrElse(i) { 0f }.coerceIn(-gainRange, gainRange)
                                val normY = 0.5f - (db / (2f * gainRange))
                                val px = padXPx + i * stepX
                                val py = padYPx + (normY * innerH).coerceIn(4f, innerH - 4f)
                                val d = kotlin.math.hypot(offset.x - px, offset.y - py)
                                if (d < nearest) nearest = d
                            }
                            eqMode = nearest <= 64.dp.toPx()
                            if (eqMode) applyDrag(offset)
                        },
                        onDrag = { change, _ ->
                            if (!eqMode) {
                                // Horizontal-dominant drags anywhere on the graph
                                // engage EQ editing (page still owns vertical scrolls).
                                val dx = change.position.x - dragStartPos.x
                                val dy = change.position.y - dragStartPos.y
                                if (kotlin.math.abs(dx) > 40.dp.toPx() &&
                                    kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f
                                ) {
                                    eqMode = true
                                }
                            }
                            if (eqMode) {
                                applyDrag(change.position)
                                change.consume()
                            }
                        }
                    )
                }
        ) {
            val gainsSnapshot = remember(eqGains) { eqGains.toList() }
            val curvePath = remember { Path() }
            val fillPath = remember { Path() }
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .padding(horizontal = 12.dp, vertical = 14.dp)
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        val midY = h / 2f
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        val gridStrokePx = 1.dp.toPx()
                        val midStrokePx = 1.4.dp.toPx()
                        val gridAlpha55 = gridColor.copy(alpha = 0.55f)
                        val gridAlpha35 = gridColor.copy(alpha = 0.35f)
                        val outerDotR = 5.dp.toPx()
                        val innerDotR = 3.2.dp.toPx()

                        val count = safeBandCount
                        val safeW = w.coerceAtLeast(1f)
                        val safeH = h.coerceAtLeast(10f)
                        val stepX = safeW / (count - 1).toFloat()
                        val pts = Array(count) { idx ->
                            val db = gainsSnapshot.getOrElse(idx) { 0f }.coerceIn(-gainRange, gainRange)
                            val normY = 0.5f - (db / (2f * gainRange))
                            Offset(idx * stepX, (normY * safeH).coerceIn(4f, safeH - 4f))
                        }
                        val firstPt = pts.firstOrNull() ?: Offset.Zero
                        val lastPt = pts.lastOrNull() ?: Offset(safeW, midY)

                        curvePath.reset()
                        curvePath.moveTo(firstPt.x, firstPt.y)
                        for (i in 0 until pts.size - 1) {
                            val p0 = pts[i]
                            val p1 = pts[i + 1]
                            val ctrlX = (p0.x + p1.x) / 2f
                            curvePath.cubicTo(ctrlX, p0.y, ctrlX, p1.y, p1.x, p1.y)
                        }

                        fillPath.reset()
                        fillPath.addPath(curvePath)
                        fillPath.lineTo(lastPt.x, midY)
                        fillPath.lineTo(firstPt.x, midY)
                        fillPath.close()

                        val fillBrush = Brush.verticalGradient(
                            listOf(primaryColor.copy(alpha = 0.28f), secondaryColor.copy(alpha = 0.05f))
                        )
                        val lineBrush = Brush.horizontalGradient(listOf(primaryColor, secondaryColor))
                        val lineStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        val quarterY = h * 0.25f
                        val threeQuarterY = h * 0.75f

                        onDrawBehind {
                            drawLine(
                                color = gridAlpha55,
                                start = Offset(0f, quarterY),
                                end = Offset(w, quarterY),
                                strokeWidth = gridStrokePx,
                                pathEffect = dashEffect
                            )
                            drawLine(
                                color = gridAlpha55,
                                start = Offset(0f, threeQuarterY),
                                end = Offset(w, threeQuarterY),
                                strokeWidth = gridStrokePx,
                                pathEffect = dashEffect
                            )
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, midY),
                                end = Offset(w, midY),
                                strokeWidth = midStrokePx
                            )

                            for (pt in pts) {
                                drawLine(
                                    color = gridAlpha35,
                                    start = Offset(pt.x, 0f),
                                    end = Offset(pt.x, h),
                                    strokeWidth = gridStrokePx
                                )
                            }

                            drawPath(path = fillPath, brush = fillBrush)
                            drawPath(path = curvePath, brush = lineBrush, style = lineStroke)

                            for (pt in pts) {
                                drawCircle(color = backgroundColor, radius = outerDotR, center = pt)
                                drawCircle(color = primaryColor, radius = innerDotR, center = pt)
                            }
                        }
                    }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val axisLabels = remember(freqLabels) {
                if (freqLabels.size <= 10) freqLabels
                else listOf(
                    freqLabels.first(),
                    freqLabels[freqLabels.size / 4],
                    freqLabels[freqLabels.size / 2],
                    freqLabels[(freqLabels.size * 3) / 4],
                    freqLabels.last()
                )
            }
            axisLabels.forEach { lbl ->
                Text(
                    text = lbl,
                    color = ObsidianTheme.colors.textMuted,
                    fontSize = 9.sp,
                    fontFamily = ObsidianTheme.bodyFont
                )
            }
        }
        Text(
            text = "Drag points on the curve to adjust bands",
            color = ObsidianTheme.colors.textMuted,
            fontSize = 10.sp,
            fontFamily = ObsidianTheme.bodyFont,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}
