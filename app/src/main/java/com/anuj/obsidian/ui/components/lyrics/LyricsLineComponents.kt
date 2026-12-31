package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LongState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.lyrics.SyncedLyricLine
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.audio.lyrics.SyncedWordToken
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

private val LYRIC_GLIDE_EASING = com.anuj.obsidian.ui.animation.ObsidianMotion.Lyrics.GlideEasing
private val LYRIC_ROW_SPRING = com.anuj.obsidian.ui.animation.ObsidianMotion.Lyrics.RowSpring
private val LYRIC_FOCUS_SPRING = com.anuj.obsidian.ui.animation.ObsidianMotion.Lyrics.FocusSpring
private val LYRIC_SCROLL_SPRING = com.anuj.obsidian.ui.animation.ObsidianMotion.Lyrics.ScrollSpring
private val LYRIC_SETTLE_SPRING = com.anuj.obsidian.ui.animation.ObsidianMotion.Lyrics.SettleSpring
private val KaraokeWordShape = ObsidianShapes.Dp6
private val LyricProgressShape = ObsidianShapes.Dp2
private val LyricLineCardShape = ObsidianShapes.Dp16

@Immutable
data class LyricLine(
    val timeSeconds: Float,
    val text: String,
    val translation: String = "",
    val romanized: String = "",
    val syncedLine: SyncedLyricLine? = null
)

fun parseLrc(raw: String): List<LyricLine> {
    return SyncedLyricsParser.parse(raw).map { line ->
        LyricLine(
            timeSeconds = line.timeSeconds,
            text = line.rawText,
            translation = line.translationText,
            romanized = line.romanizedText,
            syncedLine = line
        )
    }
}

internal suspend fun smoothScrollToLyricLine(
    listState: LazyListState,
    targetIndex: Int,
    fallbackOffsetPx: Int,
    immediate: Boolean
) {
    val layoutInfo = listState.layoutInfo
    val viewportHeight = layoutInfo.viewportSize.height
    val focalY = if (viewportHeight > 0) viewportHeight * 0.36f else (-fallbackOffsetPx).toFloat()

    if (immediate) {
        runCatching { listState.scrollToItem(index = targetIndex, scrollOffset = -focalY.toInt()) }
        return
    }

    val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
    if (visibleItem != null && viewportHeight > 0) {
        val itemCenterY = visibleItem.offset + (visibleItem.size * 0.5f)
        val deltaPx = itemCenterY - focalY
        if (abs(deltaPx) > 2f) {
            runCatching {
                listState.animateScrollBy(
                    value = deltaPx,
                    animationSpec = LYRIC_SCROLL_SPRING
                )
            }
        }
    } else {
        runCatching { listState.animateScrollToItem(index = targetIndex, scrollOffset = -focalY.toInt()) }
        val settled = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
        if (settled != null && viewportHeight > 0) {
            val refineDelta = (settled.offset + settled.size * 0.5f) - focalY
            if (abs(refineDelta) > 10f) {
                runCatching {
                    listState.animateScrollBy(
                        value = refineDelta,
                        animationSpec = LYRIC_SETTLE_SPRING
                    )
                }
            }
        }
    }
}

/**
 * Isolated LazyColumn host that reads [activeIndexState] strictly at the list-item scope,
 * ensuring line transitions NEVER recompose LyricsSheet's header, action pills, offset bar, or footer.
 */
@Composable
internal fun LyricsLazyList(
    listState: LazyListState,
    parsedLines: List<LyricLine>,
    syncedLines: List<SyncedLyricLine>,
    activeIndexState: State<Int>,
    isSyncedLyrics: Boolean,
    showRomanized: Boolean,
    showTranslation: Boolean,
    bypassRowAnimation: Boolean,
    interpolatedPosMsState: LongState,
    offsetMsProvider: () -> Long,
    activeWordBrush: Brush,
    activeContainerBaseColor: Color,
    primaryColor: Color,
    secondaryColor: Color,
    textPrimaryColor: Color,
    textMutedColor: Color,
    onWordSeekTargetMs: (Long) -> Unit,
    onLineSeekTargetMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
    showWordHighlight: Boolean = true
) {
    val lyricLineKeys = remember(parsedLines) {
        com.anuj.obsidian.ui.screens.buildUniqueHomeLazyKeys(parsedLines) { line ->
            "lyric_${line.timeSeconds}_${line.text.hashCode()}"
        }
    }
    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = parsedLines,
                key = { index, line ->
                    lyricLineKeys.getOrElse(index) { "lyric_${line.timeSeconds}_${line.text.hashCode()}" }
                },
                contentType = { _, _ -> "lyric_line" }
            ) { index, line ->
                val activeIndex = activeIndexState.value
                val isActive = isSyncedLyrics && index == activeIndex
                val isPassed = isSyncedLyrics && index < activeIndex
                // Clamp distance bucket to 0..3 so distant rows skip recomposition entirely
                val distanceBucket = if (!isSyncedLyrics || activeIndex < 0) {
                    0
                } else {
                    abs(index - activeIndex).coerceAtMost(3)
                }
                val nextLineTimeMs = if (index < parsedLines.size - 1) {
                    parsedLines[index + 1].syncedLine?.startMs
                        ?: (parsedLines[index + 1].timeSeconds * 1000f).toLong()
                } else {
                    (line.syncedLine?.endMs ?: ((line.timeSeconds + 5f) * 1000f).toLong())
                }

                val rememberedOnWordClick = remember(line.syncedLine, onWordSeekTargetMs) {
                    { wordIndex: Int ->
                        val syncedLine = line.syncedLine
                        if (syncedLine != null) {
                            SyncedLyricsParser.onWordTapToSeek(syncedLine, wordIndex) { targetMs ->
                                onWordSeekTargetMs(targetMs)
                            }
                        }
                    }
                }
                val rememberedOnLineClick = remember(syncedLines, index, onLineSeekTargetMs) {
                    {
                        SyncedLyricsParser.onLineTapToSeek(
                            lines = syncedLines,
                            lineIndex = index
                        ) { targetTimestampMs ->
                            onLineSeekTargetMs(targetTimestampMs)
                        }
                    }
                }

                LyricLineItem(
                    index = index,
                    line = line,
                    isActive = isActive,
                    isPassed = isPassed,
                    distanceBucket = distanceBucket,
                    isSyncedLyrics = isSyncedLyrics,
                    showRomanized = showRomanized,
                    showTranslation = showTranslation,
                    bypassRowAnimation = bypassRowAnimation,
                    nextLineTimeMs = nextLineTimeMs,
                    interpolatedPosMsState = interpolatedPosMsState,
                    offsetMsProvider = offsetMsProvider,
                    activeWordBrush = activeWordBrush,
                    activeContainerColor = activeContainerBaseColor,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    textPrimaryColor = textPrimaryColor,
                    textMutedColor = textMutedColor,
                    onWordClick = rememberedOnWordClick,
                    onLineClick = rememberedOnLineClick,
                    showWordHighlight = showWordHighlight
                )
            }
        }
    }
}

@Composable
fun SyncSpinButton(
    isFetchingOnline: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    if (isFetchingOnline) {
        val isReducedMotion by remember {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
                .map { it.isReducedMotion }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.isReducedMotion
        )
        val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
        val canSpin = !isReducedMotion &&
            !com.anuj.obsidian.ui.animation.LocalReducedMotion.current &&
            lifecycleState.isAtLeast(Lifecycle.State.STARTED)
        val rotationAngle = if (canSpin) {
            val infiniteTransition = rememberInfiniteTransition(label = "sync_spin")
            infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Continuous.SpinnerRotationSpec,
                label = "sync_angle"
            )
        } else {
            null
        }

        Surface(
            onClick = {},
            enabled = false,
            shape = ObsidianShapes.Dp18,
            color = appColors.secondary.copy(alpha = 0.14f),
            border = BorderStroke(0.75.dp, appColors.secondary.copy(alpha = 0.35f)),
            modifier = modifier
                .defaultMinSize(minHeight = 36.dp)
                .testTag("lyrics_online_fetch_btn")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = "Fetching online lyrics...",
                    tint = appColors.secondary,
                    modifier = Modifier
                        .size(15.dp)
                        .graphicsLayer { rotationZ = rotationAngle?.value ?: 0f }
                )
                Text(
                    text = "Syncing...",
                    color = appColors.secondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    } else {
        Surface(
            onClick = onClick,
            shape = ObsidianShapes.Dp18,
            color = appColors.secondary.copy(alpha = 0.12f),
            border = BorderStroke(0.75.dp, appColors.secondary.copy(alpha = 0.28f)),
            modifier = modifier
                .minimumInteractiveComponentSize()
                .defaultMinSize(minHeight = 36.dp)
                .testTag("lyrics_online_fetch_btn")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Language,
                    contentDescription = "Fetch Online Lyrics",
                    tint = appColors.secondary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Online Sync",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Pure GPU/draw-phase karaoke word reveal with zero recompositions and zero Brush allocations per frame.
 */
@Composable
private fun KaraokeSweepWord(
    token: SyncedWordToken,
    interpolatedPosMsState: LongState,
    offsetMsProvider: () -> Long,
    activeWordBrush: Brush,
    unplayedColor: Color,
    bypassAnimation: Boolean,
    onClick: () -> Unit
) {
    val wordDurationMs = (token.endMs - token.startMs).coerceAtLeast(80L).toFloat()
    val invWordDur = 1.0f / wordDurationMs
    val currentLocalStyle = LocalTextStyle.current
    // Same metrics for unplayed and highlighted text keeps every word perfectly aligned;
    // the karaoke emphasis comes from the sweep brush, not from a size jump or glow.
    val baseStyle = remember(currentLocalStyle, unplayedColor) {
        currentLocalStyle.copy(
            color = unplayedColor,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 28.sp
        )
    }
    val activeStyle = remember(currentLocalStyle, activeWordBrush) {
        currentLocalStyle.copy(
            brush = activeWordBrush,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 28.sp
        )
    }

    // Apple-style continuous sweep: no per-word bounce/scale, the highlight
    // simply wipes across the word as playback reaches it.
    Box(modifier = Modifier.clickable(onClick = onClick)) {
        Text(
            text = token.word,
            style = baseStyle
        )
        Text(
            text = token.word,
            style = activeStyle,
            modifier = Modifier.drawWithContent {
                val shiftedMs = interpolatedPosMsState.longValue + offsetMsProvider()
                val rawP = ((shiftedMs - token.startMs) * invWordDur).coerceIn(0f, 1f)
                if (rawP >= 0.999f) {
                    drawContent()
                } else if (rawP > 0.001f) {
                    val eased = rawP * rawP * (3f - 2f * rawP)
                    clipRect(right = size.width * eased) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
        )
    }
}

@Composable
private fun ActiveLyricProgressBar(
    lineStartMs: Long,
    nextLineStartMs: Long,
    activeFractionState: State<Float>,
    interpolatedPosMsState: LongState,
    offsetMsProvider: () -> Long,
    progressBrush: Brush
) {
    val lineDurationMs = (nextLineStartMs - lineStartMs).coerceAtLeast(400L).toFloat()
    val invLineDur = 1.0f / lineDurationMs

    Spacer(modifier = Modifier.height(6.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .graphicsLayer {
                shape = LyricProgressShape
                clip = true
                val activeF = activeFractionState.value
                if (activeF <= 0.01f) {
                    alpha = 0f
                    scaleX = 0f
                } else {
                    val shiftedMs = interpolatedPosMsState.longValue + offsetMsProvider()
                    val progress = ((shiftedMs - lineStartMs) * invLineDur).coerceIn(0f, 1f)
                    scaleX = progress
                    alpha = if (progress > 0f) activeF else 0f
                }
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .background(progressBrush)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricLineItem(
    index: Int,
    line: LyricLine,
    isActive: Boolean,
    isPassed: Boolean,
    distanceBucket: Int,
    isSyncedLyrics: Boolean,
    showRomanized: Boolean,
    showTranslation: Boolean,
    bypassRowAnimation: Boolean,
    nextLineTimeMs: Long,
    interpolatedPosMsState: LongState,
    offsetMsProvider: () -> Long,
    activeWordBrush: Brush,
    activeContainerColor: Color,
    primaryColor: Color,
    secondaryColor: Color,
    textPrimaryColor: Color,
    textMutedColor: Color,
    onWordClick: (Int) -> Unit,
    onLineClick: () -> Unit,
    modifier: Modifier = Modifier,
    showWordHighlight: Boolean = true
) {
    val targetActiveFraction = if (isActive) 1f else 0f
    // Normal reading presentation: near-uniform size/opacity so distant lines
    // stay comfortably readable instead of shrinking into the background.
    val targetScale = when {
        !isSyncedLyrics -> 0.98f
        isActive -> 1.0f
        distanceBucket == 1 -> 0.98f
        distanceBucket == 2 -> 0.96f
        else -> 0.94f
    }
    // Apple Music-style dimming: upcoming lines stay lighter grey, already-sung
    // lines fade further back, current line is full white.
    val targetAlpha = when {
        !isSyncedLyrics -> 0.92f
        isActive -> 1.0f
        distanceBucket == 1 -> if (isPassed) 0.50f else 0.68f
        distanceBucket == 2 -> if (isPassed) 0.42f else 0.55f
        else -> if (isPassed) 0.38f else 0.48f
    }

    val activeFractionState = if (bypassRowAnimation) {
        remember(targetActiveFraction) { androidx.compose.runtime.mutableFloatStateOf(targetActiveFraction) }
    } else {
        animateFloatAsState(
            targetValue = targetActiveFraction,
            animationSpec = LYRIC_ROW_SPRING,
            label = "lyric_active_fraction"
        )
    }
    val itemScaleState = if (bypassRowAnimation) {
        remember(targetScale) { androidx.compose.runtime.mutableFloatStateOf(targetScale) }
    } else {
        animateFloatAsState(
            targetValue = targetScale,
            animationSpec = LYRIC_FOCUS_SPRING,
            label = "lyric_scale"
        )
    }
    val itemAlphaState = if (bypassRowAnimation) {
        remember(targetAlpha) { androidx.compose.runtime.mutableFloatStateOf(targetAlpha) }
    } else {
        animateFloatAsState(
            targetValue = targetAlpha,
            animationSpec = LYRIC_FOCUS_SPRING,
            label = "lyric_alpha"
        )
    }

    val unplayedWordColor = remember(textMutedColor) { textMutedColor.copy(alpha = 0.72f) }
    val inactiveTextColor = if (!isSyncedLyrics) textPrimaryColor else textMutedColor
    val lineStartMs = line.syncedLine?.startMs ?: (line.timeSeconds * 1000f).toLong().coerceAtLeast(0L)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = LyricLineCardShape
                clip = true
                val s = itemScaleState.value
                scaleX = s
                scaleY = s
                alpha = itemAlphaState.value.coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .clickable(enabled = line.timeSeconds >= 0f, onClick = onLineClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("lyric_line_$index")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val wordTokens = line.syncedLine?.words.orEmpty()
            if (isSyncedLyrics && showWordHighlight && wordTokens.isNotEmpty() && isActive) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    wordTokens.forEachIndexed { wIdx, token ->
                        val wordClick = remember(wIdx, onWordClick) { { onWordClick(wIdx) } }
                        KaraokeSweepWord(
                            token = token,
                            interpolatedPosMsState = interpolatedPosMsState,
                            offsetMsProvider = offsetMsProvider,
                            activeWordBrush = activeWordBrush,
                            unplayedColor = unplayedWordColor,
                            bypassAnimation = bypassRowAnimation,
                            onClick = wordClick
                        )
                    }
                }
            } else {
                // Plain active lines get a whole-line sweep (same continuous
                // highlight as word-timed lines); with highlight off they are
                // simply white, like Apple Music lines without word timings.
                val lineSweepActive = isActive && isSyncedLyrics && showWordHighlight
                Box {
                    Text(
                        text = line.text,
                        color = if (isActive && !lineSweepActive) Color.White else inactiveTextColor,
                        fontSize = 20.sp,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        lineHeight = 28.sp
                    )
                    if (lineSweepActive) {
                        Text(
                            text = line.text,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 28.sp,
                            modifier = Modifier.drawWithContent {
                                val shiftedMs = interpolatedPosMsState.longValue + offsetMsProvider()
                                val lineDurationMs = (nextLineTimeMs - lineStartMs).coerceAtLeast(400L).toFloat()
                                val rawP = (((shiftedMs - lineStartMs).toFloat() / lineDurationMs).coerceIn(0f, 1f))
                                if (rawP >= 0.999f) {
                                    drawContent()
                                } else if (rawP > 0.001f) {
                                    val eased = rawP * rawP * (3f - 2f * rawP)
                                    clipRect(right = size.width * eased) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                            }
                        )
                    }
                }
            }

            if (showRomanized && line.romanized.isNotBlank()) {
                val romanizedActiveColor = remember(primaryColor) { primaryColor.copy(alpha = 0.88f) }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = line.romanized,
                    color = if (isActive) romanizedActiveColor else unplayedWordColor,
                    fontSize = 13.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                    lineHeight = 18.sp
                )
            }

            if (showTranslation && line.translation.isNotBlank()) {
                val translationInactiveColor = remember(textMutedColor) { textMutedColor.copy(alpha = 0.76f) }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = line.translation,
                    color = if (isActive) secondaryColor else translationInactiveColor,
                    fontSize = 14.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                    lineHeight = 20.sp
                )
            }

            if (isSyncedLyrics) {
                ActiveLyricProgressBar(
                    lineStartMs = lineStartMs,
                    nextLineStartMs = nextLineTimeMs,
                    activeFractionState = activeFractionState,
                    interpolatedPosMsState = interpolatedPosMsState,
                    offsetMsProvider = offsetMsProvider,
                    progressBrush = activeWordBrush
                )
            }
        }
    }
}
