package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val RTA_GRID_DB_STEPS = floatArrayOf(-12f, -6f, 0f, 6f, 12f)
private val RTA_VERTICAL_GRID_HZ = doubleArrayOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0)
private val RTA_AXIS_LABELS = listOf("20Hz", "100Hz", "1kHz", "10kHz", "20kHz")
private val LUFS_TICK_FRACTIONS = floatArrayOf(0.25f, 0.5f, 0.75f)
private val RTA_MIN_LOG = ln(20.0)
private val RTA_LOG_SPAN = ln(20000.0) - RTA_MIN_LOG

private fun formatLufsTenths(value: Float): String {
    val safe = if (value.isFinite()) value else -60f
    val tenths = (safe * 10f).roundToInt()
    if (tenths == 0) return "0.0"
    val absT = abs(tenths)
    val whole = absT / 10
    val frac = absT % 10
    return if (tenths < 0) "-$whole.$frac" else "$whole.$frac"
}

private fun formatSignedTenths(value: Float): String {
    val safe = if (value.isFinite()) value else 0f
    val tenths = (safe * 10f).roundToInt()
    val absT = abs(tenths)
    val whole = absT / 10
    val frac = absT % 10
    val sign = if (tenths < 0) '-' else '+'
    return "$sign$whole.$frac"
}

private fun formatSignedHundredths(value: Float): String {
    val safe = if (value.isFinite()) value else 0f
    val hundredths = (safe * 100f).roundToInt()
    val absH = abs(hundredths)
    val whole = absH / 100
    val frac = absH % 100
    val sign = if (hundredths < 0) '-' else '+'
    val tens = frac / 10
    val ones = frac % 10
    return "$sign$whole.$tens$ones"
}

@Composable
fun ParametricEqResponseAndRtaCanvas(
    dspState: ObsidianDspState,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val perfTuple by remember {
        DevicePerformanceManager.budgetFlow
            .map { it.frameDelayMs to it.isReducedMotion }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = DevicePerformanceManager.currentBudget.let { it.frameDelayMs to it.isReducedMotion }
    )
    val (perfFrameDelayMs, perfReducedMotion) = perfTuple
    val density = LocalDensity.current
    val isReducedMotion = isObsidianReducedMotion()

    // Non-delegated frame counter read ONLY inside Canvas draw scopes -> zero parent recompositions at 30fps
    val frameTickState = remember { mutableLongStateOf(0L) }
    val momentaryLufsState = remember { mutableFloatStateOf(-24.0f) }
    val shortTermLufsState = remember { mutableFloatStateOf(-24.0f) }
    val truePeakDbState = remember { mutableFloatStateOf(-12.0f) }
    val phaseCorrelationState = remember { mutableFloatStateOf(0.85f) }
    val latestPreampDbState = rememberUpdatedState(dspState.preampGainDb)

    DisposableEffect(Unit) {
        AudioAnalysisEngine.acquireVisualizerConsumer()
        onDispose {
            AudioAnalysisEngine.releaseVisualizerConsumer()
        }
    }

    val lufsScratchState = remember { com.anuj.obsidian.ui.visualizer.VisualizationState.createScratch() }
    val rtaScratchState = remember { com.anuj.obsidian.ui.visualizer.VisualizationState.createScratch() }
    val vectorscopeScratchState = remember { com.anuj.obsidian.ui.visualizer.VisualizationState.createScratch() }

    LaunchedEffect(lifecycleOwner, perfFrameDelayMs, perfReducedMotion) {
        val pollDelayMs = if (perfReducedMotion) {
            100L
        } else {
            perfFrameDelayMs.coerceIn(33L, 100L)
        }
        var localMomentary = momentaryLufsState.floatValue
        var localShortTerm = shortTermLufsState.floatValue
        var localTruePeak = truePeakDbState.floatValue
        var localPhase = phaseCorrelationState.floatValue
        var tickCount = 0

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                AudioAnalysisEngine.readVisualizationStateInto(lufsScratchState)
                val wave = lufsScratchState.waveform
                var sumSq = 0.0
                var peak = 0.0f
                var dotLR = 0.0
                var magL = 0.0
                var magR = 0.0
                val half = wave.size / 2
                for (i in wave.indices) {
                    val s = wave[i]
                    if (!s.isFinite()) continue
                    sumSq += s * s
                    val a = abs(s)
                    if (a > peak) peak = a
                    if (i < half) {
                        val l = s.toDouble()
                        val rRaw = wave[(i + 7) % wave.size]
                        if (rRaw.isFinite()) {
                            val r = rRaw.toDouble()
                            dotLR += l * r
                            magL += l * l
                            magR += r * r
                        }
                    }
                }
                val preampDb = latestPreampDbState.value.takeIf { it.isFinite() } ?: 0f
                val rms = if (wave.isNotEmpty() && sumSq.isFinite() && sumSq >= 0.0) sqrt(sumSq / wave.size) else 0.0
                val instLufs = if (rms > 1e-5 && rms.isFinite()) {
                    (-0.691 + 20.0 * log10(rms) + (preampDb * 0.45)).toFloat().takeIf { it.isFinite() }?.coerceIn(-60f, 0f) ?: -58f
                } else {
                    -58f
                }
                val instPeakDb = if (peak > 1e-5f && peak.isFinite()) {
                    (20.0 * log10(peak.toDouble()) + (preampDb * 0.35)).toFloat().takeIf { it.isFinite() }?.coerceIn(-60f, 2.5f) ?: -60f
                } else {
                    -60f
                }
                localMomentary = (localMomentary * 0.72f + instLufs * 0.28f).takeIf { it.isFinite() }?.coerceIn(-60f, 0f) ?: -58f
                localShortTerm = (localShortTerm * 0.91f + instLufs * 0.09f).takeIf { it.isFinite() }?.coerceIn(-60f, 0f) ?: -58f
                localTruePeak = max(instPeakDb, localTruePeak - 0.45f).takeIf { it.isFinite() }?.coerceIn(-60f, 2.5f) ?: -60f

                val denom = sqrt(magL * magR)
                val instCorr = if (denom > 1e-6 && denom.isFinite()) {
                    (dotLR / denom).toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0.85f
                } else 0.85f
                localPhase = (localPhase * 0.82f + instCorr * 0.18f).takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0.85f

                frameTickState.longValue = frameTickState.longValue + 1L
                // Throttle text-state commits to ~10Hz with 0.1 dB / 0.01 quantization
                if (++tickCount >= 3) {
                    tickCount = 0
                    val qMom = (localMomentary * 10f).roundToInt() * 0.1f
                    val qShort = (localShortTerm * 10f).roundToInt() * 0.1f
                    val qPeak = (localTruePeak * 10f).roundToInt() * 0.1f
                    val qPhase = (localPhase * 100f).roundToInt() * 0.01f
                    if (momentaryLufsState.floatValue != qMom) momentaryLufsState.floatValue = qMom
                    if (shortTermLufsState.floatValue != qShort) shortTermLufsState.floatValue = qShort
                    if (truePeakDbState.floatValue != qPeak) truePeakDbState.floatValue = qPeak
                    if (phaseCorrelationState.floatValue != qPhase) phaseCorrelationState.floatValue = qPhase
                }
                delay(pollDelayMs)
            }
        }
    }

    val curvePoints = remember(
        dspState.isParametricEqEnabled,
        dspState.preampGainDb,
        dspState.parametricBands
    ) {
        DspBiquadResponseCalculator.computeFrequencyResponseCurveDb(
            preampDb = if (dspState.isParametricEqEnabled) dspState.preampGainDb else 0f,
            bands = if (dspState.isParametricEqEnabled) dspState.parametricBands else emptyList(),
            numPoints = 96
        )
    }

    // Precompute normalized X positions and total dB per enabled parametric band outside Canvas draw
    val activeNodeCoords = remember(dspState.parametricBands, dspState.preampGainDb, dspState.isParametricEqEnabled) {
        val enabled = if (dspState.isParametricEqEnabled) dspState.parametricBands.filter { it.enabled } else emptyList()
        FloatArray(enabled.size * 2).also { out ->
            for (idx in enabled.indices) {
                val band = enabled[idx]
                out[idx * 2] = ((ln(band.freqHz.coerceIn(20f, 20000f).toDouble()) - RTA_MIN_LOG) / RTA_LOG_SPAN)
                    .toFloat().coerceIn(0f, 1f)
                out[idx * 2 + 1] = (band.gainDb + dspState.preampGainDb).coerceIn(-18f, 18f)
            }
        }
    }

    // EQ curve visibility eases in/out when bypassing; read only in draw phase so toggling never triggers extra recomposition.
    val eqVisibilityAnim = remember { Animatable(if (dspState.isParametricEqEnabled) 1f else 0f) }
    LaunchedEffect(dspState.isParametricEqEnabled, isReducedMotion) {
        val target = if (dspState.isParametricEqEnabled) 1f else 0f
        if (isReducedMotion) {
            eqVisibilityAnim.snapTo(target)
        } else {
            eqVisibilityAnim.animateTo(target, animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing))
        }
    }

    val reusableEqPath = remember { Path() }
    val reusableFillPath = remember { Path() }
    val reusableLissajousPath = remember { Path() }
    val eqStroke = remember(density) {
        Stroke(
            width = with(density) { 2.2.dp.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    }
    val eqGlowStroke = remember(density) {
        Stroke(
            width = with(density) { 6.dp.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    }
    val lissajousStroke = remember(density) {
        Stroke(
            width = with(density) { 1.4.dp.toPx() },
            cap = StrokeCap.Round
        )
    }
    val lissajousGlowStroke = remember(density) {
        Stroke(
            width = with(density) { 4.dp.toPx() },
            cap = StrokeCap.Round
        )
    }
    val ringStroke = remember(density) {
        Stroke(width = with(density) { 1.dp.toPx() })
    }
    val zeroDbLineColor = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.34f) }
    val gridLineColor = remember(appColors.textMuted) { appColors.textMuted.copy(alpha = 0.14f) }
    val peakHoldLineColor = remember(appColors.secondary) { appColors.secondary.copy(alpha = 0.58f) }
    val nodeHaloColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.26f) }
    val eqFillBrush = remember(appColors.primary, appColors.secondary) {
        Brush.verticalGradient(
            colors = listOf(
                appColors.primary.copy(alpha = 0.26f),
                appColors.secondary.copy(alpha = 0.04f)
            )
        )
    }
    val lufsBarBrush = remember(appColors.primary, appColors.secondary) {
        Brush.horizontalGradient(listOf(appColors.primary, appColors.secondary))
    }
    val crosshairColor = remember(appColors.textMuted) { appColors.textMuted.copy(alpha = 0.22f) }
    val ringColor = remember(appColors.textMuted) { appColors.textMuted.copy(alpha = 0.16f) }
    val lissajousTraceColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.88f) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. Live 64-Band RTA + Parametric EQ Frequency Response Graph
        Surface(
            shape = ObsidianShapes.Dp14,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .height(158.dp)
                .testTag("dsp_rta_eq_response_canvas")
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val _unused = frameTickState.longValue
                    AudioAnalysisEngine.readVisualizationStateInto(rtaScratchState)
                    val bins = rtaScratchState.normalizedBins
                    val peaks = rtaScratchState.peakBins
                    val w = size.width
                    val h = size.height
                    if (w <= 0f || h <= 0f) return@Canvas
                    val plotTop = (22.dp.toPx()).coerceAtMost(h * 0.26f)
                    val plotBottom = (h - 17.dp.toPx()).coerceAtLeast(plotTop + 8f)
                    val plotH = plotBottom - plotTop
                    val midY = (plotTop + plotBottom) * 0.5f
                    val dbScale = plotH * 0.46f
                    val pad4 = minOf(4f, plotH * 0.2f)
                    val pad8 = minOf(8f, plotH * 0.25f)

                    // Vertical logarithmic frequency grid
                    for (freq in RTA_VERTICAL_GRID_HZ) {
                        val x = (((ln(freq) - RTA_MIN_LOG) / RTA_LOG_SPAN).toFloat()).coerceIn(0f, 1f) * w
                        drawLine(
                            color = if (freq == 1000.0) zeroDbLineColor.copy(alpha = 0.18f) else gridLineColor,
                            start = Offset(x, plotTop),
                            end = Offset(x, plotBottom),
                            strokeWidth = 1f
                        )
                    }

                    // Horizontal dB grid: +12dB, +6dB, 0dB, -6dB, -12dB
                    for (db in RTA_GRID_DB_STEPS) {
                        val y = midY - (db / 18f) * dbScale
                        drawLine(
                            color = if (db == 0f) zeroDbLineColor else gridLineColor,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = if (db == 0f) 1.3f else 1f
                        )
                    }

                    // 64-Band Real-Time RTA Spectrum Bars behind EQ Curve
                    val count = minOf(bins.size, peaks.size)
                    if (count > 0) {
                        val slotW = w / count
                        val barW = (slotW * 0.58f).coerceAtLeast(1.4f)
                        val rtaCorner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        for (i in 0 until count) {
                            val x = i * slotW + (slotW - barW) * 0.5f
                            val rawBin = bins[i]
                            val mag = if (rawBin.isFinite()) rawBin.coerceIn(0f, 1f) else 0f
                            val barH = (mag * plotH * 0.92f).coerceIn(minOf(2f, plotH), plotH)
                            drawRoundRect(
                                color = appColors.primary.copy(alpha = 0.14f + mag * 0.28f),
                                topLeft = Offset(x, plotBottom - barH),
                                size = Size(barW, barH),
                                cornerRadius = rtaCorner
                            )
                            val rawPk = peaks[i]
                            val pk = if (rawPk.isFinite()) rawPk.coerceIn(0f, 1f) else 0f
                            val pkY = (plotBottom - pk * plotH * 0.92f).coerceIn(plotTop, (plotBottom - 1f).coerceAtLeast(plotTop))
                            drawLine(
                                color = peakHoldLineColor,
                                start = Offset(x, pkY),
                                end = Offset(x + barW, pkY),
                                strokeWidth = 1.5f
                            )
                        }
                    }

                    // Parametric EQ Composite Frequency Response Curve
                    val eqAlpha = eqVisibilityAnim.value
                    if (curvePoints.isNotEmpty() && eqAlpha > 0.01f) {
                        reusableEqPath.rewind()
                        reusableFillPath.rewind()
                        val stepX = w / (curvePoints.size - 1).coerceAtLeast(1)
                        reusableFillPath.moveTo(0f, midY)
                        for (idx in curvePoints.indices) {
                            val x = idx * stepX
                            val rawDb = curvePoints[idx]
                            val clampedDb = if (rawDb.isFinite()) rawDb.coerceIn(-18f, 18f) else 0f
                            val y = (midY - (clampedDb / 18f) * dbScale).coerceIn(plotTop + pad4, (plotBottom - pad4).coerceAtLeast(plotTop + pad4))
                            if (idx == 0) reusableEqPath.moveTo(x, y) else reusableEqPath.lineTo(x, y)
                            reusableFillPath.lineTo(x, y)
                        }
                        reusableFillPath.lineTo(w, midY)
                        reusableFillPath.close()

                        drawPath(
                            path = reusableFillPath,
                            brush = eqFillBrush,
                            alpha = eqAlpha
                        )
                        drawPath(
                            path = reusableEqPath,
                            color = appColors.primary,
                            alpha = 0.22f * eqAlpha,
                            style = eqGlowStroke
                        )
                        drawPath(
                            path = reusableEqPath,
                            color = appColors.primary,
                            alpha = eqAlpha,
                            style = eqStroke
                        )
                    }

                    // Draw Parametric Band Node Handles (#1, #2, ...)
                    if (eqAlpha > 0.01f && activeNodeCoords.isNotEmpty()) {
                        val haloRadius = 7.5f.dp.toPx()
                        val ringRadius = 4.6f.dp.toPx()
                        val dotRadius = 2.6f.dp.toPx()
                        var n = 0
                        while (n + 1 < activeNodeCoords.size) {
                            val nodeX = activeNodeCoords[n] * w
                            val totalDb = activeNodeCoords[n + 1].takeIf { it.isFinite() } ?: 0f
                            val nodeY = (midY - (totalDb / 18f) * dbScale).coerceIn(plotTop + pad8, (plotBottom - pad8).coerceAtLeast(plotTop + pad8))
                            val center = Offset(nodeX, nodeY)
                            drawCircle(color = nodeHaloColor, radius = haloRadius, center = center, alpha = eqAlpha)
                            drawCircle(color = appColors.secondary, radius = ringRadius, center = center, alpha = eqAlpha)
                            drawCircle(color = appColors.primary, radius = dotRadius, center = center, alpha = eqAlpha)
                            n += 2
                        }
                    }
                }

                // Legend + Scale Badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopStart)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .background(appColors.primary, CircleShape)
                        )
                        Text(
                            text = "EQ",
                            color = appColors.textSecondary,
                            fontSize = 8.sp,
                            fontFamily = ObsidianTheme.monoFont,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                        Box(
                            modifier = Modifier
                                .padding(start = 5.dp)
                                .size(5.dp)
                                .background(appColors.secondary.copy(alpha = 0.85f), CircleShape)
                        )
                        Text(
                            text = "64-BAND RTA",
                            color = appColors.textSecondary,
                            fontSize = 8.sp,
                            fontFamily = ObsidianTheme.monoFont,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    }
                    Text(
                        text = "±18 dB",
                        color = appColors.textMuted,
                        fontSize = 8.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Frequency Axis Overlay Labels
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    RTA_AXIS_LABELS.forEach { lbl ->
                        Text(
                            text = lbl,
                            color = appColors.textMuted,
                            fontSize = 8.sp,
                            fontFamily = ObsidianTheme.monoFont
                        )
                    }
                }
            }
        }

        // 2. Studio Loudness (LUFS / dBTP) & Stereo Lissajous Vectorscope Dock
        Surface(
            shape = ObsidianShapes.Dp14,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("dsp_studio_metering_dock")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Lissajous Stereo Vectorscope (Goniometer)
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.size(70.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val _unused = frameTickState.longValue
                        if (size.width <= 0f || size.height <= 0f) return@Canvas
                        AudioAnalysisEngine.readVisualizationStateInto(vectorscopeScratchState)
                        val wave = vectorscopeScratchState.waveform
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val radius = size.minDimension * 0.42f
                        val padX = minOf(3f, size.width * 0.5f)
                        val padY = minOf(3f, size.height * 0.5f)
                        val maxX = (size.width - padX).coerceAtLeast(padX)
                        val maxY = (size.height - padY).coerceAtLeast(padY)
                        val crossPadY = minOf(4f, size.height * 0.5f)
                        val crossPadX = minOf(4f, size.width * 0.5f)

                        // Guide ring + crosshairs (Mid / Side axes)
                        drawCircle(
                            color = ringColor,
                            radius = radius,
                            center = Offset(cx, cy),
                            style = ringStroke
                        )
                        drawLine(
                            color = crosshairColor,
                            start = Offset(cx, crossPadY),
                            end = Offset(cx, (size.height - crossPadY).coerceAtLeast(crossPadY)),
                            strokeWidth = 1f
                        )
                        drawLine(
                            color = crosshairColor,
                            start = Offset(crossPadX, cy),
                            end = Offset((size.width - crossPadX).coerceAtLeast(crossPadX), cy),
                            strokeWidth = 1f
                        )

                        if (wave.size >= 16) {
                            reusableLissajousPath.rewind()
                            val step = 2
                            var started = false
                            for (i in 0 until wave.size - 8 step step) {
                                val rawL = wave[i]
                                val rawR = wave[(i + 7) % wave.size]
                                val l = if (rawL.isFinite()) rawL.coerceIn(-1f, 1f) else 0f
                                val r = if (rawR.isFinite()) rawR.coerceIn(-1f, 1f) else 0f
                                val mid = (l + r) * 0.707f
                                val side = (l - r) * 0.707f
                                val px = (cx + side * radius).coerceIn(padX, maxX)
                                val py = (cy - mid * radius).coerceIn(padY, maxY)
                                if (!started) {
                                    reusableLissajousPath.moveTo(px, py)
                                    started = true
                                } else {
                                    reusableLissajousPath.lineTo(px, py)
                                }
                            }
                            drawPath(
                                path = reusableLissajousPath,
                                color = lissajousTraceColor,
                                alpha = 0.24f,
                                style = lissajousGlowStroke
                            )
                            drawPath(
                                path = reusableLissajousPath,
                                color = lissajousTraceColor,
                                style = lissajousStroke
                            )
                        }
                    }
                }

                // Isolated leaf composable so ~10Hz numeric metering updates never recompose parent canvases
                DspStudioLoudnessReadout(
                    momentaryLufsProvider = { momentaryLufsState.floatValue },
                    shortTermLufsProvider = { shortTermLufsState.floatValue },
                    truePeakDbProvider = { truePeakDbState.floatValue },
                    phaseCorrelationProvider = { phaseCorrelationState.floatValue },
                    lufsBarBrush = lufsBarBrush,
                    appColors = appColors,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun DspStudioLoudnessReadout(
    momentaryLufsProvider: () -> Float,
    shortTermLufsProvider: () -> Float,
    truePeakDbProvider: () -> Float,
    phaseCorrelationProvider: () -> Float,
    lufsBarBrush: Brush,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    val momentaryLufs = momentaryLufsProvider()
    val shortTermLufs = shortTermLufsProvider()
    val truePeakDb = truePeakDbProvider()
    val phaseCorrelation = phaseCorrelationProvider()
    val isReducedMotion = isObsidianReducedMotion()

    val targetLufsFill = ((momentaryLufs + 48f) / 48f).coerceIn(0.04f, 1f)
    val targetPhase = phaseCorrelation.coerceIn(-1f, 1f)
    // Animatable values are read only inside Canvas draw lambdas -> smooth 60fps motion with no extra recomposition
    val animatedLufsFill = remember { Animatable(targetLufsFill) }
    val animatedPhase = remember { Animatable(targetPhase) }
    LaunchedEffect(targetLufsFill, isReducedMotion) {
        if (isReducedMotion) {
            animatedLufsFill.snapTo(targetLufsFill)
        } else {
            animatedLufsFill.animateTo(targetLufsFill, animationSpec = tween(durationMillis = 96, easing = LinearEasing))
        }
    }
    LaunchedEffect(targetPhase, isReducedMotion) {
        if (isReducedMotion) {
            animatedPhase.snapTo(targetPhase)
        } else {
            animatedPhase.animateTo(targetPhase, animationSpec = tween(durationMillis = 120, easing = LinearEasing))
        }
    }

    val truePeakColor by animateColorAsState(
        targetValue = if (truePeakDb > -0.8f) appColors.secondary else appColors.primary,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "true_peak_color"
    )
    val lufsTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            MeteringTile(
                label = "MOMENTARY",
                value = formatLufsTenths(momentaryLufs),
                unit = "LUFS",
                valueColor = appColors.textPrimary,
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
            MeteringTile(
                label = "SHORT TERM",
                value = formatLufsTenths(shortTermLufs),
                unit = "LUFS",
                valueColor = appColors.textSecondary,
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
            MeteringTile(
                label = "TRUE PEAK",
                value = formatSignedTenths(truePeakDb),
                unit = "dBTP",
                valueColor = truePeakColor,
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
        }

        // Loudness Bar (-48 LUFS .. 0 LUFS) with subdivision ticks
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
        ) {
            val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
            drawRoundRect(
                color = lufsTrackColor,
                size = size,
                cornerRadius = corner
            )
            val fill = animatedLufsFill.value.coerceIn(0.04f, 1f)
            drawRoundRect(
                brush = lufsBarBrush,
                size = Size((size.width * fill).coerceAtLeast(size.height), size.height),
                cornerRadius = corner
            )
            val tickColor = lufsTrackColor
            for (t in LUFS_TICK_FRACTIONS) {
                val x = size.width * t
                drawLine(
                    color = tickColor,
                    start = Offset(x, 1.4f),
                    end = Offset(x, size.height - 1.4f),
                    strokeWidth = 1f
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Canvas(modifier = Modifier.size(38.dp, 8.dp)) {
                    val cy = size.height * 0.5f
                    val trackH = 3.dp.toPx()
                    val corner = CornerRadius(trackH * 0.5f, trackH * 0.5f)
                    drawRoundRect(
                        color = lufsTrackColor,
                        topLeft = Offset(0f, cy - trackH * 0.5f),
                        size = Size(size.width, trackH),
                        cornerRadius = corner
                    )
                    val corr = animatedPhase.value.coerceIn(-1f, 1f)
                    val halfW = size.width * 0.5f
                    val fillW = abs(corr) * (halfW - 1f)
                    if (fillW > 0.5f) {
                        val left = if (corr >= 0f) halfW else halfW - fillW
                        drawRoundRect(
                            color = if (corr >= 0f) appColors.primary else appColors.secondary,
                            topLeft = Offset(left, cy - trackH * 0.5f),
                            size = Size(fillW, trackH),
                            cornerRadius = corner
                        )
                    }
                    drawLine(
                        color = appColors.textMuted.copy(alpha = 0.7f),
                        start = Offset(halfW, 0f),
                        end = Offset(halfW, size.height),
                        strokeWidth = 1f
                    )
                }
                Text(
                    text = "PHASE",
                    color = appColors.textMuted,
                    fontSize = 8.sp,
                    fontFamily = ObsidianTheme.monoFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                )
            }
            Text(
                text = formatSignedHundredths(phaseCorrelation),
                color = if (phaseCorrelation >= 0f) appColors.primary else appColors.secondary,
                fontSize = 10.sp,
                fontFamily = ObsidianTheme.monoFont,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun MeteringTile(
    label: String,
    value: String,
    unit: String,
    valueColor: Color,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = ObsidianShapes.Dp8,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = label,
                color = appColors.textMuted,
                fontSize = 7.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                maxLines = 1
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = value,
                    color = valueColor,
                    fontSize = 11.5.sp,
                    fontFamily = ObsidianTheme.monoFont,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = unit,
                    color = appColors.textMuted,
                    fontSize = 7.5.sp,
                    fontFamily = ObsidianTheme.monoFont,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 1.5.dp)
                )
            }
        }
    }
}

/**
 * Pure-Kotlin RBJ Biquad complex magnitude evaluator across logarithmic frequency points (20 Hz..20 kHz).
 */
object DspBiquadResponseCalculator {

    private class FrequencyTrigTable(
        val count: Int,
        val sampleRate: Double,
        val cosW: DoubleArray,
        val sinW: DoubleArray,
        val cos2W: DoubleArray,
        val sin2W: DoubleArray
    )

    @Volatile
    private var cachedTrigTable: FrequencyTrigTable? = null

    private fun getOrBuildTrigTable(count: Int, sampleRate: Double): FrequencyTrigTable {
        val existing = cachedTrigTable
        if (existing != null && existing.count == count && existing.sampleRate == sampleRate) {
            return existing
        }
        val minLog = RTA_MIN_LOG
        val logSpan = RTA_LOG_SPAN
        val denom = (count - 1).toDouble()
        val cosW = DoubleArray(count)
        val sinW = DoubleArray(count)
        val cos2W = DoubleArray(count)
        val sin2W = DoubleArray(count)
        val twoPiOverSr = 2.0 * PI / sampleRate
        for (i in 0 until count) {
            val t = i.toDouble() / denom
            val freq = kotlin.math.exp(minLog + t * logSpan)
            val w = twoPiOverSr * freq
            val c = cos(w)
            val s = sin(w)
            cosW[i] = c
            sinW[i] = s
            cos2W[i] = 2.0 * c * c - 1.0
            sin2W[i] = 2.0 * s * c
        }
        val built = FrequencyTrigTable(count, sampleRate, cosW, sinW, cos2W, sin2W)
        cachedTrigTable = built
        return built
    }

    fun computeFrequencyResponseCurveDb(
        preampDb: Float,
        bands: List<ParametricBand>,
        numPoints: Int = 96,
        sampleRate: Double = 48000.0
    ): FloatArray {
        val count = numPoints.coerceAtLeast(16)
        val out = FloatArray(count)
        val clampedPreamp = preampDb.coerceIn(-24f, 24f)

        var enabledCount = 0
        for (i in bands.indices) {
            if (bands[i].enabled) enabledCount++
        }
        if (enabledCount == 0) {
            out.fill(clampedPreamp)
            return out
        }

        val activeCoeffs = ArrayList<BiquadCoeffs>(enabledCount)
        for (i in bands.indices) {
            val band = bands[i]
            if (band.enabled) {
                activeCoeffs.add(computeBandCoefficients(band, sampleRate))
            }
        }

        val trig = getOrBuildTrigTable(count, sampleRate)
        val cosWArr = trig.cosW
        val sinWArr = trig.sinW
        val cos2WArr = trig.cos2W
        val sin2WArr = trig.sin2W
        val preampD = preampDb.toDouble()
        val coeffsCount = activeCoeffs.size

        for (i in 0 until count) {
            val cosW = cosWArr[i]
            val sinW = sinWArr[i]
            val cos2W = cos2WArr[i]
            val sin2W = sin2WArr[i]

            var totalDb = preampD
            for (cIdx in 0 until coeffsCount) {
                val c = activeCoeffs[cIdx]
                val numRe = c.b0 + c.b1 * cosW + c.b2 * cos2W
                val numIm = -(c.b1 * sinW + c.b2 * sin2W)
                val denRe = 1.0 + c.a1 * cosW + c.a2 * cos2W
                val denIm = -(c.a1 * sinW + c.a2 * sin2W)
                val numMagSq = numRe * numRe + numIm * numIm
                val denMagSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-12)
                val mag = sqrt(numMagSq / denMagSq).coerceAtLeast(1e-6)
                totalDb += 20.0 * log10(mag)
            }
            out[i] = totalDb.toFloat().coerceIn(-24f, 24f)
        }
        return out
    }

    private data class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    )

    private fun computeBandCoefficients(band: ParametricBand, sr: Double): BiquadCoeffs {
        val fc = band.freqHz.toDouble().coerceIn(15.0, sr * 0.48)
        val q = band.q.toDouble().coerceIn(0.15, 18.0)
        val gainDb = band.gainDb.toDouble().coerceIn(-24.0, 24.0)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        var b0: Double
        var b1: Double
        var b2: Double
        var a0: Double
        var a1: Double
        var a2: Double

        when (band.type) {
            ParametricFilterType.PEAKING -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / a
            }
            ParametricFilterType.LOW_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            ParametricFilterType.HIGH_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            ParametricFilterType.LOW_PASS -> {
                b0 = (1.0 - cosW0) * 0.5
                b1 = 1.0 - cosW0
                b2 = (1.0 - cosW0) * 0.5
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            ParametricFilterType.HIGH_PASS -> {
                b0 = (1.0 + cosW0) * 0.5
                b1 = -(1.0 + cosW0)
                b2 = (1.0 + cosW0) * 0.5
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
        }

        val invA0 = 1.0 / a0.coerceAtLeast(1e-9)
        return BiquadCoeffs(b0 * invA0, b1 * invA0, b2 * invA0, a1 * invA0, a2 * invA0)
    }
}
