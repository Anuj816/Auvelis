package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.MadeByAnujPill
import com.anuj.obsidian.ui.components.ObsidianSwitch
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val QUEUE_MIX_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
}

@Composable
internal fun QueueImportPlaylistDialog(
    context: Context,
    appColors: AppThemePalette,
    viewModel: ObsidianViewModel,
    onDismiss: () -> Unit
) {
    var playlistUrlInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                Text("Play Whole Playlist", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Paste any playlist URL to stream all tracks seamlessly.",
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body
                )
                OutlinedTextField(
                    value = playlistUrlInput,
                    onValueChange = { playlistUrlInput = it },
                    placeholder = { Text("https://...", fontSize = DesignTokens.Type.caption, color = appColors.textMuted) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val clip = runCatching {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    if (clipboard?.hasPrimaryClip() == true && (clipboard.primaryClip?.itemCount ?: 0) > 0) {
                                        clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                                    } else null
                                }.getOrNull()
                                if (!clip.isNullOrBlank()) playlistUrlInput = clip.trim()
                            }
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste", tint = appColors.primary, modifier = Modifier.size(18.dp))
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.sm)) {
                Button(
                    onClick = {
                        if (playlistUrlInput.isNotBlank()) {
                            viewModel.importAndPlayPlaylistUrl(playlistUrlInput.trim(), shuffle = true)
                            onDismiss()
                        }
                    },
                    enabled = playlistUrlInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        contentColor = appColors.primary
                    )
                ) {
                    Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Shuffle", fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = {
                        if (playlistUrlInput.isNotBlank()) {
                            viewModel.importAndPlayPlaylistUrl(playlistUrlInput.trim(), shuffle = false)
                            onDismiss()
                        }
                    },
                    enabled = playlistUrlInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    )
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Play All", fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        shape = ObsidianShapes.Dp18
    )
}

@Composable
internal fun QueueSaveAsPlaylistDialog(
    appColors: AppThemePalette,
    currentTrack: DownloadedTrack?,
    queueTracks: List<QueueEntry>,
    upcomingTracks: List<QueueEntry>,
    viewModel: ObsidianViewModel,
    onDismiss: () -> Unit
) {
    val defaultName = remember {
        val fmt = QUEUE_MIX_DATE_FORMAT.get()
            ?: SimpleDateFormat("MMM d", Locale.getDefault())
        "Queue Mix • ${fmt.format(Date())}"
    }
    var playlistNameInput by remember { mutableStateOf(defaultName) }
    var includeUpcoming by remember { mutableStateOf(true) }
    val queueOnlyCount = queueTracks.size + if (currentTrack != null) 1 else 0
    val allSessionCount = queueOnlyCount + upcomingTracks.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                Text("Save Queue as Playlist", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)) {
                Text(
                    text = "Save your current listening session as a permanent playlist.",
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body
                )
                OutlinedTextField(
                    value = playlistNameInput,
                    onValueChange = { playlistNameInput = it },
                    label = { Text("Playlist Name", fontSize = DesignTokens.Type.caption) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                if (upcomingTracks.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ObsidianShapes.Dp12)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                            .clickable { includeUpcoming = !includeUpcoming }
                            .padding(horizontal = DesignTokens.Spacing.md, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Include Upcoming Tracks",
                                color = appColors.textPrimary,
                                fontSize = DesignTokens.Type.body,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (includeUpcoming) "$allSessionCount tracks total" else "$queueOnlyCount queued tracks only",
                                color = appColors.textMuted,
                                fontSize = 11.sp
                            )
                        }
                        ObsidianSwitch(
                            checked = includeUpcoming,
                            onCheckedChange = { includeUpcoming = it },
                            activeColor = appColors.primary
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (playlistNameInput.isNotBlank()) {
                        viewModel.saveCurrentQueueAsPlaylist(playlistNameInput.trim(), includeUpcoming)
                        onDismiss()
                    }
                },
                enabled = playlistNameInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = appColors.onPrimary
                )
            ) {
                Text("Save Playlist", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        shape = ObsidianShapes.Dp18
    )
}

@Composable
internal fun QueueEmptyStateView(
    appColors: AppThemePalette,
    viewModel: ObsidianViewModel,
    onAddSongsClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(44.dp)
                )
            }

            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xl))

            Text(
                text = "Your Queue is Empty",
                color = appColors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(DesignTokens.Spacing.sm))

            Text(
                text = "Add songs to your queue or play a track from your library to start listening.",
                color = appColors.textSecondary,
                fontSize = DesignTokens.Type.body,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxl))

            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)) {
                Button(
                    onClick = onAddSongsClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier.pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp12)
                ) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Songs", fontWeight = FontWeight.SemiBold)
                }

                val libraryTracks by viewModel.tracks.collectAsStateWithLifecycle()
                if (libraryTracks.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            val first = libraryTracks.firstOrNull()
                            if (first != null) {
                                viewModel.playTrackFromList(first, libraryTracks)
                            }
                        },
                        shape = ObsidianShapes.Dp12,
                        modifier = Modifier.pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp12)
                    ) {
                        Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Play Library", color = appColors.textPrimary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            MadeByAnujPill(
                compact = true,
                accentColor = appColors.primary
            )
        }
    }
}

@Composable
internal fun androidx.compose.foundation.layout.BoxScope.QueueUndoBannerAndJumpFabHost(
    queueUndoBanner: com.anuj.obsidian.ui.player.QueueUndoSnapshot?,
    showJumpToTopButton: Boolean,
    hasCurrentTrack: Boolean,
    appColors: AppThemePalette,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    onJumpToTop: () -> Unit
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    androidx.compose.animation.AnimatedVisibility(
        visible = queueUndoBanner != null,
        enter = androidx.compose.animation.fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) +
            androidx.compose.animation.slideInVertically(animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringExpressiveIntOffset) { it / 2 },
        exit = androidx.compose.animation.fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) +
            androidx.compose.animation.slideOutVertically(animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 16.dp, end = if (showJumpToTopButton) 78.dp else 16.dp, bottom = 104.dp)
    ) {
        val activeUndo = queueUndoBanner
        Surface(
            shape = ObsidianShapes.Dp20,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            tonalElevation = 0.dp,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("queue_undo_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Default.Restore,
                    contentDescription = null,
                    tint = appColors.primaryLight,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                Text(
                    text = activeUndo?.actionLabel.orEmpty(),
                    color = appColors.textPrimary,
                    fontSize = DesignTokens.Type.body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        onUndo()
                    },
                    modifier = Modifier.testTag("queue_undo_btn")
                ) {
                    Text(
                        text = "Undo",
                        color = appColors.primaryLight,
                        fontSize = DesignTokens.Type.body,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                androidx.compose.material3.IconButton(
                    onClick = onDismissUndo,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Default.Close,
                        contentDescription = "Dismiss Undo",
                        tint = appColors.textMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    androidx.compose.animation.AnimatedVisibility(
        visible = showJumpToTopButton && hasCurrentTrack,
        enter = androidx.compose.animation.fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) +
            androidx.compose.animation.scaleIn(initialScale = 0.78f, animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringBouncy) +
            androidx.compose.animation.slideInVertically(animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringExpressiveIntOffset) { it / 2 },
        exit = androidx.compose.animation.fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) +
            androidx.compose.animation.scaleOut(targetScale = 0.80f, animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringMicro) +
            androidx.compose.animation.slideOutVertically(animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset) { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 20.dp, bottom = 104.dp)
    ) {
        androidx.compose.material3.FloatingActionButton(
            onClick = onJumpToTop,
            containerColor = appColors.primary,
            contentColor = appColors.onPrimary,
            shape = CircleShape,
            modifier = Modifier
                .size(48.dp)
                .pressSpring(scaleDown = 0.90f, shape = CircleShape)
        ) {
            Icon(
                imageVector = androidx.compose.material.icons.Icons.Default.ArrowUpward,
                contentDescription = "Jump to Current Playing Song",
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

