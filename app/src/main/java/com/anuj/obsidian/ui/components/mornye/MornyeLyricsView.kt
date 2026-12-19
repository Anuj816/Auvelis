package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeMotion
import com.anuj.obsidian.ui.theme.MornyeTypography

/** One lyric line: text plus when it starts, background lines are annotations. */
data class MornyeLyricLine(
    val text: String,
    val startMs: Long,
    val background: Boolean = false
)

/** Index of the line playing at [positionMs], or -1 before the first line. */
fun activeLyricIndex(lines: List<MornyeLyricLine>, positionMs: Long): Int {
    var active = -1
    for (i in lines.indices) {
        if (lines[i].startMs <= positionMs) active = i else break
    }
    return active
}

/**
 * Mornye lyrics view: the active line is large and fully lit, the surrounding
 * lines fade out with distance, background lines stay small and quiet, and the
 * list keeps the active line centered. Tapping a line seeks to it.
 * Ported from Mornye's player_lyrics presentation.
 */
@Composable
fun MornyeLyricsView(
    lines: List<MornyeLyricLine>,
    positionMs: Long,
    modifier: Modifier = Modifier,
    onSeekToLine: ((MornyeLyricLine) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState()
) {
    val tokens = LocalMornyeTokens.current
    val active = remember(lines, positionMs) { activeLyricIndex(lines, positionMs) }
    LaunchedEffect(active) {
        if (active >= 0 && lines.isNotEmpty()) {
            listState.animateScrollToItem(active.coerceIn(0, lines.lastIndex))
        }
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(vertical = 120.dp, horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
            val isActive = index == active
            val distance = if (active < 0) 1f else (index - active).let { if (it < 0) -it else it }
            val settled = if (isActive) 1f else (1f - (distance * 0.22f)).coerceIn(0.18f, 0.62f)
            val lit by animateFloatAsState(
                targetValue = settled,
                animationSpec = tween(MornyeMotion.mediumMs),
                label = "lyricLit$index"
            )
            val scale by animateFloatAsState(
                targetValue = if (isActive) 1f else 0.94f,
                animationSpec = tween(MornyeMotion.mediumMs),
                label = "lyricScale$index"
            )
            val base = when {
                line.background -> MornyeTypography.rowSubtitle.copy(
                    fontSize = 13.sp,
                    fontStyle = FontStyle.Italic
                )
                isActive -> MornyeTypography.sectionHeader.copy(
                    fontSize = 20.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold
                )
                else -> MornyeTypography.rowTitle.copy(fontSize = 16.sp, lineHeight = 22.sp)
            }
            Text(
                text = line.text,
                style = base,
                color = if (isActive) tokens.textPrimary else tokens.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = lit * if (line.background) 0.6f else 1f
                        scaleX = scale
                        scaleY = scale
                    }
                    .then(
                        if (onSeekToLine != null) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSeekToLine(line) }
                        } else Modifier
                    )
                    .padding(vertical = 2.dp)
            )
        }
    }
}
