package com.anuj.obsidian.ui.components

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.AudioWaveformExtractor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

enum class TimelineDisplayMode {
    ELAPSED_TOTAL,
    REMAINING_TOTAL,
    ELAPSED_ONLY,
    INTEGRATED_OBSIDIAN
}

private val AbLoopHighlightColor = Color(0xFFFFD60A)
private val AbLoopActiveBarColor = Color(0xFFFFD60A).copy(alpha = 0.95f)
private val AbLoopInactiveBarColor = Color(0xFFFFD60A).copy(alpha = 0.65f)

/**
 * Zero-overhead test-only recomposition telemetry hooks (all null in production).
 * Used by Robolectric/Compose UI regression tests to verify that 30-60 Hz playback
 * ticks never invalidate outer containers, cached bar geometry, or static timestamps.
 */
@VisibleForTesting
internal object WaveformRecompositionProbes {
    @Volatile var onSeekbarOuterRecompose: (() -> Unit)? = null
    @Volatile var onSliderRegionRecompose: (() -> Unit)? = null
    @Volatile var onTrackCanvasRecompose: (() -> Unit)? = null
    @Volatile var onTrackGeometryBuild: (() -> Unit)? = null
    @Volatile var onThumbRecompose: (() -> Unit)? = null
    @Volatile var onTimestampRowRecompose: (() -> Unit)? = null
    @Volatile var onElapsedTimeLeafRecompose: (() -> Unit)? = null
    @Volatile var onTotalTimeLeafRecompose: (() -> Unit)? = null

    fun reset() {
        onSeekbarOuterRecompose = null
        onSliderRegionRecompose = null
        onTrackCanvasRecompose = null
        onTrackGeometryBuild = null
        onThumbRecompose = null
        onTimestampRowRecompose = null
        onElapsedTimeLeafRecompose = null
        onTotalTimeLeafRecompose = null
    }
}

/**
 * Isolated mutable state holder for live playback progress and touch scrubbing.
 * Keeps high-frequency [currentPositionFlow] ticks isolated to tiny slider/timestamp leaves
 * so the parent [WaveformSeekbar] (and full player) never recomposes on progress emissions,
 * and prevents live ticks from fighting active user drags.
 */
@Stable
internal class WaveformScrubState(initialPositionSec: Float) {
    private val safeInit = if (initialPositionSec.isFinite() && initialPositionSec >= 0f) initialPositionSec else 0f
    var livePositionSec by mutableFloatStateOf(safeInit)
    var smoothPositionSec by mutableFloatStateOf(safeInit)
    var isDragging by mutableStateOf(false)
    var dragPositionSec by mutableFloatStateOf(safeInit)
    var postSeekHoldPos by mutableStateOf<Float?>(null)
    var postSeekHoldGen by mutableLongStateOf(0L)
    var lastHapticBucket: Int = -1

    // Phase-locked clock anchor for VSync-rate interpolation between ExoPlayer emissions
    private var anchorPositionSec: Float = safeInit
    internal var timeSinceAnchorSec: Float = 0.65f
    internal val wakeVSyncChannel = kotlinx.coroutines.channels.Channel<Unit>(
        kotlinx.coroutines.channels.Channel.CONFLATED
    )

    fun displayedPositionSec(hasVerifiedDuration: Boolean, durationSec: Float): Float {
        val raw = when {
            isDragging -> dragPositionSec
            postSeekHoldPos != null -> postSeekHoldPos ?: livePositionSec
            else -> livePositionSec
        }
        return when {
            !raw.isFinite() || raw < 0f -> 0f
            hasVerifiedDuration -> raw.coerceIn(0f, durationSec)
            else -> raw
        }
    }

    fun smoothDisplayedPositionSec(hasVerifiedDuration: Boolean, durationSec: Float): Float {
        val raw = when {
            isDragging -> dragPositionSec
            postSeekHoldPos != null -> postSeekHoldPos ?: smoothPositionSec
            else -> smoothPositionSec
        }
        return when {
            !raw.isFinite() || raw < 0f -> 0f
            hasVerifiedDuration -> raw.coerceIn(0f, durationSec)
            else -> raw
        }
    }

    fun progressFraction(hasVerifiedDuration: Boolean, durationSec: Float): Float {
        if (!hasVerifiedDuration || durationSec <= 0f) return 0f
        return (displayedPositionSec(true, durationSec) / durationSec).coerceIn(0f, 1f)
    }

    fun smoothProgressFraction(hasVerifiedDuration: Boolean, durationSec: Float): Float {
        if (!hasVerifiedDuration || durationSec <= 0f) return 0f
        return (smoothDisplayedPositionSec(true, durationSec) / durationSec).coerceIn(0f, 1f)
    }

    fun onUserDragTo(targetSec: Float) {
        val safe = if (targetSec.isFinite() && targetSec >= 0f) targetSec else 0f
        dragPositionSec = safe
        anchorPositionSec = safe
        timeSinceAnchorSec = 0f
        smoothPositionSec = safe
    }

    fun onUserSeekCommit(finalPos: Float) {
        val safe = if (finalPos.isFinite() && finalPos >= 0f) finalPos else 0f
        postSeekHoldPos = safe
        postSeekHoldGen++
        isDragging = false
        lastHapticBucket = -1
        anchorPositionSec = safe
        timeSinceAnchorSec = 0f
        livePositionSec = safe
        smoothPositionSec = safe
        wakeVSyncChannel.trySend(Unit)
    }

    fun syncSmoothToLive(hasVerifiedDuration: Boolean, durationSec: Float) {
        val target = displayedPositionSec(hasVerifiedDuration, durationSec)
        anchorPositionSec = target
        timeSinceAnchorSec = 0f
        smoothPositionSec = target
    }

    fun onLiveEmission(
        rawPos: Float,
        hasVerifiedDuration: Boolean,
        durationSec: Float,
        isPlaying: Boolean
    ) {
        val sanitized = if (rawPos.isFinite() && rawPos >= 0f) {
            if (hasVerifiedDuration) rawPos.coerceIn(0f, durationSec) else rawPos
        } else {
            0f
        }
        val prevLive = livePositionSec
        livePositionSec = sanitized
        val hold = postSeekHoldPos
        if (hold != null && !isDragging && abs(sanitized - hold) < 1.25f) {
            postSeekHoldPos = null
        }
        if (isDragging || postSeekHoldPos != null) return

        anchorPositionSec = sanitized
        if (isPlaying && (abs(sanitized - prevLive) > 0.001f || sanitized > 0f)) {
            timeSinceAnchorSec = 0f
            wakeVSyncChannel.trySend(Unit)
        }

        val drift = sanitized - smoothPositionSec
        if (!isPlaying || abs(drift) > SmoothSnapThresholdSec || sanitized < 0.08f) {
            smoothPositionSec = sanitized
        }
        // Otherwise let the VSync PLL gently phase-lock onto anchorPositionSec without teleporting
    }

    fun advanceSmoothFrame(
        dtSec: Float,
        playbackSpeed: Float,
        hasVerifiedDuration: Boolean,
        durationSec: Float
    ) {
        if (isDragging || postSeekHoldPos != null || !hasVerifiedDuration || durationSec <= 0f) return
        val dt = dtSec.coerceIn(0f, 0.1f)
        if (dt <= 0f) return
        val speed = playbackSpeed.coerceIn(0.25f, 3.0f)

        timeSinceAnchorSec += dt
        // Keep extrapolating across slow background ticks (up to 1s); stop at 2s if playback stalls.
        if (timeSinceAnchorSec > SmoothMaxExtrapolationSec) return

        val targetSec = (anchorPositionSec + timeSinceAnchorSec * speed).coerceIn(0f, durationSec)
        val current = smoothPositionSec
        val error = targetSec - current

        // Only jump for real seeks / track changes; everything else converges continuously.
        if (abs(error) > SmoothSnapThresholdSec) {
            smoothPositionSec = targetSec
            return
        }

        // Phase-locked advance: never move backward, catch up by speeding up slightly when behind
        // and slow down (but keep creeping forward) when ahead of the audio clock.
        val intensity = (abs(error) / 0.25f).coerceIn(0f, 1f)
        val rateMultiplier = if (error >= 0f) {
            1f + 0.6f * intensity
        } else {
            (1f - 0.9f * intensity).coerceAtLeast(0.1f)
        }
        val next = (current + dt * speed * rateMultiplier).coerceIn(0f, durationSec)
        if (next != current) {
            smoothPositionSec = next
        }
    }

    private companion object {
        // Larger than any drift caused by 1s background ticks, small enough to resync after a seek.
        const val SmoothSnapThresholdSec = 1.25f
        const val SmoothMaxExtrapolationSec = 2.0f
    }
}

/**
 * Precomputed static waveform [Path] geometry cached inside [Modifier.drawWithCache].
 * Rebuilt ONLY when container size, waveform amplitude data, or A-B loop bounds change —
 * never on 30-60 Hz playback progress redraws.
 */
private class CachedWaveformPathGeometry(
    val baseWaveformPath: Path,
    val abLoopWaveformPath: Path?,
    val abMarkersPath: Path?
)

private fun buildCachedWaveformPathGeometry(
    bars: FloatArray,
    width: Float,
    height: Float,
    minBarWidthPx: Float,
    maxBarWidthPx: Float,
    minBarHeightFloorPx: Float,
    markerWidthPx: Float,
    durationSec: Float,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?
): CachedWaveformPathGeometry {
    val count = bars.size.coerceAtLeast(1)
    val slotWidth = width / count.toFloat()
    val barWidth = (slotWidth * 0.62f).coerceIn(minBarWidthPx, maxBarWidthPx)
    val corner = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)
    val minBarHeight = (height * 0.16f).coerceAtLeast(minBarHeightFloorPx)
    val maxBarHeight = height * 0.92f

    val hasAbStart = abLoopStartMs != null && durationSec > 0f
    val abStartFrac = if (hasAbStart) {
        (((abLoopStartMs ?: 0L) / 1000f) / durationSec).coerceIn(0f, 1f)
    } else {
        -1f
    }
    val abEndFrac = if (hasAbStart && abLoopEndMs != null && abLoopEndMs > (abLoopStartMs ?: 0L)) {
        ((abLoopEndMs / 1000f) / durationSec).coerceIn(abStartFrac, 1f)
    } else {
        -1f
    }
    val invCount = 1f / count.toFloat()

    val basePath = Path()
    var abLoopPath: Path? = null

    for (i in 0 until count) {
        val amp = bars[i].coerceIn(0.14f, 1f)
        val barH = (minBarHeight + (maxBarHeight - minBarHeight) * amp).coerceIn(minBarHeight, height)
        val left = i * slotWidth + (slotWidth - barWidth) * 0.5f
        val top = (height - barH) * 0.5f
        val roundRect = RoundRect(
            left = left,
            top = top,
            right = left + barWidth,
            bottom = top + barH,
            cornerRadius = corner
        )
        val centerFrac = (i + 0.5f) * invCount
        val inAbWindow = hasAbStart && (
            (abEndFrac >= abStartFrac && centerFrac in abStartFrac..abEndFrac) ||
                (abEndFrac < 0f && abs(centerFrac - abStartFrac) <= invCount)
            )
        if (inAbWindow) {
            val target = abLoopPath ?: Path().also { abLoopPath = it }
            target.addRoundRect(roundRect)
        } else {
            basePath.addRoundRect(roundRect)
        }
    }

    val markersPath = if (hasAbStart && abStartFrac >= 0f) {
        val maxMarkerX = (width - markerWidthPx).coerceAtLeast(0f)
        val markerCorner = CornerRadius(markerWidthPx * 0.5f, markerWidthPx * 0.5f)
        Path().apply {
            val startX = (width * abStartFrac).coerceIn(0f, maxMarkerX)
            addRoundRect(
                RoundRect(
                    left = startX,
                    top = 0f,
                    right = startX + markerWidthPx,
                    bottom = height,
                    cornerRadius = markerCorner
                )
            )
            if (abEndFrac >= abStartFrac) {
                val endX = (width * abEndFrac).coerceIn(0f, maxMarkerX)
                addRoundRect(
                    RoundRect(
                        left = endX,
                        top = 0f,
                        right = endX + markerWidthPx,
                        bottom = height,
                        cornerRadius = markerCorner
                    )
                )
            }
        }
    } else {
        null
    }

    return CachedWaveformPathGeometry(
        baseWaveformPath = basePath,
        abLoopWaveformPath = abLoopPath,
        abMarkersPath = markersPath
    )
}

/**
 * Zero-UI lifecycle-aware collector leaf that bridges [currentPositionFlow] into [scrubState]
 * and manages the post-seek hold safety timeout via [snapshotFlow], ensuring neither 30-60 Hz
 * playback emissions nor seek commits ever recompose the outer [WaveformSeekbar].
 */
@Composable
private fun WaveformPositionCollectorEffect(
    currentPositionFlow: StateFlow<Float>,
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    duration: Float,
    isPlaying: Boolean,
    playbackSpeed: Float
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestHasVerifiedDuration by rememberUpdatedState(hasVerifiedDuration)
    val latestDuration by rememberUpdatedState(duration)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSpeed by rememberUpdatedState(playbackSpeed.coerceIn(0.25f, 3.0f))

    LaunchedEffect(currentPositionFlow, lifecycleOwner, scrubState) {
        scrubState.onLiveEmission(
            rawPos = currentPositionFlow.value,
            hasVerifiedDuration = latestHasVerifiedDuration,
            durationSec = latestDuration,
            isPlaying = latestIsPlaying
        )
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            currentPositionFlow.collect { pos ->
                scrubState.onLiveEmission(
                    rawPos = pos,
                    hasVerifiedDuration = latestHasVerifiedDuration,
                    durationSec = latestDuration,
                    isPlaying = latestIsPlaying
                )
            }
        }
    }

    // Choreographer VSync PLL interpolator: drives continuous 60/90/120Hz progress strictly in draw phase
    // while ExoPlayer ticks arrive (including 650/1000ms background ticks), and suspends cleanly on
    // drags, post-seek holds, or stalls with zero extra recompositions of the seekbar or FullPlayer.
    // Always runs regardless of Reduced Motion: playhead motion is functional progress, not decoration.
    LaunchedEffect(scrubState, lifecycleOwner, isPlaying, hasVerifiedDuration) {
        if (!isPlaying || !hasVerifiedDuration) {
            scrubState.syncSmoothToLive(latestHasVerifiedDuration, latestDuration)
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            scrubState.syncSmoothToLive(latestHasVerifiedDuration, latestDuration)
            var lastFrameNanos = 0L
            while (true) {
                if (scrubState.isDragging || scrubState.postSeekHoldPos != null) {
                    lastFrameNanos = 0L
                    scrubState.wakeVSyncChannel.receive()
                    continue
                }
                if (scrubState.timeSinceAnchorSec > 2.0f) {
                    lastFrameNanos = 0L
                    scrubState.wakeVSyncChannel.receive()
                    continue
                }
                withFrameNanos { frameNanos ->
                    val dtSec = if (lastFrameNanos == 0L) 0.016f
                    else ((frameNanos - lastFrameNanos).coerceAtLeast(0L) / 1_000_000_000.0).toFloat()
                    lastFrameNanos = frameNanos
                    scrubState.advanceSmoothFrame(
                        dtSec = dtSec,
                        playbackSpeed = latestSpeed,
                        hasVerifiedDuration = latestHasVerifiedDuration,
                        durationSec = latestDuration
                    )
                }
            }
        }
    }

    LaunchedEffect(scrubState) {
        snapshotFlow { scrubState.postSeekHoldGen }
            .collectLatest {
                if (scrubState.postSeekHoldPos != null) {
                    delay(650L)
                    scrubState.postSeekHoldPos = null
                    scrubState.timeSinceAnchorSec = 0f
                    scrubState.wakeVSyncChannel.trySend(Unit)
                }
            }
    }
}

/**
 * Genuine Obsidian waveform timeline seekbar backed by Material 3 [Slider] touch & accessibility
 * semantics. Extracts and caches per-track audio amplitudes via [AudioWaveformExtractor] without
 * spawning a second MediaCodec decoder, caches static bar geometry inside [drawWithCache], and
 * isolates live progress emissions into granular state-scoped leaves so playback ticks never
 * recompose the surrounding player, outer seekbar, cached waveform track, or static timestamps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaveformSeekbar(
    currentPositionFlow: StateFlow<Float>,
    durationSeconds: Int,
    onSeek: (Float, Boolean) -> Unit,
    trackId: Any = "default",
    modifier: Modifier = Modifier,
    barCount: Int = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.waveformBarCount,
    waveformHeight: Dp = 44.dp,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
    displayMode: TimelineDisplayMode = TimelineDisplayMode.INTEGRATED_OBSIDIAN,
    onToggleDisplayMode: (() -> Unit)? = null,
    isPlaying: Boolean = true,
    playbackSpeed: Float = 1.0f,
    abLoopStartMs: Long? = null,
    abLoopEndMs: Long? = null,
    thinLine: Boolean = false,
    centerContent: @Composable (() -> Unit)? = null
) {
    WaveformRecompositionProbes.onSeekbarOuterRecompose?.invoke()
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme

    val safeBarCount = barCount.coerceIn(16, 120)
    val downloadedTrack = trackId as? DownloadedTrack
    val trackIdentityKey: String = when (val t = trackId) {
        is DownloadedTrack -> "${t.id}_${t.localFilePath}_${t.title}"
        else -> t.toString()
    }
    val stableTrackKey = remember(trackIdentityKey) { trackIdentityKey }

    val amplitudesState = remember(stableTrackKey, safeBarCount, thinLine) {
        // The sleek line style never draws bars, so skip seed generation and extraction entirely.
        mutableStateOf(
            if (thinLine) {
                FloatArray(0)
            } else if (downloadedTrack != null) {
                AudioWaveformExtractor.getCachedAmplitudes(
                    trackId = downloadedTrack.id,
                    localFilePath = downloadedTrack.localFilePath,
                    barCount = safeBarCount
                ) ?: AudioWaveformExtractor.generateSeedAmplitudes(stableTrackKey, safeBarCount)
            } else {
                AudioWaveformExtractor.generateSeedAmplitudes(stableTrackKey, safeBarCount)
            }
        )
    }

    LaunchedEffect(stableTrackKey, safeBarCount, thinLine) {
        if (thinLine) return@LaunchedEffect
        val track = downloadedTrack ?: return@LaunchedEffect
        val cached = AudioWaveformExtractor.getCachedAmplitudes(
            trackId = track.id,
            localFilePath = track.localFilePath,
            barCount = safeBarCount
        )
        if (cached != null) {
            amplitudesState.value = cached
            return@LaunchedEffect
        }
        val extracted = AudioWaveformExtractor.extractWaveformAmplitudes(
            context = context,
            trackId = track.id,
            localFilePath = track.localFilePath,
            barCount = safeBarCount
        )
        if (extracted != null && extracted.size == safeBarCount) {
            amplitudesState.value = extracted
        }
    }

    val hasVerifiedDuration = durationSeconds > 0
    val safeDurationSec = durationSeconds.coerceAtLeast(0)
    val duration = if (hasVerifiedDuration) safeDurationSec.toFloat() else 0f

    val scrubState = remember(stableTrackKey) {
        WaveformScrubState(initialPositionSec = currentPositionFlow.value)
    }

    WaveformPositionCollectorEffect(
        currentPositionFlow = currentPositionFlow,
        scrubState = scrubState,
        hasVerifiedDuration = hasVerifiedDuration,
        duration = duration,
        isPlaying = isPlaying,
        playbackSpeed = playbackSpeed
    )

    val resolvedActiveColor = if (activeColor == Color.White) colorScheme.onSurface else activeColor
    val resolvedInactiveColor = if (inactiveColor.alpha < 0.35f) {
        colorScheme.onSurface.copy(alpha = 0.24f)
    } else {
        inactiveColor
    }
    val resolvedTrackHeight = if (thinLine) 36.dp else waveformHeight.coerceIn(48.dp, 56.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("waveform_seekbar"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        WaveformSliderRegion(
            scrubState = scrubState,
            amplitudesState = amplitudesState,
            hasVerifiedDuration = hasVerifiedDuration,
            safeDurationSec = safeDurationSec,
            duration = duration,
            resolvedTrackHeight = resolvedTrackHeight,
            resolvedActiveColor = resolvedActiveColor,
            resolvedInactiveColor = resolvedInactiveColor,
            abLoopStartMs = abLoopStartMs,
            abLoopEndMs = abLoopEndMs,
            thinLine = thinLine,
            onSeek = onSeek
        )

        WaveformTimestampRow(
            scrubState = scrubState,
            hasVerifiedDuration = hasVerifiedDuration,
            safeDurationSec = safeDurationSec,
            duration = duration,
            displayMode = displayMode,
            resolvedActiveColor = resolvedActiveColor,
            onToggleDisplayMode = onToggleDisplayMode,
            centerContent = centerContent
        )
    }
}

/**
 * Static host for the waveform [Slider]. Never reads live playback position in composition,
 * so [SliderDefaults.colors], drag callbacks, and the remembered [thumb]/[track] slot lambdas
 * stay stable across 30-60 Hz playback ticks with 0 recompositions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaveformSliderRegion(
    scrubState: WaveformScrubState,
    amplitudesState: State<FloatArray>,
    hasVerifiedDuration: Boolean,
    safeDurationSec: Int,
    duration: Float,
    resolvedTrackHeight: Dp,
    resolvedActiveColor: Color,
    resolvedInactiveColor: Color,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    thinLine: Boolean,
    onSeek: (Float, Boolean) -> Unit
) {
    WaveformRecompositionProbes.onSliderRegionRecompose?.invoke()
    val view = LocalView.current
    val colorScheme = MaterialTheme.colorScheme
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestHasVerifiedDuration by rememberUpdatedState(hasVerifiedDuration)
    val latestDuration by rememberUpdatedState(duration)
    val interactionSource = remember { MutableInteractionSource() }

    val sliderColors = SliderDefaults.colors(
        thumbColor = resolvedActiveColor,
        activeTrackColor = resolvedActiveColor,
        inactiveTrackColor = resolvedInactiveColor,
        disabledThumbColor = colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
        disabledActiveTrackColor = colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
        disabledInactiveTrackColor = colorScheme.onSurface.copy(alpha = 0.14f)
    )
    val disabledThumbColor = colorScheme.onSurfaceVariant

    val onSliderValueChange = remember(scrubState, view) {
        { fraction: Float ->
            if (latestHasVerifiedDuration) {
                val clamped = fraction.coerceIn(0f, 1f)
                val targetSec = clamped * latestDuration
                if (!scrubState.isDragging) {
                    scrubState.isDragging = true
                    ObsidianHapticService.onSeekStart(initialFraction = clamped, view = view)
                } else {
                    ObsidianHapticService.onSeekScrubProgress(fraction = clamped, view = view)
                }
                scrubState.onUserDragTo(targetSec)
                val bucket = (clamped * 24f).toInt()
                if (bucket != scrubState.lastHapticBucket) {
                    scrubState.lastHapticBucket = bucket
                }
                latestOnSeek(targetSec, true)
            }
        }
    }

    val onSliderValueChangeFinished = remember(scrubState, view) {
        {
            if (latestHasVerifiedDuration) {
                val finalPos = scrubState.dragPositionSec.coerceIn(0f, latestDuration)
                scrubState.onUserSeekCommit(finalPos)
                ObsidianHapticService.onSeekCommit(view = view)
                latestOnSeek(finalPos, false)
            } else {
                scrubState.isDragging = false
            }
        }
    }

    // Remembered stable slot lambdas: when WaveformSliderValueLeaf recomposes on progress ticks,
    // Material 3 Slider invokes these lambdas and Compose skips both child composables completely.
    val thumbSlot: @Composable (SliderState) -> Unit = remember(
        scrubState,
        hasVerifiedDuration,
        disabledThumbColor
    ) {
        {
            WaveformPlayheadThumb(
                scrubState = scrubState,
                hasVerifiedDuration = hasVerifiedDuration,
                disabledThumbColor = disabledThumbColor
            )
        }
    }

    val trackSlot: @Composable (SliderState) -> Unit = remember(
        scrubState,
        amplitudesState,
        hasVerifiedDuration,
        duration,
        resolvedActiveColor,
        resolvedInactiveColor,
        disabledThumbColor,
        abLoopStartMs,
        abLoopEndMs,
        thinLine
    ) {
        {
            if (thinLine) {
                WaveformThinLineTrack(
                    scrubState = scrubState,
                    hasVerifiedDuration = hasVerifiedDuration,
                    duration = duration,
                    activeColor = resolvedActiveColor,
                    inactiveColor = resolvedInactiveColor
                )
            } else {
                WaveformBarsTrackCanvas(
                    scrubState = scrubState,
                    amplitudesState = amplitudesState,
                    hasVerifiedDuration = hasVerifiedDuration,
                    duration = duration,
                    resolvedActiveColor = resolvedActiveColor,
                    resolvedInactiveColor = resolvedInactiveColor,
                    disabledThumbColor = disabledThumbColor,
                    abLoopStartMs = abLoopStartMs,
                    abLoopEndMs = abLoopEndMs
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(resolvedTrackHeight),
        contentAlignment = Alignment.Center
    ) {
        WaveformSliderValueLeaf(
            scrubState = scrubState,
            hasVerifiedDuration = hasVerifiedDuration,
            safeDurationSec = safeDurationSec,
            duration = duration,
            resolvedTrackHeight = resolvedTrackHeight,
            interactionSource = interactionSource,
            sliderColors = sliderColors,
            onSliderValueChange = onSliderValueChange,
            onSliderValueChangeFinished = onSliderValueChangeFinished,
            thumbSlot = thumbSlot,
            trackSlot = trackSlot
        )
    }
}

/**
 * Smallest possible recomposition scope for Material 3 [Slider]'s `value: Float` parameter.
 * Reads [WaveformScrubState.progressFraction] exclusively here while keeping [thumbSlot] and
 * [trackSlot] completely skippable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaveformSliderValueLeaf(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    safeDurationSec: Int,
    duration: Float,
    resolvedTrackHeight: Dp,
    interactionSource: MutableInteractionSource,
    sliderColors: SliderColors,
    onSliderValueChange: (Float) -> Unit,
    onSliderValueChangeFinished: () -> Unit,
    thumbSlot: @Composable (SliderState) -> Unit,
    trackSlot: @Composable (SliderState) -> Unit
) {
    val progressFraction = scrubState.progressFraction(hasVerifiedDuration, duration)
    val displayedSecIntState = remember(scrubState, hasVerifiedDuration, duration) {
        derivedStateOf {
            scrubState.displayedPositionSec(hasVerifiedDuration, duration).toInt().coerceAtLeast(0)
        }
    }
    val formattedDuration = remember(hasVerifiedDuration, safeDurationSec) {
        if (hasVerifiedDuration) formatSecToTime(safeDurationSec) else ""
    }

    Slider(
        value = progressFraction,
        onValueChange = onSliderValueChange,
        onValueChangeFinished = onSliderValueChangeFinished,
        enabled = hasVerifiedDuration,
        valueRange = 0f..1f,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .height(resolvedTrackHeight)
            .semantics {
                val sec = displayedSecIntState.value
                contentDescription = if (hasVerifiedDuration) {
                    "Playback progress ${formatSecToTime(sec)} of $formattedDuration"
                } else {
                    "Playback progress ${formatSecToTime(sec)}"
                }
            },
        colors = sliderColors,
        thumb = thumbSlot,
        track = trackSlot
    )
}

/**
 * Granular playhead thumb placeholder for Material 3 [Slider] touch/layout metrics.
 * The visible crisp playhead pill is drawn directly inside [WaveformBarsTrackCanvas] at exact
 * sub-pixel VSync coordinates in lockstep with the active/inactive waveform split, eliminating
 * Slider layout passes during 60/90/120Hz smooth playback while keeping 0 thumb recompositions.
 */
@Composable
private fun WaveformPlayheadThumb(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    disabledThumbColor: Color
) {
    WaveformRecompositionProbes.onThumbRecompose?.invoke()
    val isDragging = scrubState.isDragging
    Spacer(
        modifier = Modifier.size(
            width = if (isDragging) 4.dp else 3.dp,
            height = if (isDragging) 30.dp else 24.dp
        )
    )
}

/**
 * Sleek single-line progress track: rounded inactive rail with the played portion filled.
 * Reads playback progress strictly inside [drawBehind], so playback ticks never recompose it.
 */
@Composable
private fun WaveformThinLineTrack(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    duration: Float,
    activeColor: Color,
    inactiveColor: Color
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .drawBehind {
                val radius = size.height / 2f
                val corner = CornerRadius(radius, radius)
                drawRoundRect(color = inactiveColor, cornerRadius = corner)
                if (hasVerifiedDuration && duration > 0f) {
                    val frac = scrubState.smoothProgressFraction(true, duration).coerceIn(0f, 1f)
                    if (frac > 0f) {
                        clipRect(right = size.width * frac) {
                            drawRoundRect(color = activeColor, cornerRadius = corner)
                        }
                    }
                }
            }
    )
}

/**
 * Granular waveform bars track leaf.
 * Reads [amplitudesState] inside [Modifier.drawWithCache] to pre-build [CachedWaveformPathGeometry]
 * ONCE per track/size/A-B-loop configuration (so even async waveform extraction updates only the
 * draw cache without recomposing this leaf), and reads [WaveformScrubState.smoothProgressFraction]
 * strictly inside [onDrawBehind] via two-pass [clipRect] + [drawPath] + GPU playhead pill —
 * 0 recompositions, 0 cache rebuilds, and silky 60/90/120Hz sub-pixel motion.
 */
@Composable
private fun WaveformBarsTrackCanvas(
    scrubState: WaveformScrubState,
    amplitudesState: State<FloatArray>,
    hasVerifiedDuration: Boolean,
    duration: Float,
    resolvedActiveColor: Color,
    resolvedInactiveColor: Color,
    disabledThumbColor: Color,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?
) {
    WaveformRecompositionProbes.onTrackCanvasRecompose?.invoke()
    val isDragging = scrubState.isDragging
    val unverifiedBarColor = remember(resolvedInactiveColor) {
        resolvedInactiveColor.copy(alpha = 0.18f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isDragging) 36.dp else 32.dp)
            .clip(ObsidianShapes.Dp8)
            .drawWithCache {
                WaveformRecompositionProbes.onTrackGeometryBuild?.invoke()
                val bars = amplitudesState.value
                val h = size.height
                val w = size.width
                val playheadWidthPx = (if (isDragging) 4.dp else 3.dp).toPx()
                val playheadHeightPx = (if (isDragging) 30.dp else 24.dp).toPx().coerceAtMost(h)
                val playheadCorner = CornerRadius(playheadWidthPx * 0.5f, playheadWidthPx * 0.5f)
                val playheadTop = (h - playheadHeightPx) * 0.5f
                val playheadColor = if (hasVerifiedDuration) Color.White else disabledThumbColor
                val geometry = if (w > 0f && h > 0f && bars.isNotEmpty()) {
                    buildCachedWaveformPathGeometry(
                        bars = bars,
                        width = w,
                        height = h,
                        minBarWidthPx = 2.dp.toPx(),
                        maxBarWidthPx = 6.dp.toPx(),
                        minBarHeightFloorPx = 4.dp.toPx(),
                        markerWidthPx = 2.dp.toPx(),
                        durationSec = duration,
                        abLoopStartMs = abLoopStartMs,
                        abLoopEndMs = abLoopEndMs
                    )
                } else {
                    null
                }

                onDrawBehind {
                    val geo = geometry ?: return@onDrawBehind
                    if (!hasVerifiedDuration) {
                        drawPath(path = geo.baseWaveformPath, color = unverifiedBarColor)
                        geo.abLoopWaveformPath?.let { drawPath(path = it, color = unverifiedBarColor) }
                        drawRoundRect(
                            color = playheadColor,
                            topLeft = Offset(0f, playheadTop),
                            size = Size(playheadWidthPx, playheadHeightPx),
                            cornerRadius = playheadCorner
                        )
                        return@onDrawBehind
                    }

                    val frac = scrubState.smoothProgressFraction(true, duration)
                    val splitX = (size.width * frac).coerceIn(0f, size.width)

                    if (splitX > 0f) {
                        clipRect(left = 0f, top = 0f, right = splitX, bottom = size.height) {
                            drawPath(path = geo.baseWaveformPath, color = resolvedActiveColor)
                            geo.abLoopWaveformPath?.let {
                                drawPath(path = it, color = AbLoopActiveBarColor)
                            }
                        }
                    }

                    if (splitX < size.width) {
                        clipRect(left = splitX, top = 0f, right = size.width, bottom = size.height) {
                            drawPath(path = geo.baseWaveformPath, color = resolvedInactiveColor)
                            geo.abLoopWaveformPath?.let {
                                drawPath(path = it, color = AbLoopInactiveBarColor)
                            }
                        }
                    }

                    geo.abMarkersPath?.let {
                        drawPath(path = it, color = AbLoopHighlightColor)
                    }

                    val playheadLeft = (splitX - playheadWidthPx * 0.5f)
                        .coerceIn(0f, (size.width - playheadWidthPx).coerceAtLeast(0f))
                    drawRoundRect(
                        color = playheadColor,
                        topLeft = Offset(playheadLeft, playheadTop),
                        size = Size(playheadWidthPx, playheadHeightPx),
                        cornerRadius = playheadCorner
                    )
                }
            }
    )
}

/**
 * Static container row for timeline timestamps. Never reads playback position directly;
 * delegates dynamic text to three independent granular leaves so the row itself has
 * 0 recompositions during playback.
 */
@Composable
private fun WaveformTimestampRow(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    safeDurationSec: Int,
    duration: Float,
    displayMode: TimelineDisplayMode,
    resolvedActiveColor: Color,
    onToggleDisplayMode: (() -> Unit)?,
    centerContent: @Composable (() -> Unit)? = null
) {
    WaveformRecompositionProbes.onTimestampRowRecompose?.invoke()
    var localDisplayMode by remember(displayMode) { mutableStateOf(displayMode) }
    val interactionSource = remember { MutableInteractionSource() }
    val latestOnToggle by rememberUpdatedState(onToggleDisplayMode)

    val formattedTotal = remember(hasVerifiedDuration, safeDurationSec) {
        if (hasVerifiedDuration) formatSecToTime(safeDurationSec) else "--:--"
    }
    val onToggleClick = remember {
        {
            localDisplayMode = if (localDisplayMode == TimelineDisplayMode.REMAINING_TOTAL) {
                TimelineDisplayMode.ELAPSED_TOTAL
            } else {
                TimelineDisplayMode.REMAINING_TOTAL
            }
            latestOnToggle?.invoke()
            Unit
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 24.dp)
            .padding(horizontal = 4.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onToggleClick
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        WaveformElapsedTimeLeaf(
            scrubState = scrubState,
            hasVerifiedDuration = hasVerifiedDuration,
            safeDurationSec = safeDurationSec,
            duration = duration,
            resolvedActiveColor = resolvedActiveColor
        )

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center
        ) {
            centerContent?.invoke()
            WaveformDragBadgeLeaf(
                scrubState = scrubState,
                hasVerifiedDuration = hasVerifiedDuration,
                duration = duration,
                resolvedActiveColor = resolvedActiveColor
            )
        }

        WaveformTotalOrRemainingTimeLeaf(
            scrubState = scrubState,
            hasVerifiedDuration = hasVerifiedDuration,
            safeDurationSec = safeDurationSec,
            duration = duration,
            formattedTotal = formattedTotal,
            showRemaining = localDisplayMode == TimelineDisplayMode.REMAINING_TOTAL
        )
    }
}

/**
 * Elapsed timestamp leaf: uses an integer-second [derivedStateOf] so it recomposes
 * at most once per whole second (1 Hz) during playback rather than 30-60 Hz.
 */
@Composable
private fun WaveformElapsedTimeLeaf(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    safeDurationSec: Int,
    duration: Float,
    resolvedActiveColor: Color
) {
    WaveformRecompositionProbes.onElapsedTimeLeafRecompose?.invoke()
    val colorScheme = MaterialTheme.colorScheme
    val currentSecInt by remember(scrubState, hasVerifiedDuration, safeDurationSec, duration) {
        derivedStateOf {
            scrubState.displayedPositionSec(hasVerifiedDuration, duration).toInt().coerceAtLeast(0).let {
                if (hasVerifiedDuration) it.coerceAtMost(safeDurationSec) else it
            }
        }
    }
    val isDragging = scrubState.isDragging
    val formattedCurrent = remember(currentSecInt) { formatSecToTime(currentSecInt) }

    Text(
        text = formattedCurrent,
        fontSize = 11.5.sp,
        fontWeight = if (isDragging) FontWeight.Bold else FontWeight.SemiBold,
        fontFamily = ObsidianTheme.monoFont,
        color = if (isDragging) resolvedActiveColor else colorScheme.onSurface.copy(alpha = 0.82f),
        letterSpacing = 0.2.sp
    )
}

/**
 * Drag-percentage pill leaf: reads ONLY [WaveformScrubState.isDragging] during playback
 * (0 recompositions while playing), and tracks drag percent exclusively while scrubbing.
 */
@Composable
private fun WaveformDragBadgeLeaf(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    duration: Float,
    resolvedActiveColor: Color
) {
    val isDragging = scrubState.isDragging
    if (!isDragging || !hasVerifiedDuration) {
        Spacer(modifier = Modifier.size(1.dp))
        return
    }
    val colorScheme = MaterialTheme.colorScheme
    val dragPercent by remember(scrubState, duration) {
        derivedStateOf {
            (scrubState.progressFraction(true, duration) * 100f).toInt()
        }
    }
    val dragBadgeBorder = remember(resolvedActiveColor) {
        BorderStroke(0.75.dp, resolvedActiveColor.copy(alpha = 0.30f))
    }

    Surface(
        shape = ObsidianShapes.Dp10,
        color = colorScheme.primaryContainer,
        border = dragBadgeBorder
    ) {
        Text(
            text = "$dragPercent%",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = ObsidianTheme.monoFont,
            color = colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

/**
 * Right-side duration/remaining leaf: in default total-duration mode, reads NO playback
 * position state at all (0 recompositions during playback). Only subscribes to integer-second
 * updates (1 Hz) when the user taps the timestamp row to show remaining countdown.
 */
@Composable
private fun WaveformTotalOrRemainingTimeLeaf(
    scrubState: WaveformScrubState,
    hasVerifiedDuration: Boolean,
    safeDurationSec: Int,
    duration: Float,
    formattedTotal: String,
    showRemaining: Boolean
) {
    WaveformRecompositionProbes.onTotalTimeLeafRecompose?.invoke()
    val colorScheme = MaterialTheme.colorScheme
    val rightText = if (!showRemaining || !hasVerifiedDuration) {
        formattedTotal
    } else {
        val remainingSecInt by remember(scrubState, safeDurationSec, duration) {
            derivedStateOf {
                val cur = scrubState.displayedPositionSec(true, duration).toInt().coerceIn(0, safeDurationSec)
                (safeDurationSec - cur).coerceAtLeast(0)
            }
        }
        remember(remainingSecInt) { "-${formatSecToTime(remainingSecInt)}" }
    }

    Text(
        text = rightText,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = ObsidianTheme.monoFont,
        color = colorScheme.onSurfaceVariant,
        letterSpacing = 0.2.sp
    )
}
