package com.anuj.obsidian.ui.components

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.data.model.TrackIdentity
import com.anuj.obsidian.data.model.TrackLocation
import com.anuj.obsidian.ui.player.ShuffleMode
import com.anuj.obsidian.ui.player.components.PlayerShuffleSheet
import com.anuj.obsidian.ui.player.components.PlayerSleepTimerModal
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.formatMmSs
import java.util.UUID
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val BookmarksSheetShape = ObsidianShapes.SheetTop24
private val BookmarkActionShape = ObsidianShapes.Dp10
private val BookmarkCardShape = ObsidianShapes.Dp12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullPlayerOverlaysHost(
    track: DownloadedTrack,
    appColors: AppThemePalette,
    dynamicPrimaryColor: Color,
    dynamicSecondaryColor: Color,
    dynamicBackgroundColor: Color,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: ShuffleMode,
    visualizerPresetId: Int,
    backgroundVisualizer: Boolean,
    visualizerAlpha: Float,
    visualizerCycleMode: String,
    visualizerColorMode: String,
    isCanvasEnabled: Boolean,
    canvasPreset: String,
    canvasAlpha: Float,
    queueEntries: List<QueueEntry>,
    upcomingEntries: List<QueueEntry>,
    trackBookmarks: List<TrackBookmarkEntity>,
    showSpeedSheet: Boolean,
    showSleepTimerSheet: Boolean,
    showShuffleSheet: Boolean,
    showVisualizerSheet: Boolean,
    showCanvasSheet: Boolean,
    showDspSheet: Boolean,
    showVolumeDialog: Boolean,
    showTrimmerSheet: Boolean,
    showUsbDacDialog: Boolean,
    showDlnaCastSheet: Boolean,
    showSonicDossierSheet: Boolean,
    showPartyLinkSheet: Boolean,
    showMasteringStudioSheet: Boolean,
    showBookmarksDialog: Boolean,
    onDismissSpeedSheet: () -> Unit,
    onDismissSleepTimerSheet: () -> Unit,
    onDismissShuffleSheet: () -> Unit,
    onDismissVisualizerSheet: () -> Unit,
    onDismissCanvasSheet: () -> Unit,
    onDismissDspSheet: () -> Unit,
    onDismissVolumeDialog: () -> Unit,
    onDismissTrimmerSheet: () -> Unit,
    onDismissUsbDacDialog: () -> Unit,
    onDismissDlnaCastSheet: () -> Unit,
    onDismissSonicDossierSheet: () -> Unit,
    onDismissPartyLinkSheet: () -> Unit,
    onDismissMasteringStudioSheet: () -> Unit,
    onDismissBookmarksDialog: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onCancelSleepTimer: () -> Unit,
    onSelectShuffleMode: (AdvancedShuffleMode) -> Unit,
    onSelectSmartShuffleMode: (ShuffleMode) -> Unit,
    onSelectVisualizerPreset: (Int) -> Unit,
    onToggleBackgroundVisualizer: (Boolean) -> Unit,
    onVisualizerAlphaChanged: (Float) -> Unit,
    onVisualizerCycleModeChanged: (String) -> Unit,
    onVisualizerColorModeChanged: (String) -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onToggleCanvasEnabled: (Boolean) -> Unit,
    onSelectCanvasPreset: (String) -> Unit,
    onCanvasAlphaChanged: (Float) -> Unit,
    onCommitUpcomingOrder: (List<QueueEntry>) -> Unit,
    onPlayUpcomingTrack: (DownloadedTrack) -> Unit,
    onAddBookmark: () -> Unit,
    onJumpToBookmark: (TrackBookmarkEntity) -> Unit,
    onDeleteBookmark: (TrackBookmarkEntity) -> Unit
) {
    val context = LocalContext.current

    if (showSpeedSheet) {
        SpeedControlSheet(
            currentSpeed = speed,
            onSpeedChange = onSpeedChange,
            onDismiss = onDismissSpeedSheet,
            currentPitch = pitch,
            onPitchChange = onPitchChange
        )
    }

    if (showSleepTimerSheet) {
        PlayerSleepTimerModal(
            sleepTimerMinutes = sleepTimerMinutes,
            onSetSleepTimer = onSetSleepTimer,
            onCancelSleepTimer = onCancelSleepTimer,
            onDismiss = onDismissSleepTimerSheet
        )
    }

    if (showShuffleSheet) {
        PlayerShuffleSheet(
            shuffleMode = shuffleMode,
            smartShuffleMode = smartShuffleMode,
            dynamicPrimaryColor = dynamicPrimaryColor,
            onSelectShuffleMode = onSelectShuffleMode,
            onSelectSmartShuffleMode = onSelectSmartShuffleMode,
            onDismiss = onDismissShuffleSheet
        )
    }

    if (showVisualizerSheet) {
        VisualizerSelectorSheet(
            selectedPresetId = visualizerPresetId,
            isBackgroundVisualizerEnabled = backgroundVisualizer,
            visualizerAlpha = visualizerAlpha,
            visualizerCycleMode = visualizerCycleMode,
            visualizerColorMode = visualizerColorMode,
            onSelectPreset = { preset -> onSelectVisualizerPreset(preset.id) },
            onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
            onAlphaChanged = onVisualizerAlphaChanged,
            onCycleModeChanged = onVisualizerCycleModeChanged,
            onColorModeChanged = onVisualizerColorModeChanged,
            onOpenFullscreenVisualizer = {
                onDismissVisualizerSheet()
                onOpenImmersiveVisualizer()
            },
            onDismiss = onDismissVisualizerSheet
        )
    }

    if (showCanvasSheet) {
        DynamicCanvasSelectorSheet(
            isEnabled = isCanvasEnabled,
            selectedPresetId = canvasPreset,
            canvasAlpha = canvasAlpha,
            onToggleEnabled = onToggleCanvasEnabled,
            onSelectPreset = onSelectCanvasPreset,
            onAlphaChanged = onCanvasAlphaChanged,
            onDismiss = onDismissCanvasSheet
        )
    }

    if (showDspSheet) {
        ObsidianDspBottomSheet(
            onDismiss = onDismissDspSheet
        )
    }

    if (showVolumeDialog) {
        AndroidVolumeDialog(onDismiss = onDismissVolumeDialog)
    }

    if (showTrimmerSheet) {
        AudioTrimmerSheet(track = track, onDismiss = onDismissTrimmerSheet)
    }

    if (showUsbDacDialog) {
        UsbDacInspectorDialog(
            onDismiss = onDismissUsbDacDialog,
            playbackSpeed = speed,
            playbackPitch = pitch,
            currentTrackSampleRate = track.sampleRate,
            currentTrackBitDepth = track.bitDepth,
            onResetPlaybackParams = {
                onSpeedChange(1.0f)
                onPitchChange(1.0f)
            }
        )
    }

    if (showDlnaCastSheet) {
        DlnaCastSheet(currentTrack = track, onDismiss = onDismissDlnaCastSheet)
    }

    if (showSonicDossierSheet) {
        val candidatePool = remember(track.id, queueEntries, upcomingEntries) {
            collectDistinctCandidateTracks(track, queueEntries, upcomingEntries)
        }
        SonicDossierAndRadioSheet(
            seedTrack = track,
            allLibraryTracks = candidatePool,
            onStartSonicRadio = { radioTracks ->
                val newEntries = radioTracks.drop(1).map { t ->
                    QueueEntry(
                        entryId = "sonic_radio_${t.id}_${UUID.randomUUID().toString().take(6)}",
                        trackIdentity = TrackIdentity(
                            dbId = t.id,
                            title = t.title,
                            artist = t.artist,
                            album = t.album,
                            localFilePath = t.localFilePath,
                            isrc = t.isrc.ifBlank { null },
                            providerSource = t.providerSource.ifBlank { null },
                            format = t.format.ifBlank { null }
                        ),
                        location = TrackLocation.LocalFile(t.localFilePath),
                        track = t
                    )
                }
                onCommitUpcomingOrder(newEntries)
                Toast.makeText(
                    context,
                    "Sonic Radio queued (${newEntries.size} acoustic matches)",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onPlayTrack = onPlayUpcomingTrack,
            onDismiss = onDismissSonicDossierSheet
        )
    }

    if (showPartyLinkSheet) {
        ObsidianPartyLinkSheet(onDismiss = onDismissPartyLinkSheet)
    }

    if (showMasteringStudioSheet) {
        val candidatePool = remember(track.id, queueEntries, upcomingEntries) {
            collectDistinctCandidateTracks(track, queueEntries, upcomingEntries)
        }
        MasteringAndFocusStudioSheet(
            currentTrack = track,
            candidateTracks = candidatePool,
            onApplySetlistArc = { newEntries ->
                onCommitUpcomingOrder(newEntries)
                Toast.makeText(
                    context,
                    "DJ Setlist Energy Arc applied (${newEntries.size} tracks ordered)",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = onDismissMasteringStudioSheet
        )
    }

    if (showBookmarksDialog) {
        MornyeModalBottomSheet(dragHandle = { MornyeDragHandle() },
            
            onDismissRequest = onDismissBookmarksDialog,
            containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
            contentColor = appColors.textPrimary,
            shape = BookmarksSheetShape
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .testTag("full_player_bookmarks_sheet")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Track Timestamp Checkpoints",
                        color = appColors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        fontFamily = ObsidianTheme.bodyFont
                    )
                    Surface(
                        color = dynamicPrimaryColor,
                        shape = BookmarkActionShape,
                        modifier = Modifier
                            .graphicsLayer {
                                shape = BookmarkActionShape
                                clip = true
                            }
                            .clickable { onAddBookmark() }
                            .testTag("bookmark_add_current_btn")
                    ) {
                        Text(
                            text = "+ Mark Now",
                            color = appColors.onPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                if (trackBookmarks.isEmpty()) {
                    Text(
                        text = "No checkpoints saved for this track yet. Tap '+ Mark Now' to drop a timestamp checkpoint.",
                        color = appColors.textSecondary,
                        fontSize = 12.sp,
                        fontFamily = ObsidianTheme.bodyFont
                    )
                } else {
                    trackBookmarks.forEach { bm ->
                        val sec = (bm.positionMs / 1000L).toInt().coerceAtLeast(0)
                        val formatted = formatMmSs(sec)
                        MornyeSurface(
                            color = appColors.surfaceCard,
                            shape = BookmarkCardShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable {
                                    onJumpToBookmark(bm)
                                    onDismissBookmarksDialog()
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = bm.label,
                                        color = appColors.textPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        text = formatted,
                                        color = dynamicPrimaryColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                MornyeIconButton(onClick = { onDeleteBookmark(bm) }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Delete Checkpoint",
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun collectDistinctCandidateTracks(
    currentTrack: DownloadedTrack,
    queueEntries: List<QueueEntry>,
    upcomingEntries: List<QueueEntry>
): List<DownloadedTrack> {
    val capacity = 1 + queueEntries.size + upcomingEntries.size
    val result = ArrayList<DownloadedTrack>(capacity)
    val seenIds = HashSet<Long>(capacity * 2)
    if (seenIds.add(currentTrack.id)) {
        result.add(currentTrack)
    }
    for (entry in queueEntries) {
        if (seenIds.add(entry.track.id)) {
            result.add(entry.track)
        }
    }
    for (entry in upcomingEntries) {
        if (seenIds.add(entry.track.id)) {
            result.add(entry.track)
        }
    }
    return result
}

