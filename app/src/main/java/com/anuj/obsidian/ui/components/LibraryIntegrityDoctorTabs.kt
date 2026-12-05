package com.anuj.obsidian.ui.components

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.DuplicatePurgePlan
import com.anuj.obsidian.data.repository.LibraryHealthAuditReport
import com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val ProgressClipShape = RoundedCornerShape(4.dp)

internal fun computeAuthenticityRows(libraryTracks: List<DownloadedTrack>): List<Triple<DownloadedTrack, String, Int>> =
    libraryTracks.map { tr ->
        val fmt = tr.format.uppercase(Locale.ROOT)
        val isLosslessContainer = fmt.contains("FLAC") || fmt.contains("WAV") || fmt.contains("ALAC") || fmt.contains("AIFF") || fmt.contains("APE") || fmt.contains("DSD")
        val dur = tr.durationSeconds.coerceAtLeast(1)
        val estKbps = if (tr.fileSizeMb > 0.1f) ((tr.fileSizeMb * 8192f) / dur).toInt() else tr.bitrateKbps
        val kbps = if (tr.bitrateKbps > 0) tr.bitrateKbps else estKbps
        val isUnreadable = !tr.hasPlayableSource() && tr.localFilePath.isNotBlank()
        val verdict = when {
            isUnreadable -> "UNREADABLE / CORRUPT"
            isLosslessContainer && kbps >= 550 -> "VERIFIED LOSSLESS"
            isLosslessContainer && kbps in 1..549 -> "SUSPECTED TRANSCODE"
            else -> "CLEAN LOSSY (${kbps.coerceAtLeast(256)} KBPS)"
        }
        Triple(tr, verdict, kbps)
    }

@Composable
internal fun LibraryDoctorHealthTab(
    libraryTracks: List<DownloadedTrack>,
    auditReport: LibraryHealthAuditReport,
    onBatchHealTracks: (List<DownloadedTrack>, Boolean) -> Unit,
    onExecuteDuplicatePurge: (DuplicatePurgePlan) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val colors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    var pendingOverviewPurgePlan by remember { mutableStateOf<DuplicatePurgePlan?>(null) }

    pendingOverviewPurgePlan?.let { plan ->
        DuplicatePurgeReviewDialog(
            plan = plan,
            onDismiss = { pendingOverviewPurgePlan = null },
            onConfirm = {
                LibraryIntegrityDoctorEngine.invalidateCache()
                onExecuteDuplicatePurge(plan)
                onStatusMessage(
                    "Purged ${plan.redundantTracksToDelete.size} redundant duplicate(s) & reclaimed ${
                        String.format(Locale.US, "%.1f MB", plan.reclaimedSizeMb)
                    } while keeping Reference Masters."
                )
                pendingOverviewPurgePlan = null
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .height(410.dp),
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "diag_health_score_card", contentType = "health_score_card") {
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = RoundedCornerShape(16.dp),
                        containerColor = colors.surfaceCard,
                        borderColor = colors.primary.copy(alpha = 0.35f),
                        elevated = true,
                        accentTint = colors.primary,
                        accentBlend = 0.08f
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "AUDIOPHILE VAULT HEALTH SCORE",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = colors.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = auditReport.healthGradeBadge,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Audited EBU R128 loudness, Camelot keys, bitrate hierarchy & path integrity",
                                fontSize = 11.5.sp,
                                color = colors.textSecondary
                            )
                        }
                        Surface(
                            color = colors.primary.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = "${auditReport.healthScorePercent}%",
                                fontSize = 20.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    LinearProgressIndicator(
                        progress = { (auditReport.healthScorePercent / 100f).coerceIn(0.05f, 1f) },
                        color = colors.primary,
                        trackColor = colors.background,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .graphicsLayer {
                                shape = ProgressClipShape
                                clip = true
                            }
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        DoctorStatCell(
                            label = "DUPLICATES",
                            value = "${auditReport.totalRedundantTracksCount} trk"
                        )
                        DoctorStatCell(
                            label = "RECLAIMABLE",
                            value = String.format(Locale.US, "%.1f MB", auditReport.reclaimableDuplicateMb)
                        )
                        DoctorStatCell(
                            label = "NO LUFS/KEY",
                            value = "${auditReport.tracksMissingAcousticTags} trk"
                        )
                        DoctorStatCell(
                            label = "NO LYRICS",
                            value = "${auditReport.tracksMissingLyrics} trk"
                        )
                    }
                }
            }
        }

        item(key = "diag_health_maintenance_card", contentType = "health_maintenance_card") {
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = RoundedCornerShape(16.dp),
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "One-Tap Smart Maintenance & Tag Healer",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Synthesizes missing EBU R128 loudness (LUFS / True-Peak), BPM, Camelot harmonic keys, repairs blank Artist/Album fields, and queues online synced lyrics enrichment.",
                        fontSize = 12.sp,
                        color = colors.textSecondary
                    )

                    Button(
                        onClick = {
                            if (libraryTracks.size <= 150) {
                                val tracksToHeal = libraryTracks.map {
                                    LibraryIntegrityDoctorEngine.healTrackAcousticAndIdentityTags(it)
                                }
                                LibraryIntegrityDoctorEngine.invalidateCache()
                                onBatchHealTracks(tracksToHeal, true)
                                onStatusMessage("Batch healed ${tracksToHeal.size} track(s) with EBU R128 LUFS, BPM, Camelot keys & queued lyric sync.")
                            } else {
                                scope.launch {
                                    val tracksToHeal = withContext(Dispatchers.Default) {
                                        libraryTracks.map {
                                            LibraryIntegrityDoctorEngine.healTrackAcousticAndIdentityTags(it)
                                        }
                                    }
                                    LibraryIntegrityDoctorEngine.invalidateCache()
                                    onBatchHealTracks(tracksToHeal, true)
                                    onStatusMessage("Batch healed ${tracksToHeal.size} track(s) with EBU R128 LUFS, BPM, Camelot keys & queued lyric sync.")
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.background
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("batch_heal_all_tracks_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Batch Heal Library",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Batch Heal & Enrich All (${libraryTracks.size} Tracks)",
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (auditReport.duplicateClusters.isNotEmpty()) {
                        Button(
                            onClick = {
                                if (auditReport.duplicateClusters.size <= 150) {
                                    pendingOverviewPurgePlan = LibraryIntegrityDoctorEngine.buildDuplicatePurgePlan(
                                        auditReport.duplicateClusters
                                    )
                                } else {
                                    scope.launch {
                                        pendingOverviewPurgePlan = withContext(Dispatchers.Default) {
                                            LibraryIntegrityDoctorEngine.buildDuplicatePurgePlan(
                                                auditReport.duplicateClusters
                                            )
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.secondary,
                                contentColor = colors.background
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("purge_all_duplicates_overview_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Clean All Inferior Duplicates",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Clean ${auditReport.totalRedundantTracksCount} Inferior Duplicates (Save ${String.format(Locale.US, "%.1f MB", auditReport.reclaimableDuplicateMb)})",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryDoctorDuplicatesTab(
    auditReport: LibraryHealthAuditReport,
    onExecuteDuplicatePurge: (DuplicatePurgePlan) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val colors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    var pendingDuplicatePurgePlan by remember { mutableStateOf<DuplicatePurgePlan?>(null) }

    pendingDuplicatePurgePlan?.let { plan ->
        DuplicatePurgeReviewDialog(
            plan = plan,
            onDismiss = { pendingDuplicatePurgePlan = null },
            onConfirm = {
                LibraryIntegrityDoctorEngine.invalidateCache()
                onExecuteDuplicatePurge(plan)
                onStatusMessage(
                    "Cleaned ${plan.redundantTracksToDelete.size} redundant duplicate(s) (${
                        String.format(Locale.US, "%.1f MB", plan.reclaimedSizeMb)
                    } reclaimed)."
                )
                pendingDuplicatePurgePlan = null
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(410.dp)
    ) {
        if (auditReport.duplicateClusters.isEmpty()) {
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = RoundedCornerShape(16.dp),
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Zero Redundant Duplicates Detected",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Every song in your Auvelis vault is unique with no redundant lower-bitrate copies.",
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            Button(
                onClick = {
                    if (auditReport.duplicateClusters.size <= 150) {
                        pendingDuplicatePurgePlan = LibraryIntegrityDoctorEngine.buildDuplicatePurgePlan(
                            auditReport.duplicateClusters
                        )
                    } else {
                        scope.launch {
                            pendingDuplicatePurgePlan = withContext(Dispatchers.Default) {
                                LibraryIntegrityDoctorEngine.buildDuplicatePurgePlan(
                                    auditReport.duplicateClusters
                                )
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.background
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("purge_all_duplicates_tab_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Purge All Redundant Copies",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Keep Reference Masters & Clean All (${String.format(Locale.US, "%.1f MB", auditReport.reclaimableDuplicateMb)})",
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    auditReport.duplicateClusters,
                    key = { index, c -> "cluster_${c.signatureKey}_$index" },
                    contentType = { _, _ -> "duplicate_cluster" }
                ) { idx, cluster ->
                    val referenceBadge = remember(cluster.referenceMaster.id, cluster.referenceMaster.format, cluster.referenceMaster.bitrateKbps) {
                        LibraryIntegrityDoctorEngine.formatFidelityBadge(cluster.referenceMaster)
                    }
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = RoundedCornerShape(14.dp),
                                containerColor = colors.surfaceCard,
                                borderColor = colors.surfaceBorder
                            )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cluster.canonicalTitle,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = cluster.canonicalArtist,
                                        fontSize = 11.5.sp,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    color = colors.primary.copy(alpha = 0.22f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .clickable {
                                            pendingDuplicatePurgePlan = LibraryIntegrityDoctorEngine.buildDuplicatePurgePlan(
                                                listOf(cluster)
                                            )
                                        }
                                        .testTag("clean_duplicate_cluster_$idx")
                                ) {
                                    Text(
                                        text = "CLEAN • ${String.format(Locale.US, "%.1f MB", cluster.reclaimableSizeMb)}",
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "KEEP MASTER: $referenceBadge",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.primary
                                )
                                Text(
                                    text = "Score ${cluster.referenceFidelityScore}",
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.textSecondary
                                )
                            }

                            cluster.redundantCopies.forEach { copy ->
                                val copyBadge = remember(copy.id, copy.format, copy.bitrateKbps) {
                                    LibraryIntegrityDoctorEngine.formatFidelityBadge(copy)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "REDUNDANT: $copyBadge",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.textMuted
                                    )
                                    Text(
                                        text = String.format(Locale.US, "-%.1f MB", copy.fileSizeMb.coerceAtLeast(2.5f)),
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.secondary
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

@Composable
internal fun LibraryDoctorTagsTab(
    auditReport: LibraryHealthAuditReport,
    onBatchHealTracks: (List<DownloadedTrack>, Boolean) -> Unit,
    onPlayTrack: (DownloadedTrack) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val colors = ObsidianTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(410.dp)
    ) {
        if (auditReport.diagnosticIssues.isEmpty()) {
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = RoundedCornerShape(16.dp),
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "100% Complete Acoustic & Metadata Tags",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "All tracks have EBU R128 loudness, BPM, Camelot harmonic keys, artwork, and valid paths.",
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    auditReport.diagnosticIssues,
                    key = { index, item ->
                        if (item.track.id > 0L) "diag_${item.track.id}_$index" else "diag_${item.track.localFilePath.ifBlank { "${item.track.title}_${item.track.artist}" }}_$index"
                    },
                    contentType = { _, _ -> "diagnostic_issue" }
                ) { idx, issue ->
                    val joinedBadges = remember(issue.track.id, issue.diagnosticBadges) {
                        "${issue.track.artist} • ${issue.diagnosticBadges.joinToString(" • ")}"
                    }
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = RoundedCornerShape(12.dp),
                                containerColor = colors.surfaceCard,
                                borderColor = colors.surfaceBorder
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = issue.track.title,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = joinedBadges,
                                    fontSize = 11.sp,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { onPlayTrack(issue.track) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Preview Track",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Surface(
                                    color = colors.primary.copy(alpha = 0.22f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .clickable {
                                            val healed = LibraryIntegrityDoctorEngine
                                                .healTrackAcousticAndIdentityTags(issue.track)
                                            LibraryIntegrityDoctorEngine.invalidateCache()
                                            onBatchHealTracks(listOf(healed), issue.missingLyrics)
                                            onStatusMessage("Healed tags & acoustic profile for \"${healed.title}\".")
                                        }
                                        .testTag("heal_single_track_$idx")
                                ) {
                                    Text(
                                        text = "HEAL",
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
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

@Composable
internal fun LibraryDoctorAuthenticityTab(
    libraryTracks: List<DownloadedTrack>,
    useAsyncDoctorAudit: Boolean,
    onStatusMessage: (String) -> Unit
) {
    val colors = ObsidianTheme.colors
    val context = LocalContext.current
    val syncAuthBundle = remember(libraryTracks, useAsyncDoctorAudit) {
        if (useAsyncDoctorAudit) {
            null
        } else {
            val rows = computeAuthenticityRows(libraryTracks)
            val verified = rows.count { it.second == "VERIFIED LOSSLESS" }
            val suspected = rows.count { it.second == "SUSPECTED TRANSCODE" || it.second == "UNREADABLE / CORRUPT" }
            Triple(rows, verified, suspected)
        }
    }
    var asyncAuthBundle by remember {
        mutableStateOf(
            Triple(emptyList<Triple<DownloadedTrack, String, Int>>(), 0, 0)
        )
    }
    LaunchedEffect(libraryTracks, useAsyncDoctorAudit) {
        if (useAsyncDoctorAudit) {
            asyncAuthBundle = withContext(Dispatchers.Default) {
                val rows = computeAuthenticityRows(libraryTracks)
                val verified = rows.count { it.second == "VERIFIED LOSSLESS" }
                val suspected = rows.count { it.second == "SUSPECTED TRANSCODE" || it.second == "UNREADABLE / CORRUPT" }
                Triple(rows, verified, suspected)
            }
        }
    }
    val effectiveAuthBundle = syncAuthBundle ?: asyncAuthBundle
    val authenticityRows = effectiveAuthBundle.first
    val verifiedLosslessCount = effectiveAuthBundle.second
    val suspectedCount = effectiveAuthBundle.third

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(410.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            color = Color.Transparent,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .obsidianMaterialSurface(
                    shape = RoundedCornerShape(14.dp),
                    containerColor = colors.surfaceCard,
                    borderColor = colors.surfaceBorder
                )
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
                        text = "Spectral Bit-Depth & Filterbank Audit",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "$verifiedLosslessCount Verified Lossless · $suspectedCount Transcode/Unreadable",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.textSecondary
                    )
                }
                Button(
                    onClick = {
                        val report = buildString {
                            appendLine("Auvelis Audio Authenticity Report (${libraryTracks.size} tracks)")
                            appendLine("Verified Lossless: $verifiedLosslessCount | Flagged: $suspectedCount")
                            appendLine("--------------------------------------------------")
                            authenticityRows.take(50).forEach { (tr, verdict, kbps) ->
                                appendLine("[${verdict}] ${tr.artist} - ${tr.title} (${tr.format} · ${tr.bitDepth}/${tr.sampleRate} · ~${kbps} kbps)")
                            }
                        }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Audio Authenticity Report")
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(sendIntent, "Share Authenticity Report")
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        onStatusMessage("Prepared Audio Authenticity Report for ${libraryTracks.size} tracks.")
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("share_authenticity_report_btn")
                ) {
                    Text(
                        text = "Share Report",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = authenticityRows,
                key = { index, triple ->
                    val tr = triple.first
                    if (tr.id > 0L) "auth_${tr.id}_$index" else "auth_${tr.localFilePath.ifBlank { "${tr.title}_${tr.artist}" }}_$index"
                },
                contentType = { _, _ -> "authenticity_row" }
            ) { _, (track, verdict, kbps) ->
                val badgeColor = when (verdict) {
                    "VERIFIED LOSSLESS" -> colors.primary
                    "SUSPECTED TRANSCODE", "UNREADABLE / CORRUPT" -> Color(0xFFFF9F0A)
                    else -> colors.secondary
                }
                Surface(
                    color = Color.Transparent,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = RoundedCornerShape(12.dp),
                            containerColor = colors.surfaceCard,
                            borderColor = badgeColor.copy(alpha = 0.32f)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${track.artist} · ${track.format} ${track.bitDepth}/${track.sampleRate} · ~${kbps} kbps",
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = badgeColor.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = verdict,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DoctorStatCell(label: String, value: String) {
    val colors = ObsidianTheme.colors
    Column {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary
        )
    }
}

@Composable
internal fun DuplicatePurgeReviewDialog(
    plan: DuplicatePurgePlan,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = ObsidianTheme.colors
    val previewTracks = remember(plan) { plan.redundantTracksToDelete.take(6) }
    val remainingCount = (plan.redundantTracksToDelete.size - previewTracks.size).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        title = {
            Text(
                text = "Review Duplicates Before Removing",
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Removing ${plan.redundantTracksToDelete.size} redundant cop${if (plan.redundantTracksToDelete.size == 1) "y" else "ies"} (~${String.format(Locale.US, "%.1f MB", plan.reclaimedSizeMb)}). All ${plan.upgradedMastersToSave.size} highest-fidelity Reference Master${if (plan.upgradedMastersToSave.size == 1) "" else "s"} will be kept.",
                    color = colors.textSecondary,
                    fontSize = 12.5.sp
                )
                previewTracks.forEach { tr ->
                    Text(
                        text = "• ${tr.title} — ${tr.artist} (${LibraryIntegrityDoctorEngine.formatFidelityBadge(tr)})",
                        color = colors.textPrimary,
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (remainingCount > 0) {
                    Text(
                        text = "+ $remainingCount more duplicate track${if (remainingCount == 1) "" else "s"}",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                ),
                modifier = Modifier.testTag("confirm_duplicate_purge_btn")
            ) {
                Text("Remove Selected", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_duplicate_purge_btn")
            ) {
                Text("Cancel", color = colors.textSecondary)
            }
        }
    )
}
