package com.anuj.obsidian.ui.components

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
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
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter
import com.anuj.obsidian.audio.lyrics.SyncedLyricLine
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.animation.AnimatedPlayPauseIcon
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.bounceCombinedClickable
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.StateFlow

private val FullPlayerToolPillShape = ObsidianShapes.Dp16
private val CapsulePillShape = ObsidianShapes.Dp21
private val InlineLyricPillShape = CircleShape
private val INLINE_BRACKET_TAG_REGEX = Regex("""\[[^\]]*]""")
private val LoadingLocalColor = Color(0xFFFFB300)
private val LoadingRecoverColor = Color(0xFF00ACC1)
private val LoadingNetworkColor = Color(0xFF29B6F6)
private val PlayIconDark = Color(0xFF0A0A0F)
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

@Composable
internal fun FullPlayerCapsuleActionButton(
    icon: ImageVector,
    contentDescription: String,
    label: String,
    accentColor: Color,
    testTag: String,
    isActive: Boolean,
    compactWidth: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val targetBg = if (isActive) accentColor.copy(alpha = 0.24f) else Color.Transparent
    val targetTint = if (isActive) accentColor else onSurface.copy(alpha = 0.90f)

    val animatedBgState = animateColorAsState(
        targetValue = targetBg,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "capsule_btn_bg_$testTag"
    )
    val animatedTintState = animateColorAsState(
        targetValue = targetTint,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "capsule_btn_tint_$testTag"
    )

    val clickMod = if (onLongClick != null) {
        Modifier.bounceCombinedClickable(
            shape = CapsulePillShape,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.bounceClickable(
            shape = CapsulePillShape,
            onClick = onClick
        )
    }

    val horizontalPad = if (compactWidth) 4.dp else 8.dp
    val iconSize = if (compactWidth) 15.dp else 16.dp
    val fontSize = if (compactWidth) 10.5.sp else 11.5.sp

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .drawWithCache {
                val outline = CapsulePillShape.createOutline(size, layoutDirection, this)
                val strokeStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 0.75.dp.toPx())
                onDrawBehind {
                    val bg = animatedBgState.value
                    if (bg.alpha > 0.004f) {
                        drawOutline(outline = outline, color = bg)
                        drawOutline(
                            outline = outline,
                            color = accentColor.copy(alpha = (bg.alpha * 2f).coerceIn(0f, 0.48f)),
                            style = strokeStyle
                        )
                    }
                }
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = isActive
                this.contentDescription = contentDescription
            }
            .then(clickMod)
            .testTag(testTag)
            .padding(horizontal = horizontalPad, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CapsuleTintedContentLeaf(
            icon = icon,
            label = label,
            iconSize = iconSize,
            fontSize = fontSize,
            compactWidth = compactWidth,
            tintState = animatedTintState
        )
    }
}

@Composable
private fun CapsuleTintedContentLeaf(
    icon: ImageVector,
    label: String,
    iconSize: Dp,
    fontSize: TextUnit,
    compactWidth: Boolean,
    tintState: androidx.compose.runtime.State<Color>
) {
    val tint = tintState.value
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(iconSize)
    )
    Spacer(modifier = Modifier.width(if (compactWidth) 3.dp else 4.dp))
    Text(
        text = label,
        color = tint,
        fontSize = fontSize,
        fontWeight = FontWeight.SemiBold,
        fontFamily = ObsidianTheme.bodyFont,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis
    )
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
        lerp(MaterialTheme.colorScheme.surfaceContainerHigh, accentColor, 0.22f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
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
        if (isActive) accentBorderColor.copy(alpha = 0.50f) else colorScheme.outlineVariant.copy(alpha = 0.55f)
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
                val strokeStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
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

private val PlayButtonRippleShape = ObsidianShapes.Dp22

@Composable
internal fun FullPlayerDominantPlayButton(
    isPlaying: Boolean,
    loadingType: PlaybackLoadingType,
    playBtnSize: Dp,
    playIconSize: Dp,
    dynamicPrimaryColor: Color,
    onTogglePlayPause: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val isBusy = loadingType.isLoading
    val isReducedMotion = isObsidianReducedMotion()
    val targetMorphRadius = if (isPlaying && !isBusy) (playBtnSize * 0.30f) else (playBtnSize / 2f)
    val morphRadiusState = animateDpAsState(
        targetValue = targetMorphRadius,
        animationSpec = if (isReducedMotion) snap() else ObsidianMotion.Component.PlayButtonMorph,
        label = "m3_expressive_play_morph_radius"
    )
    val containerColor = when {
        loadingType.isLocalStorage -> LoadingLocalColor
        loadingType.isRecovering -> LoadingRecoverColor
        loadingType.isNetwork -> LoadingNetworkColor
        else -> Color.White
    }
    val iconColor = if (isBusy) Color.White else PlayIconDark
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

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
    ) {
        // Draw the morphing rounded-rect strictly in drawBehind so play/pause morphing never
        // allocates RoundedCornerShape or restarts bounceClickable on every animation frame.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(playBtnSize.coerceAtLeast(48.dp))
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = actionDescription
                }
                .bounceClickable(shape = PlayButtonRippleShape, hapticEnabled = false, onClick = handlePlayToggle)
                .drawBehind {
                    val radiusPx = morphRadiusState.value.toPx().coerceAtMost(minOf(size.width, size.height) * 0.5f)
                    drawRoundRect(
                        color = containerColor,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radiusPx, radiusPx)
                    )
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
                    tint = iconColor,
                    size = playIconSize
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

    val colorScheme = MaterialTheme.colorScheme
    val containerBg = remember(colorScheme.surfaceContainer, colorScheme.surfaceContainerHigh, isFallbackHint) {
        if (isFallbackHint) colorScheme.surfaceContainer else colorScheme.surfaceContainerHigh
    }
    val containerBorder = remember(accentColor, colorScheme.outlineVariant, isFallbackHint) {
        BorderStroke(
            width = 1.dp,
            color = if (isFallbackHint) colorScheme.outlineVariant.copy(alpha = 0.55f) else accentColor.copy(alpha = 0.45f)
        )
    }

    val pillShape = InlineLyricPillShape
    Surface(
        shape = pillShape,
        color = containerBg,
        border = containerBorder,
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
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
                isReducedMotion = isReducedMotion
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
    isReducedMotion: Boolean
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

    if (parsedData.lines.size > 1) {
        LaunchedEffect(parsedData, currentPositionFlow, offsetMsState, lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    currentPositionFlow,
                    snapshotFlow { offsetMsState.value }
                ) { posSec, offsetMs ->
                    val shiftedMs = ((posSec * 1000f).toLong() + offsetMs).coerceAtLeast(0L)
                    SyncedLyricsParser.findActiveLineIndex(parsedData.lines, shiftedMs)
                }.collect { idx ->
                    if (idx != activeIndexState.intValue) {
                        activeIndexState.intValue = idx
                    }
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
        modifier = Modifier.semantics {
            contentDescription = if (isFallbackHint) {
                "Open live lyrics"
            } else {
                "Current lyric: $displayText. Open full lyrics."
            }
        }
    ) { line ->
        Text(
            text = line,
            color = if (isFallbackHint) White64 else White96,
            fontSize = 13.sp,
            fontWeight = if (isFallbackHint) FontWeight.Medium else FontWeight.SemiBold,
            letterSpacing = (-0.15).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (isReducedMotion || !isPlaying) Modifier else Modifier.basicMarquee(initialDelayMillis = 1600, repeatDelayMillis = 3000)
        )
    }
}
