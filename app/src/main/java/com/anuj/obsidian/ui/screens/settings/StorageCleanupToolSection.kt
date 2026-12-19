package com.anuj.obsidian.ui.screens.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.LosslessGreen
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.ObsidianStorageCleanupManager
import com.anuj.obsidian.util.formatFixed
import com.anuj.obsidian.ui.components.mornye.MornyeCard
import com.anuj.obsidian.ui.components.mornye.MornyeAlertDialog
import com.anuj.obsidian.ui.components.mornye.MornyeFilledTonalButton
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeLinearProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton

private val CleanupCardShape20 = ObsidianShapes.Dp20
private val CleanupCardShape14 = ObsidianShapes.Dp14
private val CleanupBoxShape12 = ObsidianShapes.Dp12
private val CleanupButtonShape10 = ObsidianShapes.Dp10
private val CleanupBadgeShape8 = ObsidianShapes.Dp8
private val CleanupProgressShape3 = ObsidianShapes.Dp3

@Composable
fun StorageCleanupToolSection(
    viewModel: ObsidianViewModel,
    context: Context,
    activePalette: AppThemePalette
) {
    val storageStats by viewModel.storageStats.collectAsStateWithLifecycle()
    val notificationMsg by ObsidianStorageCleanupManager.latestCleanupNotification.collectAsStateWithLifecycle()
    val autoResetCount by ObsidianStorageCleanupManager.autoResetCount.collectAsStateWithLifecycle()

    var showClearArtDialog by remember { mutableStateOf(false) }
    var showClearTempDialog by remember { mutableStateOf(false) }
    var showQuickCleanDialog by remember { mutableStateOf(false) }
    var showClearDownloadsDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats(context)
    }

    MornyeCard(
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = CleanupCardShape20,
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = CleanupCardShape20,
                containerColor = activePalette.surfaceCard,
                elevated = true
            )
            .testTag("storage_cleanup_tool_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(activePalette.primary.copy(alpha = 0.15f), CleanupButtonShape10),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.CleaningServices,
                            contentDescription = "Cleanup Tool",
                            tint = activePalette.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "STORAGE CLEANUP TOOL",
                            color = activePalette.primary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = "Artwork & Download Temp Cleaner",
                            color = activePalette.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                MornyeIconButton(
                    onClick = {
                        viewModel.refreshStorageStats(context)
                        Toast.makeText(context, "Storage metrics updated", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("refresh_storage_stats_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh Storage Stats",
                        tint = activePalette.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (!notificationMsg.isNullOrBlank()) {
                MornyeCard(
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                    shape = CleanupButtonShape10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = CleanupButtonShape10,
                            containerColor = activePalette.surfaceElevated,
                            accentTint = LosslessGreen,
                            accentBlend = 0.14f,
                            borderColor = LosslessGreen.copy(alpha = 0.45f)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = LosslessGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = notificationMsg ?: "",
                                color = activePalette.textPrimary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                        MornyeIconButton(
                            onClick = { ObsidianStorageCleanupManager.dismissNotification() },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss notification",
                                tint = activePalette.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Metric 1: Downloaded Tracks Audio Library
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(activePalette.surfaceElevated, CleanupBoxShape12)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Headphones,
                            contentDescription = null,
                            tint = activePalette.goldAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "Downloaded Audio Tracks",
                                color = activePalette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Locally stored audio tracks and albums",
                                color = activePalette.textSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Text(
                        text = storageStats.downloadedAudioFormatted,
                        color = activePalette.goldAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    MornyeFilledTonalButton(
                        onClick = { showClearDownloadsDialog = true },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("clear_downloaded_tracks_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = ErrorRed.copy(alpha = 0.14f),
                            contentColor = ErrorRed
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear Downloads", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Metric 2: Online Song Artwork Cache with 500 MB Limit
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(activePalette.surfaceElevated, CleanupBoxShape12)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = null,
                            tint = activePalette.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Cached Album Art (Online)",
                            color = activePalette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Text(
                        text = "${storageStats.cachedArtworkFormatted} / 500 MB",
                        color = activePalette.primary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                val progressRatio = storageStats.artworkUsageRatio
                val barColor = when {
                    progressRatio > 0.9f -> ErrorRed
                    progressRatio > 0.7f -> activePalette.goldAccent
                    else -> activePalette.primary
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MornyeLinearProgress(
                        progress = { progressRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CleanupProgressShape3),
                        color = barColor,
                        trackColor = activePalette.surfaceBorder
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${formatFixed(progressRatio * 100f, 1)}% of 500 MB limit used",
                            color = activePalette.textSecondary,
                            fontSize = 11.sp
                        )
                        Text(
                            text = if (autoResetCount > 0) "Auto-resets: $autoResetCount" else "Cap: 500 MB",
                            color = if (autoResetCount > 0) activePalette.primary else activePalette.textMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LosslessGreen.copy(alpha = 0.1f), CleanupBadgeShape8)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = LosslessGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Auto Cache Reset Active: Clears automatically at 500 MB",
                        color = activePalette.textPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MornyeFilledTonalButton(
                        onClick = { showClearArtDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("clear_art_cache_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = activePalette.primary.copy(alpha = 0.14f),
                            contentColor = activePalette.primary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear Art Cache", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }

                    MornyeFilledTonalButton(
                        onClick = {
                            viewModel.forceCheckOnlineArtworkLimit(context) { _, message ->
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("check_artwork_limit_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = activePalette.surfaceCard,
                            contentColor = activePalette.textSecondary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Test 500MB Guard", fontSize = 11.5.sp)
                    }
                }
            }

            // Metric 3: General App Cache & Temp Buffers
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(activePalette.surfaceElevated, CleanupBoxShape12)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            tint = activePalette.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "General App Cache & Buffers",
                                color = activePalette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Temp chunks (${storageStats.downloadTempFormatted}) & disk cache",
                                color = activePalette.textSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Text(
                        text = storageStats.totalAppCacheFormatted,
                        color = activePalette.secondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MornyeFilledTonalButton(
                        onClick = { showClearTempDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("clear_download_temp_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = activePalette.secondary.copy(alpha = 0.14f),
                            contentColor = activePalette.secondary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear Temp", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    MornyeFilledTonalButton(
                        onClick = { showClearCacheDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("clear_all_cache_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = activePalette.surfaceCard,
                            contentColor = activePalette.textPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear Cache", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Summary card with Quick Clean
            MornyeCard(
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                shape = CleanupCardShape14,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = CleanupCardShape14,
                        containerColor = activePalette.surfaceElevated,
                        elevated = true
                    )
            ) {
                Row(
                    modifier = Modifier
                        .padding(14.dp)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Total Recoverable Space",
                            color = activePalette.textSecondary,
                            fontSize = 12.sp
                        )
                        Text(
                            text = storageStats.totalRecoverableFormatted,
                            color = activePalette.primary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Black
                        )
                    }

                    MornyeButton(
                        onClick = { showQuickCleanDialog = true },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("quick_clean_all_button"),
                        shape = CleanupButtonShape10,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = activePalette.primary,
                            contentColor = activePalette.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Quick Clean", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showClearDownloadsDialog) {
        MornyeAlertDialog(
            onDismissRequest = { showClearDownloadsDialog = false },
            title = { Text("Clear Downloaded Tracks?", color = ErrorRed, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Delete all ${storageStats.downloadedAudioFormatted} of downloaded audio files from device storage? This cannot be undone.",
                    color = activePalette.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showClearDownloadsDialog = false
                        viewModel.clearAllDownloadedMusic(context) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.White)
                ) {
                    Text("Delete Downloads", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showClearDownloadsDialog = false }) { Text("Cancel", color = activePalette.textSecondary) }
            },
            containerColor = activePalette.surfaceCard
        )
    }

    if (showClearCacheDialog) {
        MornyeAlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text("Clear General App Cache?", color = activePalette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Clear ${storageStats.totalAppCacheFormatted} of general application cache and temporary buffers. Downloaded music and settings will not be deleted.",
                    color = activePalette.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showClearCacheDialog = false
                        viewModel.clearAppCache(context) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = activePalette.primary, contentColor = activePalette.onPrimary)
                ) {
                    Text("Clear Cache")
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showClearCacheDialog = false }) { Text("Cancel", color = activePalette.textSecondary) }
            },
            containerColor = activePalette.surfaceCard
        )
    }

    if (showClearArtDialog) {
        MornyeAlertDialog(
            onDismissRequest = { showClearArtDialog = false },
            title = { Text("Clear Artwork Cache?", color = activePalette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Delete ${storageStats.cachedArtworkFormatted} of cached album art covers. Artwork will re-download automatically as songs play.",
                    color = activePalette.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showClearArtDialog = false
                        viewModel.clearCachedAlbumArt(context) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = activePalette.primary, contentColor = activePalette.onPrimary)
                ) {
                    Text("Clear Artwork")
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showClearArtDialog = false }) { Text("Cancel", color = activePalette.textSecondary) }
            },
            containerColor = activePalette.surfaceCard
        )
    }

    if (showClearTempDialog) {
        MornyeAlertDialog(
            onDismissRequest = { showClearTempDialog = false },
            title = { Text("Clear Download Temp Files?", color = activePalette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Delete ${storageStats.downloadTempFormatted} of temporary download chunks and streaming buffers. Completed songs stay intact.",
                    color = activePalette.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showClearTempDialog = false
                        viewModel.clearDownloadTempFiles(context) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = activePalette.secondary, contentColor = activePalette.onSecondary)
                ) {
                    Text("Clear Temp Files")
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showClearTempDialog = false }) { Text("Cancel", color = activePalette.textSecondary) }
            },
            containerColor = activePalette.surfaceCard
        )
    }

    if (showQuickCleanDialog) {
        MornyeAlertDialog(
            onDismissRequest = { showQuickCleanDialog = false },
            title = { Text("Quick Clean Temporary Files?", color = activePalette.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Reclaim ${storageStats.totalRecoverableFormatted} now by clearing cached online album art and temporary buffers. Completed music, playlists, and settings are preserved.",
                    color = activePalette.textSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showQuickCleanDialog = false
                        viewModel.quickCleanAllStorage(context) { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = activePalette.primary, contentColor = activePalette.onPrimary)
                ) {
                    Text("Clean All Now")
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showQuickCleanDialog = false }) { Text("Cancel", color = activePalette.textSecondary) }
            },
            containerColor = activePalette.surfaceCard
        )
    }
}
