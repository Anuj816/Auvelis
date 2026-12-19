package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.DuplicatePurgePlan
import com.anuj.obsidian.data.repository.DuplicateTrackCluster
import com.anuj.obsidian.data.repository.LibraryHealthAuditReport
import com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
import com.anuj.obsidian.data.repository.TrackDiagnosticIssue
import com.anuj.obsidian.ui.components.DuplicatePurgeReviewDialog
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import com.anuj.obsidian.ui.components.mornye.MornyeAlertDialog
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeLinearProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface

private val HealthCardShape16 = ObsidianShapes.Dp16
private val HealthCardShape14 = ObsidianShapes.Dp14
private val HealthChipShape12 = ObsidianShapes.Dp12
private val HealthButtonShape10 = ObsidianShapes.Dp10

private enum class ArtTagFilter(val label: String) {
    ALL("All Issues"),
    MISSING_ARTWORK("Missing Art"),
    MISSING_TAGS("Missing Tags"),
    MISSING_ACOUSTIC_OR_LYRICS("Acoustic / Lyrics")
}

@Composable
internal fun LibraryHealthOverviewTab(
    auditReport: LibraryHealthAuditReport,
    onJumpToTab: (LibraryHealthTab) -> Unit,
    onBatchHealMissingTags: () -> Unit
) {
    val colors = ObsidianTheme.colors
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "overview_score") {
            Surface(
                color = Color.Transparent,
                shape = HealthCardShape16,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = HealthCardShape16,
                        containerColor = colors.surfaceCard,
                        borderColor = colors.primary.copy(alpha = 0.35f),
                        elevated = true
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "OVERALL INTEGRITY",
                                color = colors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.8.sp
                            )
                            Text(
                                text = auditReport.healthGradeBadge,
                                color = colors.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Surface(
                            color = colors.primary.copy(alpha = 0.18f),
                            shape = ObsidianShapes.Dp12
                        ) {
                            Text(
                                text = "${auditReport.healthScorePercent}%",
                                color = colors.primary,
                                fontSize = 20.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }
                    MornyeLinearProgress(
                        progress = { (auditReport.healthScorePercent / 100f).coerceIn(0.03f, 1f) },
                        color = colors.primary,
                        trackColor = colors.surfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(ObsidianShapes.Dp4)
                    )
                }
            }
        }

        item(key = "overview_metrics_grid") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HealthSummaryTile(
                        title = "Unavailable Files",
                        value = "${auditReport.tracksBrokenPathCount}",
                        subtitle = if (auditReport.tracksBrokenPathCount == 0) "All readable" else "Review entries",
                        icon = Icons.Default.ErrorOutline,
                        accentColor = if (auditReport.tracksBrokenPathCount > 0) ErrorRed else colors.primary,
                        onClick = { onJumpToTab(LibraryHealthTab.UNAVAILABLE) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_tile_unavailable")
                    )
                    HealthSummaryTile(
                        title = "Missing Artwork",
                        value = "${auditReport.tracksMissingArtwork}",
                        subtitle = if (auditReport.tracksMissingArtwork == 0) "Covers intact" else "Inspect covers",
                        icon = Icons.Default.BrokenImage,
                        accentColor = if (auditReport.tracksMissingArtwork > 0) WarningAmber else colors.primary,
                        onClick = { onJumpToTab(LibraryHealthTab.ART_AND_TAGS) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_tile_artwork")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HealthSummaryTile(
                        title = "Missing Tags",
                        value = "${auditReport.tracksMissingIdentityTags}",
                        subtitle = if (auditReport.tracksMissingIdentityTags == 0) "Tags complete" else "Edit or heal",
                        icon = Icons.Default.Tag,
                        accentColor = if (auditReport.tracksMissingIdentityTags > 0) WarningAmber else colors.primary,
                        onClick = { onJumpToTab(LibraryHealthTab.ART_AND_TAGS) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_tile_tags")
                    )
                    HealthSummaryTile(
                        title = "Duplicates",
                        value = "${auditReport.totalRedundantTracksCount}",
                        subtitle = if (auditReport.totalRedundantTracksCount == 0) {
                            "No duplicates"
                        } else {
                            "Save ${formatFixed(auditReport.reclaimableDuplicateMb, 1)} MB"
                        },
                        icon = Icons.Default.ContentCopy,
                        accentColor = if (auditReport.totalRedundantTracksCount > 0) colors.secondary else colors.primary,
                        onClick = { onJumpToTab(LibraryHealthTab.DUPLICATES) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_tile_duplicates")
                    )
                }
            }
        }

        item(key = "overview_safe_heal") {
            Surface(
                color = Color.Transparent,
                shape = ObsidianShapes.Dp16,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp16,
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Non-Destructive Tag & Acoustic Repair",
                        color = colors.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Fills missing artist/album placeholders, EBU R128 loudness, BPM, and Camelot keys without deleting any files.",
                        color = colors.textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                    MornyeButton(
                        onClick = onBatchHealMissingTags,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp12,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("library_health_batch_heal_btn")
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Heal Missing Tags Safely", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item(key = "overview_bottom_spacer") { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
private fun HealthSummaryTile(
    title: String,
    value: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    Surface(
        color = Color.Transparent,
        shape = HealthCardShape14,
        modifier = modifier
            .defaultMinSize(minHeight = 96.dp)
            .clip(HealthCardShape14)
            .obsidianMaterialSurface(
                shape = HealthCardShape14,
                containerColor = colors.surfaceCard,
                borderColor = accentColor.copy(alpha = 0.35f)
            )
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
                Text(
                    text = value,
                    color = accentColor,
                    fontSize = 19.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun LibraryHealthUnavailableTab(
    unavailableTracks: List<DownloadedTrack>,
    onRescanFiles: () -> Unit,
    onConfirmRemoveSelected: (List<DownloadedTrack>) -> Unit
) {
    val colors = ObsidianTheme.colors
    var selectedIds by remember(unavailableTracks) { mutableStateOf<Set<Long>>(emptySet()) }
    var showReviewDialog by remember { mutableStateOf(false) }

    val selectedTracks = remember(unavailableTracks, selectedIds) {
        unavailableTracks.filter { it.id in selectedIds }
    }

    if (showReviewDialog && selectedTracks.isNotEmpty()) {
        val preview = selectedTracks.take(6)
        val extraCount = (selectedTracks.size - preview.size).coerceAtLeast(0)
        MornyeAlertDialog(
            onDismissRequest = { showReviewDialog = false },
            containerColor = colors.surfaceCard,
            title = {
                Text(
                    text = "Confirm Removal from Library",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Remove ${selectedTracks.size} unavailable track entr${if (selectedTracks.size == 1) "y" else "ies"} from your Auvelis library? Audio files on storage are not touched.",
                        color = colors.textSecondary,
                        fontSize = 12.5.sp
                    )
                    preview.forEach { tr ->
                        Text(
                            text = "• ${tr.title} — ${tr.artist}",
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (extraCount > 0) {
                        Text(
                            text = "+ $extraCount more track${if (extraCount == 1) "" else "s"}",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            },
            confirmButton = {
                MornyeButton(
                    onClick = {
                        showReviewDialog = false
                        onConfirmRemoveSelected(selectedTracks)
                        selectedIds = emptySet()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.White),
                    modifier = Modifier.testTag("confirm_remove_unavailable_btn")
                ) {
                    Text("Remove ${selectedTracks.size}", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                MornyeTextButton(onClick = { showReviewDialog = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            }
        )
    }

    if (unavailableTracks.isEmpty()) {
        HealthEmptyStateCard(
            title = "No Unavailable Files Found",
            subtitle = "Every track in your library points to an accessible file or stream.",
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MornyeOutlinedButton(
                onClick = {
                    selectedIds = if (selectedIds.size == unavailableTracks.size) emptySet()
                    else unavailableTracks.map { it.id }.toSet()
                },
                shape = ObsidianShapes.Dp10,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("unavailable_toggle_select_all_btn")
            ) {
                Text(
                    text = if (selectedIds.size == unavailableTracks.size) "Clear All" else "Select All (${unavailableTracks.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            MornyeOutlinedButton(
                onClick = onRescanFiles,
                shape = ObsidianShapes.Dp10,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Re-check Files", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = unavailableTracks,
                key = { idx, tr -> "unavail_${tr.id}_$idx" },
                contentType = { _, _ -> "unavailable_track_row" }
            ) { _, track ->
                val isChecked = track.id in selectedIds
                Surface(
                    color = Color.Transparent,
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ObsidianShapes.Dp14)
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = colors.surfaceCard,
                            borderColor = if (isChecked) ErrorRed.copy(alpha = 0.6f) else colors.surfaceBorder
                        )
                        .clickable(role = Role.Checkbox) {
                            selectedIds = if (isChecked) selectedIds - track.id else selectedIds + track.id
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = { checked ->
                                selectedIds = if (checked) selectedIds + track.id else selectedIds - track.id
                            },
                            colors = CheckboxDefaults.colors(checkedColor = ErrorRed)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = colors.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${track.artist} · File missing or storage access lost",
                                color = WarningAmber,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (track.localFilePath.isNotBlank()) {
                                Text(
                                    text = track.localFilePath,
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        MornyeSurface(
            color = colors.surfaceCard,
            border = BorderStroke(1.dp, colors.surfaceBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            MornyeButton(
                onClick = { showReviewDialog = true },
                enabled = selectedTracks.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ErrorRed,
                    contentColor = Color.White
                ),
                shape = ObsidianShapes.Dp12,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("review_remove_unavailable_btn")
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedTracks.isEmpty()) {
                        "Select Unavailable Tracks to Review"
                    } else {
                        "Review & Remove Selected (${selectedTracks.size})"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
internal fun LibraryHealthArtAndTagsTab(
    diagnosticIssues: List<TrackDiagnosticIssue>,
    onEditTags: (DownloadedTrack) -> Unit,
    onPlayTrack: (DownloadedTrack) -> Unit,
    onHealSingleTrack: (DownloadedTrack, Boolean) -> Unit
) {
    val colors = ObsidianTheme.colors
    var filter by remember { mutableStateOf(ArtTagFilter.ALL) }

    val filteredIssues = remember(diagnosticIssues, filter) {
        when (filter) {
            ArtTagFilter.ALL -> diagnosticIssues.filter {
                it.missingArtwork || it.incompleteIdentity || it.missingAcousticTags || it.missingLyrics
            }
            ArtTagFilter.MISSING_ARTWORK -> diagnosticIssues.filter { it.missingArtwork }
            ArtTagFilter.MISSING_TAGS -> diagnosticIssues.filter { it.incompleteIdentity }
            ArtTagFilter.MISSING_ACOUSTIC_OR_LYRICS -> diagnosticIssues.filter { it.missingAcousticTags || it.missingLyrics }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(ArtTagFilter.entries, key = { it.name }, contentType = { "art_tag_filter" }) { item ->
                val isSelected = filter == item
                MornyeSurface(
                    shape = ObsidianShapes.Dp12,
                    color = if (isSelected) colors.primary.copy(alpha = 0.2f) else colors.surfaceElevated,
                    border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.surfaceBorder),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(ObsidianShapes.Dp12)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Tab) { filter = item }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(
                            text = item.label,
                            color = if (isSelected) colors.primary else colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (filteredIssues.isEmpty()) {
            HealthEmptyStateCard(
                title = "All Artwork & Metadata Look Great",
                subtitle = "No tracks match this filter.",
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(
                    items = filteredIssues,
                    key = { idx, issue -> "art_tag_${issue.track.id}_$idx" },
                    contentType = { _, _ -> "art_tag_issue_row" }
                ) { _, issue ->
                    Surface(
                        color = Color.Transparent,
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = ObsidianShapes.Dp14,
                                containerColor = colors.surfaceCard,
                                borderColor = colors.surfaceBorder
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = issue.track.title,
                                    color = colors.textPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${issue.track.artist.ifBlank { "Unknown Artist" }} · ${issue.diagnosticBadges.joinToString(" · ")}",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            MornyeIconButton(
                                onClick = { onPlayTrack(issue.track) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Play ${issue.track.title}",
                                    tint = colors.textSecondary
                                )
                            }
                            MornyeIconButton(
                                onClick = { onEditTags(issue.track) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Edit tags for ${issue.track.title}",
                                    tint = colors.primary
                                )
                            }
                            MornyeIconButton(
                                onClick = { onHealSingleTrack(issue.track, issue.missingLyrics) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "Auto-heal tags for ${issue.track.title}",
                                    tint = colors.goldAccent
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryHealthDuplicatesTab(
    clusters: List<DuplicateTrackCluster>,
    onConfirmRemoveSelected: (DuplicatePurgePlan) -> Unit
) {
    val colors = ObsidianTheme.colors
    val allRedundantIds = remember(clusters) {
        clusters.flatMap { cluster -> cluster.redundantCopies.map { it.id } }.toSet()
    }
    var selectedCopyIds by remember(clusters) { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingPlan by remember { mutableStateOf<DuplicatePurgePlan?>(null) }

    pendingPlan?.let { plan ->
        DuplicatePurgeReviewDialog(
            plan = plan,
            onDismiss = { pendingPlan = null },
            onConfirm = {
                onConfirmRemoveSelected(plan)
                selectedCopyIds = emptySet()
                pendingPlan = null
            }
        )
    }

    if (clusters.isEmpty()) {
        HealthEmptyStateCard(
            title = "No Duplicate Candidates Found",
            subtitle = "Every song in your library is unique with no redundant lower-fidelity copies.",
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MornyeOutlinedButton(
                onClick = {
                    selectedCopyIds = if (selectedCopyIds.size == allRedundantIds.size) emptySet() else allRedundantIds
                },
                shape = ObsidianShapes.Dp10,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("duplicates_toggle_select_all_btn")
            ) {
                Text(
                    text = if (selectedCopyIds.size == allRedundantIds.size) "Clear Selection" else "Select All Redundant (${allRedundantIds.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(
                items = clusters,
                key = { idx, c -> "dup_cluster_${c.signatureKey}_$idx" },
                contentType = { _, _ -> "duplicate_cluster_card" }
            ) { _, cluster ->
                val masterBadge = remember(cluster.referenceMaster.id) {
                    LibraryIntegrityDoctorEngine.formatFidelityBadge(cluster.referenceMaster)
                }
                val copyDisplayMeta = remember(cluster.signatureKey, cluster.redundantCopies) {
                    cluster.redundantCopies.map { copy ->
                        Triple(
                            copy,
                            LibraryIntegrityDoctorEngine.formatFidelityBadge(copy),
                            "~${formatFixed(copy.fileSizeMb.coerceAtLeast(2.5f), 1)} MB"
                        )
                    }
                }
                Surface(
                    color = Color.Transparent,
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = ObsidianShapes.Dp14,
                            containerColor = colors.surfaceCard,
                            borderColor = colors.surfaceBorder
                        )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = cluster.canonicalTitle,
                            color = colors.textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${cluster.canonicalArtist} · KEEP MASTER: $masterBadge",
                            color = colors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        copyDisplayMeta.forEach { (copy, copyBadge, copySizeLabel) ->
                            val isChecked = copy.id in selectedCopyIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp10)
                                    .clickable(role = Role.Checkbox) {
                                        selectedCopyIds = if (isChecked) selectedCopyIds - copy.id else selectedCopyIds + copy.id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedCopyIds = if (checked) selectedCopyIds + copy.id else selectedCopyIds - copy.id
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = colors.primary)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Candidate: $copyBadge",
                                        color = colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = copySizeLabel,
                                        color = colors.textSecondary,
                                        fontSize = 11.5.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        MornyeSurface(
            color = colors.surfaceCard,
            border = BorderStroke(1.dp, colors.surfaceBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            MornyeButton(
                onClick = {
                    val plan = LibraryIntegrityDoctorEngine.buildSelectedDuplicatePurgePlan(clusters, selectedCopyIds)
                    if (plan.redundantTracksToDelete.isNotEmpty()) {
                        pendingPlan = plan
                    }
                },
                enabled = selectedCopyIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                ),
                shape = ObsidianShapes.Dp12,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("review_remove_duplicates_btn")
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedCopyIds.isEmpty()) {
                        "Select Duplicate Copies to Review"
                    } else {
                        "Review & Remove Selected (${selectedCopyIds.size})"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun HealthEmptyStateCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    Surface(
        color = Color.Transparent,
        shape = ObsidianShapes.Dp16,
        modifier = modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = ObsidianShapes.Dp16,
                containerColor = colors.surfaceCard,
                borderColor = colors.surfaceBorder
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                color = colors.textSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
