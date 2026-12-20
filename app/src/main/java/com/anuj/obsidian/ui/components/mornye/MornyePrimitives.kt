package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeMotion
import com.anuj.obsidian.ui.theme.MornyeTypography
import kotlin.math.abs

/** Formats seconds as tabular `m:ss` for scrubber timestamps. */
internal fun mornyeFormatTime(seconds: Float): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** `FLAC • 24-BIT / 96 KHZ • LOSSLESS` style label from a track's stored metadata. */
fun mornyeQualityLabel(track: DownloadedTrack, routeLabel: String? = null): String {
    if (!routeLabel.isNullOrBlank()) return routeLabel.uppercase()
    val parts = mutableListOf<String>()
    if (track.format.isNotBlank()) parts += track.format.uppercase()
    val depthPart = track.bitDepth.takeIf { it.isNotBlank() } ?: "${track.bitrateKbps} KBPS"
    val ratePart = track.sampleRate.takeIf { it.isNotBlank() }
    parts += listOfNotNull(
        if (ratePart != null) "${depthPart.uppercase()} / ${ratePart.uppercase()}" else depthPart.uppercase()
    )
    if (track.genre.isNotBlank()) parts += track.genre.uppercase()
    return parts.joinToString(" • ")
}

/**
 * Frosted glass surface: translucent fill + 0.5dp top-lit hairline border.
 * (Real background blur is skipped; the translucent fill over the ambient
 * backdrop reads as frosted glass at a fraction of the GPU cost.)
 */
@Composable
fun MornyeGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    color: Color = LocalMornyeTokens.current.glassSurfaceMedium,
    borderColor: Color? = null,
    onClick: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val tokens = LocalMornyeTokens.current
    val hairline = remember(tokens.glassHairlineTop, tokens.glassHairlineBottom, borderColor) {
        if (borderColor != null) {
            Brush.linearGradient(listOf(borderColor, borderColor))
        } else {
            Brush.verticalGradient(listOf(tokens.glassHairlineTop, tokens.glassHairlineBottom))
        }
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(color)
            .border(0.5.dp, hairline, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = contentAlignment,
        content = content
    )
}

/** Apple Music-style collapsing header: large title crossfades into a pinned frosted bar. */
@Composable
fun MornyeCollapsingHeader(
    title: String,
    modifier: Modifier = Modifier,
    collapsedFraction: Float = 0f,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val tokens = LocalMornyeTokens.current
    val fraction = collapsedFraction.coerceIn(0f, 1f)
    val barHeight = (52.dp + 44.dp * (1f - fraction))
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(tokens.canvasBase.copy(alpha = 0.72f + fraction * 0.28f))
            .statusBarsPadding()
            .height(barHeight)
    ) {
        if (fraction < 0.98f) {
            Text(
                text = title,
                style = MornyeTypography.largeScreenTitle.copy(color = tokens.textPrimary),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 20.dp, bottom = 10.dp)
            )
        }
        if (fraction > 0.02f) {
            Text(
                text = title,
                style = MornyeTypography.collapsedBarTitle.copy(color = tokens.textPrimary),
                modifier = Modifier.align(Alignment.Center)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(tokens.dividerHairline)
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions
        )
    }
}

/** [MornyeCollapsingHeader] driven by a [LazyListState] (collapses over ~48dp of scroll). */
@Composable
fun MornyeCollapsingHeader(
    title: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val collapsedFraction by remember(listState) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 140f).coerceIn(0f, 1f)
        }
    }
    MornyeCollapsingHeader(title = title, modifier = modifier, collapsedFraction = collapsedFraction, actions = actions)
}

/**
 * Thumb-less Mornye scrubber: 4dp resting track (no thumb), expands to 10dp while
 * dragging with haptic ticks and tabular elapsed/-remaining timestamps.
 */
@Composable
fun MornyeScrubberBar(
    progress: Float,
    durationSeconds: Int,
    onSeek: (Float, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = LocalMornyeTokens.current.textPrimary
) {
    val tokens = LocalMornyeTokens.current
    val haptics = LocalHapticFeedback.current
    val latestDuration by rememberUpdatedState(durationSeconds)
    val latestOnSeek by rememberUpdatedState(onSeek)
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    var lastHapticFraction by remember { mutableStateOf(0f) }
    val active = scrubFraction != null
    val displayFraction = (scrubFraction ?: progress).coerceIn(0f, 1f)
    val trackHeight by animateDpAsState(
        targetValue = if (active) 10.dp else 4.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = MornyeMotion.ButtonTapDamping,
            stiffness = MornyeMotion.ButtonTapStiffness
        ),
        label = "mornye_scrubber_height"
    )
    val duration = durationSeconds.coerceAtLeast(1)

    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .semantics { contentDescription = "Seek" }
                .pointerInput(duration) {
                    fun seekAt(x: Float) {
                        val w = size.width.toFloat()
                        if (w <= 0f) return
                        val frac = (x / w).coerceIn(0f, 1f)
                        scrubFraction = frac
                        if (abs(frac - lastHapticFraction) > 0.01f) {
                            lastHapticFraction = frac
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        latestOnSeek(frac * latestDuration.coerceAtLeast(1), true)
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> seekAt(offset.x) },
                        onDragEnd = {
                            val frac = scrubFraction ?: 0f
                            scrubFraction = null
                            latestOnSeek(frac * latestDuration.coerceAtLeast(1), false)
                        },
                        onDragCancel = { scrubFraction = null },
                        onHorizontalDrag = { change, _ -> seekAt(change.position.x) }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val h = size.height
                val w = size.width
                val trackTop = (h - trackHeight.toPx()) / 2f
                val radius = trackHeight.toPx() / 2f
                drawRoundRect(
                    color = tokens.textPrimary.copy(alpha = 0.22f),
                    topLeft = Offset(0f, trackTop),
                    size = Size(w, trackHeight.toPx()),
                    cornerRadius = CornerRadius(radius, radius)
                )
                drawRoundRect(
                    color = activeColor.copy(alpha = if (active) 1f else 0.88f),
                    topLeft = Offset(0f, trackTop),
                    size = Size(w * displayFraction, trackHeight.toPx()),
                    cornerRadius = CornerRadius(radius, radius)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = mornyeFormatTime(displayFraction * duration),
                style = MornyeTypography.tabularDuration.copy(color = tokens.textSecondary, fontSize = 11.sp)
            )
            Text(
                text = "-" + mornyeFormatTime((1f - displayFraction) * duration),
                style = MornyeTypography.tabularDuration.copy(color = tokens.textSecondary, fontSize = 11.sp)
            )
        }
    }
}

/** Squircle artwork with hairline inner border, crossfade, and music-note fallback. */
@Composable
fun MornyeSquircleArtwork(
    model: Any?,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    contentDescription: String? = null
) {
    val tokens = LocalMornyeTokens.current
    val shape = remember(radius) { RoundedCornerShape(radius) }
    val context = LocalContext.current
    var failed by remember(model) { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clip(shape)
            .background(tokens.glassSurfaceLow)
            .border(0.5.dp, tokens.textPrimary.copy(alpha = 0.12f), shape),
        contentAlignment = Alignment.Center
    ) {
        if (model != null && !failed) {
            val request = remember(model, context) {
                ImageRequest.Builder(context).data(model).crossfade(300).build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize()
            )
        }
        if (model == null || failed) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = tokens.textTertiary,
                modifier = Modifier.size(if (radius >= 20.dp) 56.dp else 24.dp)
            )
        }
    }
}

/** Capsule audio-quality pill (e.g. `FLAC • 24-BIT / 96 KHZ • LOSSLESS`). */
@Composable
fun MornyeAudioQualityPill(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(tokens.glassSurfaceMedium)
            .border(0.5.dp, tokens.glassHairlineTop, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MornyeTypography.tabularBadge.copy(color = tokens.textPrimary)
        )
    }
}

enum class MornyePillStyle { PrimarySolid, SecondaryGlass }

/** Stadium action pill for Play/Shuffle style header actions. */
@Composable
fun MornyeActionPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: MornyePillStyle = MornyePillStyle.SecondaryGlass,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    val tokens = LocalMornyeTokens.current
    val isPrimary = style == MornyePillStyle.PrimarySolid
    val bg = if (isPrimary) Color.White else tokens.glassSurfaceMedium
    val fg = if (isPrimary) Color.Black else tokens.textPrimary
    Row(
        modifier = modifier
            .then(if (enabled) Modifier else Modifier.graphicsLayer { alpha = 0.4f })
            .clip(CircleShape)
            .background(bg)
            .then(if (!isPrimary) Modifier.border(0.5.dp, tokens.glassHairlineTop, CircleShape) else Modifier)
            .pressSpring(scaleDown = MornyeMotion.pressScale, shape = CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .height(46.dp)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.size(8.dp))
        }
        Text(
            text = text,
            style = MornyeTypography.rowTitle.copy(color = fg, fontSize = 15.sp)
        )
    }
}
