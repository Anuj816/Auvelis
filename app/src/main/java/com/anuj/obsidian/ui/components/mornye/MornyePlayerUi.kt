package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeMotion
import com.anuj.obsidian.ui.theme.MornyeTypography
import com.anuj.obsidian.ui.theme.computeContrastOnColor

/**
 * Mornye mini player: glass bar with 38dp artwork, title/artist, transport
 * buttons and a 2dp progress line. Ported from Mornye's mini_player.
 */
@Composable
fun MornyeMiniPlayer(
    title: String,
    artist: String,
    artworkModel: Any?,
    isPlaying: Boolean,
    progress: Float,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalMornyeTokens.current
    MornyeGlass(
        modifier = modifier.fillMaxWidth(),
        level = MornyeGlassLevel.Navigation,
        shape = MornyeSquircleShape(32.dp),
        onClick = onClick
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MornyeSquircleArtwork(
                    model = artworkModel,
                    radius = tokens.radiusThumb,
                    modifier = Modifier.size(tokens.coverMini)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MornyeTypography.rowTitle,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = artist,
                        style = MornyeTypography.rowSubtitle,
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                PlayerIconButton(
                    icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    label = if (isPlaying) "Pause" else "Play",
                    onClick = onPlayPause
                )
                PlayerIconButton(Icons.Default.SkipNext, "Next", onNext)
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(tokens.glassSurfaceMedium)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .height(2.dp)
                        .background(tokens.accent)
                )
            }
        }
    }
}

/**
 * Mornye now-playing layout: hero artwork, title/artist, next-song artwork
 * preview, scrubber and transport row with a solid accent play button.
 * Layout ported from Mornye's player views; playback stays Auvelis's engine
 * through the callbacks.
 */
@Composable
fun MornyeNowPlaying(
    title: String,
    artist: String,
    artworkModel: Any?,
    isPlaying: Boolean,
    progress: Float,
    durationSeconds: Int,
    onSeek: (Float, Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
    nextTitle: String? = null,
    nextArtist: String? = null,
    nextArtworkModel: Any? = null,
    nextLabel: String = "Next",
    onOpenQueue: (() -> Unit)? = null,
    onShuffle: (() -> Unit)? = null,
    onRepeat: (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MornyeSquircleArtwork(
            model = artworkModel,
            radius = tokens.radiusCover,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
        )
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MornyeTypography.playerTrackTitle,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = artist,
                    style = MornyeTypography.playerArtistTitle,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onOpenQueue != null) {
                PlayerIconButton(Icons.Default.QueueMusic, "Queue", onOpenQueue)
            }
        }
        if (nextTitle != null) {
            Spacer(Modifier.height(12.dp))
            MornyeGlass(
                modifier = Modifier.fillMaxWidth(),
                level = MornyeGlassLevel.Navigation,
                shape = CircleShape
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MornyeSquircleArtwork(
                        model = nextArtworkModel,
                        radius = 6.dp,
                        modifier = Modifier.size(32.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = nextLabel.uppercase(),
                            style = MornyeTypography.tabularBadge,
                            color = tokens.textTertiary
                        )
                        Text(
                            text = if (nextArtist.isNullOrBlank()) nextTitle else "$nextTitle · $nextArtist",
                            style = MornyeTypography.rowSubtitle,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    PlayerIconButton(Icons.Default.SkipNext, "Skip to next", onNext, size = 32.dp, iconSize = 18.dp)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        MornyeScrubberBar(
            progress = progress,
            durationSeconds = durationSeconds,
            onSeek = onSeek,
            activeColor = tokens.accent
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onShuffle != null) PlayerIconButton(Icons.Default.Shuffle, "Shuffle", onShuffle)
            PlayerIconButton(Icons.Default.SkipPrevious, "Previous", onPrevious)
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(tokens.accent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onPlayPause
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = computeContrastOnColor(tokens.accent),
                    modifier = Modifier.size(30.dp)
                )
            }
            PlayerIconButton(Icons.Default.SkipNext, "Next", onNext)
            if (onRepeat != null) PlayerIconButton(Icons.Default.Repeat, "Repeat", onRepeat)
        }
    }
}

@Composable
private fun PlayerIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    size: Dp = 40.dp,
    iconSize: Dp = 24.dp,
    tint: Color? = null
) {
    val tokens = LocalMornyeTokens.current
    Box(
        modifier = Modifier
            .size(size)
            .pressSpring(scaleDown = 0.9f, shape = CircleShape)
            .clip(CircleShape)
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint ?: tokens.textPrimary,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Fades and lifts a composable out of the way while a list scrolls down, and
 * brings it back when scrolling up or returning to the top.
 * Mornye hides player controls the same way.
 */
@Composable
fun Modifier.mornyeHideOnScroll(
    listState: LazyListState,
    hideOffset: Dp = 16.dp
): Modifier {
    val density = LocalDensity.current
    var hidden by remember(listState) { mutableStateOf(false) }
    var lastPosition by remember(listState) { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull()
            if (info == null) 0 else info.index * 100_000 + info.offset
        }.collect { position ->
            val delta = position - lastPosition
            lastPosition = position
            when {
                delta > 8 -> hidden = true
                delta < -8 -> hidden = false
                position == 0 -> hidden = false
            }
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (hidden) 0f else 1f,
        animationSpec = tween(MornyeMotion.fastMs),
        label = "mornyeScrollHide"
    )
    val offsetPx = with(density) { hideOffset.toPx() }
    return this.graphicsLayer {
        this.alpha = alpha
        translationY = (1f - alpha) * -offsetPx
    }
}
