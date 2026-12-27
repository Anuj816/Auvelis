package com.anuj.obsidian.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter
import com.anuj.obsidian.audio.lyrics.SyncedLyricLine
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.animation.AnimatedPlayPauseIcon
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.StateFlow

private val FullPlayerToolPillShape = ObsidianShapes.Dp16
private val InlineLyricPillShape = CircleShape
private val INLINE_BRACKET_TAG_REGEX = Regex("""\[[^\]]*]""")
private val White25 = Color.White.copy(alpha = 0.25f)
private val White56 = Color.White.copy(alpha = 0.56f)
private val White64 = Color.White.copy(alpha = 0.64f)
private val White96 = Color.White.copy(alpha = 0.96f)

@VisibleForTesting
internal object InlineLyricRecompositionProbes {
    @Volatile var onTickerOuterRecompose: (() -> Unit)? = null
    @Volatile var onLyricTextLeafRecompose: (() -> Unit)? = null

    fun reset() {
        onTickerOuterRecompose = null
        onLyricTextLeafRecompose = null
    }
}

@Immutable
private class ParsedInlineLyricsData(
    val lines: List<SyncedLyricLine>,
    val trimmedLines: List<String>,
    val firstNonBlank: String
)

internal fun launchShareTrackIntent(context: Context, track: DownloadedTrack) {
    com.anuj.obsidian.util.TrackShareHelper.shareTrack(context, track)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun FullPlayerToolPill(
    icon: ImageVector,
    contentDescription: String,
    label: String,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    isActive: Boolean = false,
    iconTint: Color = if (isActive) accentColor else MaterialTheme.colorScheme.onSurface,
    textColor: Color = if (isActive) accentColor else MaterialTheme.colorScheme.onSurface,
    containerColor: Color = if (isActive) {
        lerp(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f), accentColor, 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    },
    accentBorderColor: Color = accentColor,
    compact: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val horizontalPad = if (compact) 11.dp else 13.dp
    val verticalPad = if (compact) 9.dp else 10.dp
    val iconSize = if (compact) 14.5.dp else 15.dp
    val fontSize: TextUnit = if (compact) 11.sp else 11.5.sp
    val borderColor = remember(isActive, accentBorderColor, colorScheme.outlineVariant) {
        if (isActive) accentBorderColor.copy(alpha = 0.30f) else colorScheme.outlineVariant.copy(alpha = 0.35f)
    }
    val handleClick = remember(haptic, onClick) {
        {
            haptic.safePerform()
            onClick()
        }
    }
    val handleLongClick = remember(haptic, onLongClick) {
        onLongClick?.let { longClick ->
            {
                haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                longClick()
            }
        }
    }

    // pressSpring adds the same spring scale as the transport buttons without a per-pill
    // LaunchedEffect, keeping Tools open cheap.
    @OptIn(ExperimentalFoundationApi::class)
    val clickMod = if (handleLongClick != null) {
        Modifier.combinedClickable(
            onClick = handleClick,
            onLongClick = handleLongClick
        )
    } else {
        Modifier.clickable(onClick = handleClick)
    }

    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .pressSpring(scaleDown = 0.96f)
            .clip(FullPlayerToolPillShape)
            .drawWithCache {
                val outline = FullPlayerToolPillShape.createOutline(size, layoutDirection, this)
                val strokeStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.75.dp.toPx())
                onDrawBehind {
                    drawOutline(outline = outline, color = containerColor)
                    drawOutline(outline = outline, color = borderColor, style = strokeStyle)
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = isActive
                this.contentDescription = contentDescription
            }
            .then(clickMod)
            .testTag(testTag)
            .padding(horizontal = horizontalPad, vertical = verticalPad),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(iconSize)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            fontFamily = ObsidianTheme.bodyFont,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun FullPlayerDominantPlayButton(
    isPlaying: Boolean,
    loadingType: PlaybackLoadingType,
    playBtnSize: Dp,
    playIconSize: Dp,
    onTogglePlayPause: () -> Unit,
    flatStyle: Boolean = false,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestOnTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
    val handlePlayToggle = remember(view) {
        {
            // Never delay actual playback invocation for animation completion.
            ObsidianHapticService.onPlayPause(isPlayingAfterToggle = !latestIsPlaying, view = view)
            latestOnTogglePlayPause()
        }
    }
    val actionDescription = when {
        loadingType.isLocalStorage -> "Loading local audio file"
        loadingType.isRecovering -> "Recovering playback source"
        loadingType.isNetwork -> "Buffering network audio"
        isPlaying -> "Pause playback"
        else -> "Start playback"
    }
    val resolvedIconSize = (playBtnSize * 0.78f).coerceAtLeast(playIconSize)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(playBtnSize.coerceAtLeast(48.dp))
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = actionDescription
                }
                .circularBounceClickable(hapticEnabled = false, onClick = handlePlayToggle)
                .drawWithCache {
                    // Frosted glass disc: neutral so it matches the bare white prev/next icons on any artwork.
                    val minSide = size.minDimension
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val discRadius = minSide * 0.42f
                    val haloRadius = minSide * 0.5f
                    val shadowCenter = Offset(center.x, center.y + discRadius * 0.12f)
                    val haloBrush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.18f),
                            Color.White.copy(alpha = 0.05f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = haloRadius
                    )
                    val shadowRadius = discRadius * 1.02f
                    val shadowBrush = Brush.radialGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.44f),
                            Color.Black.copy(alpha = 0.2f),
                            Color.Transparent
                        ),
                        center = shadowCenter,
                        radius = shadowRadius
                    )
                    val glassBrush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.34f),
                            Color.White.copy(alpha = 0.16f),
                            Color.White.copy(alpha = 0.08f)
                        ),
                        start = Offset(center.x - discRadius * 0.55f, center.y - discRadius),
                        end = Offset(center.x + discRadius * 0.55f, center.y + discRadius)
                    )
                    val capBrush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.42f),
                            Color.White.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        center = Offset(center.x, center.y - discRadius * 0.46f),
                        radius = discRadius * 0.86f
                    )
                    val rimBrush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.8f),
                            Color.White.copy(alpha = 0.24f),
                            Color.White.copy(alpha = 0.46f)
                        ),
                        start = Offset(center.x - discRadius, center.y - discRadius),
                        end = Offset(center.x + discRadius, center.y + discRadius)
                    )
                    val rimStroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.25.dp.toPx())
                    val innerRingStroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.75.dp.toPx())
                    onDrawBehind {
                        // Flat style: bare white glyph like the reference player, no glass disc.
                        if (flatStyle) return@onDrawBehind
                        drawCircle(brush = haloBrush, radius = haloRadius, center = center)
                        drawCircle(brush = shadowBrush, radius = shadowRadius, center = shadowCenter)
                        drawCircle(color = Color.Black.copy(alpha = 0.22f), radius = discRadius, center = center)
                        drawCircle(brush = glassBrush, radius = discRadius, center = center)
                        drawCircle(brush = capBrush, radius = discRadius, center = center)
                        drawCircle(brush = rimBrush, radius = discRadius, center = center, style = rimStroke)
                        drawCircle(
                            color = Color.White.copy(alpha = 0.1f),
                            radius = discRadius * 0.86f,
                            center = center,
                            style = innerRingStroke
                        )
                    }
                }
                .testTag("full_player_play_pause")
        ) {
            if (loadingType.isLocalStorage) {
                ObsidianLoadingSpinner(
                    size = playBtnSize * 0.65f,
                    strokeWidth = 3.2.dp,
                    color = Color.White,
                    trackColor = White25
                )
                Icon(
                    imageVector = Icons.Default.Storage,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            } else if (loadingType.isNetwork || loadingType.isRecovering) {
                ObsidianLoadingSpinner(
                    size = playBtnSize * 0.65f,
                    strokeWidth = 3.2.dp,
                    color = Color.White,
                    trackColor = White25
                )
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            } else {
                AnimatedPlayPauseIcon(
                    isPlaying = isPlaying,
                    tint = Color.White,
                    size = resolvedIconSize
                )
            }
        }
    }
}

@Composable
internal fun InlineSyncedLyricTicker(
    trackId: Long = 0L,
    lyrics: String,
    currentPositionFlow: StateFlow<Float>,
    accentColor: Color,
    centered: Boolean,
    onClick: () -> Unit,
    isPlaying: Boolean = true,
    showPlaceholderWhenEmpty: Boolean = false,
    plain: Boolean = false,
    textScale: Float = 1f,
    modifier: Modifier = Modifier
) {
    InlineLyricRecompositionProbes.onTickerOuterRecompose?.invoke()
    val context = LocalContext.current
    val isReducedMotion = isObsidianReducedMotion()
    // Fast O(1) synchronous cache hit; parse off Main thread on cache miss to prevent track-skip jank.
    val cachedLines = remember(lyrics) { SyncedLyricsParser.getCached(lyrics) }
    val parsedLines by androidx.compose.runtime.produceState(
        initialValue = cachedLines ?: emptyList(),
        key1 = lyrics
    ) {
        if (cachedLines != null) {
            value = cachedLines
        } else if (lyrics.isNotBlank()) {
            value = withContext(Dispatchers.Default) {
                SyncedLyricsParser.parse(lyrics)
            }
        } else {
            value = emptyList()
        }
    }
    val parsedData = remember(parsedLines) {
        val trimmed = parsedLines.map { it.rawText.trim() }
        ParsedInlineLyricsData(
            lines = parsedLines,
            trimmedLines = trimmed,
            firstNonBlank = trimmed.firstOrNull { it.isNotEmpty() }.orEmpty()
        )
    }
    val plainFirstLine = remember(lyrics, parsedData.lines.isEmpty()) {
        if (parsedData.lines.isNotEmpty() || lyrics.isBlank()) {
            ""
        } else {
            lyrics.lineSequence()
                .map { it.replace(INLINE_BRACKET_TAG_REGEX, "").trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
        }
    }
    // The preview is karaoke-only: without time-synced lines there is nothing to sweep, so it
    // stays hidden instead of showing a static plain-lyric line. When the caller asked for a
    // placeholder, reserve the ticker's exact visible height anyway so surrounding layout
    // (artwork/metadata) never shifts between synced and unsynced tracks.
    if (parsedData.lines.none { it.startMs >= 0L }) {
        if (showPlaceholderWhenEmpty) {
            if (plain) {
                Row(modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Spacer(modifier = Modifier.height((20f * textScale).dp))
                }
            } else {
                Spacer(modifier = modifier.defaultMinSize(minHeight = (36f * textScale).dp))
            }
        }
        return
    }
    // Keep track offset in an un-read State<Long> here so async IO load never recomposes the outer pill.
    val offsetMsState = remember(trackId) { mutableLongStateOf(0L) }
    LaunchedEffect(trackId) {
        offsetMsState.longValue = withContext(Dispatchers.IO) {
            runCatching {
                KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, trackId)
            }.getOrDefault(0L)
        }
    }

    val isFallbackHint = parsedData.firstNonBlank.isEmpty() && plainFirstLine.isEmpty()
    if (isFallbackHint && !showPlaceholderWhenEmpty) return

    if (plain) {
        // Left-aligned lyric with trailing chevron (Apple Music style): no accent pill, no quote glyph.
        Row(
            modifier = modifier
                .semantics(mergeDescendants = true) { role = Role.Button }
                .bounceClickable(
                    scaleDown = 0.98f,
                    shape = androidx.compose.ui.graphics.RectangleShape,
                    onClick = onClick
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InlineSyncedLyricTextLeaf(
                parsedData = parsedData,
                plainFirstLine = plainFirstLine,
                isFallbackHint = isFallbackHint,
                offsetMsState = offsetMsState,
                currentPositionFlow = currentPositionFlow,
                isPlaying = isPlaying,
                isReducedMotion = isReducedMotion,
                accentColor = accentColor,
                plain = true,
                textScale = textScale,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.size(20.dp)
            )
        }
        return
    }

    val colorScheme = MaterialTheme.colorScheme
    val containerBg = colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    val containerBorder = remember(accentColor, colorScheme.outlineVariant, isFallbackHint) {
        BorderStroke(
            width = 0.75.dp,
            color = if (isFallbackHint) colorScheme.outlineVariant.copy(alpha = 0.35f) else accentColor.copy(alpha = 0.30f)
        )
    }

    val pillShape = InlineLyricPillShape
    Surface(
        shape = pillShape,
        color = containerBg,
        border = containerBorder,
        modifier = modifier
            .defaultMinSize(minHeight = (36f * textScale).dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .bounceClickable(scaleDown = 0.97f, shape = pillShape, onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
        ) {
            Icon(
                imageVector = Icons.Default.FormatQuote,
                contentDescription = null,
                tint = if (isFallbackHint) White56 else accentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            InlineSyncedLyricTextLeaf(
                parsedData = parsedData,
                plainFirstLine = plainFirstLine,
                isFallbackHint = isFallbackHint,
                offsetMsState = offsetMsState,
                currentPositionFlow = currentPositionFlow,
                isPlaying = isPlaying,
                isReducedMotion = isReducedMotion,
                accentColor = accentColor,
                textScale = textScale
            )
        }
    }
}

/**
 * Granular playback-position-scoped leaf for the inline lyric pill text.
 * Collects [currentPositionFlow] only when multiple synced lines exist, tracks primitive
 * `activeLineIndex: Int` with zero per-tick string allocations, and recomposes ONLY when
 * playback crosses an actual lyric line boundary.
 */
@Composable
private fun InlineSyncedLyricTextLeaf(
    parsedData: ParsedInlineLyricsData,
    plainFirstLine: String,
    isFallbackHint: Boolean,
    offsetMsState: State<Long>,
    currentPositionFlow: StateFlow<Float>,
    isPlaying: Boolean,
    isReducedMotion: Boolean,
    accentColor: Color,
    plain: Boolean = false,
    textScale: Float = 1f,
    modifier: Modifier = Modifier
) {
    InlineLyricRecompositionProbes.onLyricTextLeafRecompose?.invoke()
    val lifecycleOwner = LocalLifecycleOwner.current
    val activeIndexState = remember(parsedData) {
        val initialIdx = if (parsedData.lines.isNotEmpty()) {
            val shiftedMs = ((currentPositionFlow.value * 1000f).toLong() + offsetMsState.value).coerceAtLeast(0L)
            SyncedLyricsParser.findActiveLineIndex(parsedData.lines, shiftedMs)
        } else {
            -1
        }
        mutableIntStateOf(initialIdx)
    }

    val lineProgressState = remember(parsedData) { mutableFloatStateOf(0f) }
    // Phase-lock anchor for the sweep: coarse position ticks reset it, VSync frames extrapolate
    // between ticks (the same trick as the seekbar's smooth playhead), so the fill glides
    // instead of advancing in steps. [positionMs, anchorNanos]
    val lyricAnchor = remember(parsedData) {
        val shiftedInitialMs = ((currentPositionFlow.value * 1000f).toLong() + offsetMsState.value)
            .coerceAtLeast(0L)
        longArrayOf(shiftedInitialMs, System.nanoTime())
    }
    fun progressForShiftedMs(shiftedMs: Long): Float {
        val line = parsedData.lines.getOrNull(activeIndexState.intValue)
        return if (line != null && line.endMs > line.startMs) {
            ((shiftedMs - line.startMs).toFloat() / (line.endMs - line.startMs).toFloat())
                .coerceIn(0f, 1f)
        } else {
            0f
        }
    }
    LaunchedEffect(parsedData, currentPositionFlow, offsetMsState, lifecycleOwner) {
        if (parsedData.lines.isEmpty()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(
                currentPositionFlow,
                snapshotFlow { offsetMsState.value }
            ) { posSec, offsetMs -> posSec to offsetMs }
                .collect { (posSec, offsetMs) ->
                    val shiftedMs = ((posSec * 1000f).toLong() + offsetMs).coerceAtLeast(0L)
                    lyricAnchor[0] = shiftedMs
                    lyricAnchor[1] = System.nanoTime()
                    if (parsedData.lines.size > 1) {
                        val idx = SyncedLyricsParser.findActiveLineIndex(parsedData.lines, shiftedMs)
                        if (idx != activeIndexState.intValue) {
                            activeIndexState.intValue = idx
                        }
                    }
                    // Draw-phase progress for the karaoke sweep: only invalidates drawing, never composition.
                    lineProgressState.floatValue = progressForShiftedMs(shiftedMs)
                }
        }
    }
    LaunchedEffect(parsedData, lifecycleOwner, isPlaying, isReducedMotion) {
        if (parsedData.lines.isEmpty() || isReducedMotion) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!isPlaying) {
                lineProgressState.floatValue = progressForShiftedMs(lyricAnchor[0])
                return@repeatOnLifecycle
            }
            while (true) {
                withFrameNanos { frameNanos ->
                    val elapsedMs = ((frameNanos - lyricAnchor[1]).coerceAtLeast(0L) / 1_000_000L)
                        .coerceAtMost(2_000L)
                    val extrapolatedMs = lyricAnchor[0] + elapsedMs
                    if (parsedData.lines.size > 1) {
                        val idx = SyncedLyricsParser.findActiveLineIndex(parsedData.lines, extrapolatedMs)
                        if (idx != activeIndexState.intValue) {
                            activeIndexState.intValue = idx
                        }
                    }
                    lineProgressState.floatValue = progressForShiftedMs(extrapolatedMs)
                }
            }
        }
    }

    val activeIdx = activeIndexState.intValue
    val displayText = when {
        isFallbackHint -> "Tap for live lyrics"
        parsedData.lines.isNotEmpty() -> {
            val lineText = if (activeIdx in parsedData.trimmedLines.indices) {
                parsedData.trimmedLines[activeIdx]
            } else {
                ""
            }
            lineText.ifBlank { parsedData.firstNonBlank }
        }
        else -> plainFirstLine
    }

    AnimatedContent(
        targetState = displayText,
        transitionSpec = {
            if (isReducedMotion) {
                (ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut)
                    .using(SizeTransform(clip = false) { _, _ -> snap() })
            } else {
                // Pure GPU slide+fade with snap SizeTransform prevents layout relayout thrashing
                ((slideInVertically(
                    animationSpec = MotionSpec.SpringSmoothIntOffset,
                    initialOffsetY = { (it * 0.42f).toInt() }
                ) + fadeIn(ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                    (slideOutVertically(
                        animationSpec = MotionSpec.SpringSmoothIntOffset,
                        targetOffsetY = { -(it * 0.42f).toInt() }
                    ) + fadeOut(ObsidianMotion.PlayerFadeExitSpring)))
                    .using(SizeTransform(clip = false) { _, _ -> snap() })
            }
        },
        label = "inline_lyric_ticker",
        modifier = modifier.semantics {
            contentDescription = if (isFallbackHint) {
                "Open live lyrics"
            } else {
                "Current lyric: $displayText. Open full lyrics."
            }
        }
    ) { line ->
        val marqueeEnabled = !isReducedMotion && isPlaying
        // Karaoke sweep only makes sense with real timestamps; plain lyrics stay a static line.
        val karaokeActive = !isFallbackHint && parsedData.lines.any { it.startMs >= 0L }
        val fontWeight = if (isFallbackHint || plain) FontWeight.Medium else FontWeight.SemiBold
        val textStyle = LocalTextStyle.current.copy(
            fontSize = (if (plain) 15.sp else 13.sp) * textScale,
            fontWeight = fontWeight,
            letterSpacing = (-0.15).sp,
            shadow = if (isFallbackHint) {
                null
            } else {
                Shadow(color = Color.White.copy(alpha = 0.45f), blurRadius = 10f)
            }
        )
        // Karaoke preview: the active line is drawn twice - a muted base and an accent layer
        // clipped by the line's playback progress read in the draw phase.
        Box(
            modifier = if (marqueeEnabled) {
                Modifier.basicMarquee(initialDelayMillis = 1600, repeatDelayMillis = 3000)
            } else {
                Modifier
            }
        ) {
            Text(
                text = line,
                // Karaoke preview stays in the app's white design: muted base under a bright sweep.
                color = if (isFallbackHint || karaokeActive) White64 else White96,
                style = textStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (karaokeActive) {
                Text(
                    text = line,
                    color = Color.White,
                    style = textStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.drawWithContent {
                        // The outgoing line keeps its full fill while it slides away; only the
                        // current line follows the clock, so the sweep never snaps backwards.
                        val progress = if (line == displayText) {
                            lineProgressState.floatValue.coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                        clipRect(right = size.width * progress) {
                            this@drawWithContent.drawContent()
                        }
                    }
                )
            }
        }
    }
}
