package com.anuj.obsidian.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.screens.formatQueueDuration
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

private val BatchActionIconShape = ObsidianShapes.Dp10
private val BatchActionRowShape = ObsidianShapes.Dp14
private val BatchArtShape = ObsidianShapes.Dp12

/**
 * Explicit action chooser for a multi-track library selection. The compact dock keeps the
 * most common actions visible; this sheet holds the rest so nothing is hidden behind an
 * undiscoverable long-press.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryBatchActionsSheet(
    tracks: List<DownloadedTrack>,
    onDismiss: () -> Unit,
    onPlayNow: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onFavorite: () -> Unit,
    onUnfavorite: () -> Unit,
    onShare: () -> Unit,
    onRemoveFromLibrary: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val haptic = LocalHapticFeedback.current
    var confirmRemove by remember { mutableStateOf(false) }
    val selectedCount = tracks.size
    val enabled = selectedCount > 0
    val totalDurationSec = remember(tracks) { tracks.sumOf { it.durationSeconds } }
    val anyFavorite = remember(tracks) { tracks.any { it.isFavorite } }
    val allFavorite = remember(tracks) { tracks.isNotEmpty() && tracks.all { it.isFavorite } }

    fun withHaptic(action: () -> Unit) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        contentColor = appColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionArtCollage(tracks = tracks)
                Spacer(modifier = Modifier.width(DesignTokens.Spacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SELECTED TRACKS",
                        color = appColors.primary,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Text(
                        text = "$selectedCount ${if (selectedCount == 1) "track" else "tracks"}",
                        color = appColors.textPrimary,
                        fontSize = DesignTokens.Type.display,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (totalDurationSec > 0) {
                            "${formatQueueDuration(totalDurationSec)} of music ready"
                        } else {
                            "Choose what to do with them"
                        },
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            SectionLabel("PLAYBACK", topPadding = DesignTokens.Spacing.lg)
            BatchActionRow(
                Icons.Default.PlayArrow, "Play now", "Start playback with all selected tracks",
                enabled, { withHaptic(onPlayNow) }
            )
            BatchActionRow(
                Icons.AutoMirrored.Filled.PlaylistPlay, "Play next", "Insert right after the current track",
                enabled, { withHaptic(onPlayNext) }
            )
            BatchActionRow(
                Icons.AutoMirrored.Filled.QueueMusic, "Add to queue", "Append to the end of the current queue",
                enabled, { withHaptic(onAddToQueue) }
            )

            SectionLabel("ORGANIZE", topPadding = DesignTokens.Spacing.md)
            BatchActionRow(
                Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist", "Save these tracks to a playlist",
                enabled, { withHaptic(onAddToPlaylist) }
            )
            if (!allFavorite) {
                BatchActionRow(
                    Icons.Default.Favorite, "Add to favorites", "Mark all selected tracks as favorites",
                    enabled, { withHaptic(onFavorite) }
                )
            }
            if (anyFavorite) {
                BatchActionRow(
                    Icons.Default.FavoriteBorder, "Remove from favorites", "Unmark all selected tracks",
                    enabled, { withHaptic(onUnfavorite) }
                )
            }
            BatchActionRow(
                Icons.Default.Share, "Share", "Share tracks with another app",
                enabled, { withHaptic(onShare) }
            )

            SectionLabel("MANAGE", topPadding = DesignTokens.Spacing.md)
            BatchActionRow(
                Icons.Default.DeleteOutline,
                "Remove from library",
                "Hides the entries; audio files stay on your device",
                enabled,
                { withHaptic { confirmRemove = true } },
                danger = true
            )
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove from library?") },
            text = {
                Text(
                    "This removes $selectedCount ${if (selectedCount == 1) "track" else "tracks"} from your library. " +
                        "The audio files are not deleted from storage."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; onRemoveFromLibrary() }) {
                    Text("Remove", color = appColors.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text("Keep", color = appColors.textSecondary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        )
    }
}

@Composable
private fun SectionLabel(text: String, topPadding: androidx.compose.ui.unit.Dp) {
    Text(
        text = text,
        color = ObsidianTheme.colors.textMuted,
        fontSize = DesignTokens.Type.micro,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(top = topPadding, bottom = DesignTokens.Spacing.xs)
    )
}

/** Overlapping album-art stack so the user can see what they are about to act on. */
@Composable
private fun SelectionArtCollage(tracks: List<DownloadedTrack>) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val shown = tracks.take(3)
    val step = 30.dp
    val slotCount = shown.size + if (tracks.size > shown.size) 1 else 0
    if (slotCount == 0) return
    Box(
        modifier = Modifier
            .width(48.dp + step * (slotCount - 1).toFloat())
            .height(48.dp)
    ) {
        shown.forEachIndexed { index, track ->
            Box(
                modifier = Modifier
                    .padding(start = step * index.toFloat())
                    .size(48.dp)
                    .clip(BatchArtShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong), BatchArtShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = appColors.textMuted,
                    modifier = Modifier.size(18.dp)
                )
                val artModel = remember(track.id, track.albumArtUrl, track.localFilePath, context) {
                    ImageRequest.Builder(context)
                        .data(track)
                        .memoryCacheKey(
                            "thumb_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
                        )
                        .size(128)
                        .precision(Precision.INEXACT)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = artModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (tracks.size > shown.size) {
            Box(
                modifier = Modifier
                    .padding(start = step * shown.size.toFloat())
                    .size(48.dp)
                    .clip(BatchArtShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong), BatchArtShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+${tracks.size - shown.size}",
                    color = appColors.primary,
                    fontSize = DesignTokens.Type.caption,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun BatchActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false
) {
    val appColors = ObsidianTheme.colors
    val accent = appColors.primary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Spacing.xs)
            .clip(BatchActionRowShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), BatchActionRowShape)
            .pressSpring(scaleDown = 0.97f, shape = BatchActionRowShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(
                    if (enabled) accent.copy(alpha = if (danger) 0.18f else 0.12f)
                    else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    BatchActionIconShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) accent else appColors.textMuted.copy(alpha = 0.45f),
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (danger && enabled) accent else if (enabled) appColors.textPrimary else appColors.textMuted.copy(alpha = 0.5f),
                fontSize = DesignTokens.Type.headline,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = if (enabled) appColors.textSecondary else appColors.textMuted.copy(alpha = 0.4f),
                fontSize = DesignTokens.Type.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
