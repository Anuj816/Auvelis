package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

private val RTA_GRID_DB_STEPS = floatArrayOf(-12f, -6f, 0f, 6f, 12f)
private val RTA_AXIS_LABELS = listOf("20Hz", "100Hz", "1kHz", "6kHz", "20kHz")
private val RTA_MIN_LOG = ln(20.0)
private val RTA_LOG_SPAN = ln(20000.0) - RTA_MIN_LOG

private val RtaBarCornerRadius = CornerRadius(2f, 2f)
private val LufsBarCornerRadius = CornerRadius(4f, 4f)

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

    // Non-delegated frame counter read ONLY inside Canvas draw scopes -> zero parent recompositions at 30fps
    val frameTickState = remember { mutableLongStateOf(0L) }
    val momentaryLufsState = remember { mutableFloatStateOf(-24.0f) }
    val shortTermLufsState = remember { mutableFloatStateOf(-24.0f) }
    val truePeakDbState = remember { mutableFloatStateOf(-12.0f) }
    val phaseCorrelationState = remember { mutableFloatStateOf(0.85f) }
    val latestPreampDbState = androidx.compose.runtime.rememberUpdatedState(dspState.preampGainDb)

    androidx.compose.runtime.DisposableEffect(Unit) {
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
    val activeNodeCoords = remember(dspState.parametricBands, dspState.preampGainDb) {
        val enabled = dspState.parametricBands.filter { it.enabled }
        FloatArray(enabled.size * 2).also { out ->
            for (idx in enabled.indices) {
                val band = enabled[idx]
                out[idx * 2] = ((ln(band.freqHz.coerceIn(20f, 20000f).toDouble()) - RTA_MIN_LOG) / RTA_LOG_SPAN)
                    .toFloat().coerceIn(0f, 1f)
                out[idx * 2 + 1] = (band.gainDb + dspState.preampGainDb).coerceIn(-18f, 18f)
            }
        }
    }

    val reusableEqPath = remember { Path() }
    val reusableFillPath = remember { Path() }
    val reusableLissajousPath = remember { Path() }
    val eqStroke = remember(density) {
        Stroke(
            width = with(density) { 2.6.dp.toPx() },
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
    val zeroDbLineColor = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.34f) }
    val gridLineColor = remember(appColors.textMuted) { appColors.textMuted.copy(alpha = 0.14f) }
    val peakHoldLineColor = remember(appColors.secondary) { appColors.secondary.copy(alpha = 0.52f) }
    val nodeHaloColor = remember(appColors.secondary) { appColors.secondary.copy(alpha = 0.35f) }
    val eqFillBrush = remember(appColors.primary, appColors.secondary) {
        Brush.verticalGradient(
            colors = listOf(
                appColors.primary.copy(alpha = 0.24f),
                appColors.secondary.copy(alpha = 0.05f)
            )
        )
    }
    val lufsBarBrush = remember(appColors.primary, appColors.secondary) {
        Brush.horizontalGradient(listOf(appColors.primary, appColors.secondary))
    }
    val crosshairColor = remember(appColors.textMuted) { appColors.textMuted.copy(alpha = 0.22f) }
    val lissajousTraceColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.85f) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. Live 64-Band RTA + Parametric EQ Frequency Response Graph
        Surface(
            shape = ObsidianShapes.Dp12,
            color = appColors.surfaceElevated,
            border = BorderStroke(1.dp, appColors.surfaceBorder),
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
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
                    val midY = h * 0.5f
                    val pad2 = minOf(2f, h * 0.5f)
                    val pad4 = minOf(4f, h * 0.5f)
                    val pad8 = minOf(8f, h * 0.5f)

                    // Grid lines: +12dB, +6dB, 0dB, -6dB, -12dB
                    for (db in RTA_GRID_DB_STEPS) {
                        val y = midY - (db / 18f) * (h * 0.44f)
                        drawLine(
                            color = if (db == 0f) zeroDbLineColor else gridLineColor,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = if (db == 0f) 1.5f else 1f
                        )
                    }

                    // 64-Band Real-Time RTA Spectrum Bars behind EQ Curve
                    val count = minOf(bins.size, peaks.size)
                    if (count > 0) {
                        val slotW = w / count
                        val barW = (slotW * 0.68f).coerceAtLeast(1.5f)
                        for (i in 0 until count) {
                            val x = i * slotW + (slotW - barW) * 0.5f
                            val rawBin = bins[i]
                            val mag = if (rawBin.isFinite()) rawBin.coerceIn(0f, 1f) else 0f
                            val barH = (mag * h * 0.86f).coerceIn(minOf(2f, h), h)
                            drawRoundRect(
                                color = appColors.primary.copy(alpha = 0.22f + mag * 0.24f),
                                topLeft = Offset(x, h - barH),
                                size = Size(barW, barH),
                                cornerRadius = RtaBarCornerRadius
                            )
                            val rawPk = peaks[i]
                            val pk = if (rawPk.isFinite()) rawPk.coerceIn(0f, 1f) else 0f
                            val pkY = (h - pk * h * 0.86f).coerceIn(pad2, (h - pad2).coerceAtLeast(pad2))
                            drawLine(
                                color = peakHoldLineColor,
                                start = Offset(x, pkY),
                                end = Offset(x + barW, pkY),
                                strokeWidth = 1.6f
                            )
                        }
                    }

                    // Parametric EQ Composite Frequency Response Curve
                    if (curvePoints.isNotEmpty()) {
                        reusableEqPath.rewind()
                        reusableFillPath.rewind()
                        val stepX = w / (curvePoints.size - 1).coerceAtLeast(1)
                        reusableFillPath.moveTo(0f, midY)
                        for (idx in curvePoints.indices) {
                            val x = idx * stepX
                            val rawDb = curvePoints[idx]
                            val clampedDb = if (rawDb.isFinite()) rawDb.coerceIn(-18f, 18f) else 0f
                            val y = (midY - (clampedDb / 18f) * (h * 0.44f)).coerceIn(pad4, (h - pad4).coerceAtLeast(pad4))
                            if (idx == 0) reusableEqPath.moveTo(x, y) else reusableEqPath.lineTo(x, y)
                            reusableFillPath.lineTo(x, y)
                        }
                        reusableFillPath.lineTo(w, midY)
                        reusableFillPath.close()

                        drawPath(
                            path = reusableFillPath,
                            brush = eqFillBrush
                        )
                        drawPath(
                            path = reusableEqPath,
                            color = appColors.primary,
                            style = eqStroke
                        )
                    }

                    // Draw Parametric Band Node Handles (#1, #2, ...)
                    val haloRadius = 7.dp.toPx()
                    val dotRadius = 4.dp.toPx()
                    var n = 0
                    while (n + 1 < activeNodeCoords.size) {
                        val nodeX = activeNodeCoords[n] * w
                        val totalDb = activeNodeCoords[n + 1].takeIf { it.isFinite() } ?: 0f
                        val nodeY = (midY - (totalDb / 18f) * (h * 0.44f)).coerceIn(pad8, (h - pad8).coerceAtLeast(pad8))
                        val center = Offset(nodeX, nodeY)
                        drawCircle(color = nodeHaloColor, radius = haloRadius, center = center)
                        drawCircle(color = appColors.primary, radius = dotRadius, center = center)
                        n += 2
                    }
                }

                // Frequency Axis Overlay Labels
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    RTA_AXIS_LABELS.forEach { lbl ->
                        Text(
                            text = lbl,
                            color = appColors.textMuted,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Text(
                    text = "64-BAND RTA + BIQUAD TRANSFER CURVE (±18 dB)",
                    color = appColors.textSecondary,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // 2. Studio Loudness (LUFS / dBTP) & Stereo Lissajous Vectorscope Dock
        Surface(
            shape = ObsidianShapes.Dp12,
            color = appColors.surfaceElevated,
            border = BorderStroke(1.dp, appColors.surfaceBorder),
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
                    shape = ObsidianShapes.Dp10,
                    color = appColors.surfaceCard,
                    border = BorderStroke(1.dp, appColors.surfaceBorder),
                    modifier = Modifier.size(64.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val _unused = frameTickState.longValue
                        if (size.width <= 0f || size.height <= 0f) return@Canvas
                        AudioAnalysisEngine.readVisualizationStateInto(vectorscopeScratchState)
                        val wave = vectorscopeScratchState.waveform
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val radius = size.minDimension * 0.44f
                        val padX = minOf(3f, size.width * 0.5f)
                        val padY = minOf(3f, size.height * 0.5f)
                        val maxX = (size.width - padX).coerceAtLeast(padX)
                        val maxY = (size.height - padY).coerceAtLeast(padY)
                        val crossPadY = minOf(4f, size.height * 0.5f)
                        val crossPadX = minOf(4f, size.width * 0.5f)

                        // Crosshairs (Mid / Side axes)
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

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "M: ${formatLufsTenths(momentaryLufs)} LUFS",
                color = appColors.textPrimary,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "S: ${formatLufsTenths(shortTermLufs)} LUFS",
                color = appColors.textSecondary,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            val isNearClip = truePeakDb > -0.8f
            Text(
                text = "TP: ${formatSignedTenths(truePeakDb)} dBTP",
                color = if (isNearClip) appColors.secondary else appColors.primary,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }

        // Loudness Bar (-48 LUFS .. 0 LUFS)
        val lufsFill = ((momentaryLufs + 48f) / 48f).coerceIn(0.04f, 1f)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
        ) {
            drawRoundRect(
                color = appColors.surfaceCard,
                size = size,
                cornerRadius = LufsBarCornerRadius
            )
            drawRoundRect(
                brush = lufsBarBrush,
                size = Size(size.width * lufsFill, size.height),
                cornerRadius = LufsBarCornerRadius
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "STEREO GONIOMETER",
                color = appColors.textMuted,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "PHASE CORR: ${formatSignedHundredths(phaseCorrelation)}",
                color = if (phaseCorrelation >= 0f) appColors.primary else appColors.secondary,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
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
