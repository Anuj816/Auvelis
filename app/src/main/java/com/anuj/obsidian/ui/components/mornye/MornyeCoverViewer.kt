package com.anuj.obsidian.ui.components.mornye

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography

/**
 * Mornye full-screen cover viewer: pinch, double tap or mouse wheel zoom the
 * artwork, a drag pans it while zoomed, and the glass actions save or share
 * the picture. Ported from Mornye's CoverViewer.
 *
 * shortcut: zoom snaps instead of animating, and drag-down-to-close is left
 * to the close button. Upgrade when the viewer is wired to the carousel.
 */
@Composable
fun MornyeCoverViewer(
    artworkModel: Any?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    onSave: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.96f))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(1f, 5f)
                    scale = next
                    offset = if (next <= 1f) {
                        Offset.Zero
                    } else {
                        val maxX = (next - 1f) * size.width / 2f
                        val maxY = (next - 1f) * size.height / 2f
                        Offset(
                            (offset.x + pan.x).coerceIn(-maxX, maxX),
                            (offset.y + pan.y).coerceIn(-maxY, maxY)
                        )
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = artworkModel,
            contentDescription = title?.let { "Cover: $it" } ?: "Cover",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )

        // Close, top right.
        MornyeGlass(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp)
                .size(44.dp),
            level = MornyeGlassLevel.Chrome,
            shape = CircleShape,
            onClick = onDismiss
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Close cover",
                tint = tokens.textPrimary,
                modifier = Modifier.align(Alignment.Center).size(20.dp)
            )
        }

        if (title != null) {
            Text(
                text = title,
                style = MornyeTypography.rowTitle,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 20.dp, top = 26.dp)
            )
        }

        if (onSave != null || onShare != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onSave != null) {
                    MornyeActionPillButton(
                        text = "Save",
                        icon = Icons.Default.Download,
                        onClick = onSave
                    )
                }
                if (onShare != null) {
                    MornyeActionPillButton(
                        text = "Share",
                        icon = Icons.Default.Share,
                        onClick = onShare
                    )
                }
            }
        }
    }
}
