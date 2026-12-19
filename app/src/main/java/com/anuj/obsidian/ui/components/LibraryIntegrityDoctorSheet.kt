package com.anuj.obsidian.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.DuplicatePurgePlan
import com.anuj.obsidian.data.repository.LibraryHealthAuditReport
import com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryIntegrityDoctorSheet(
    libraryTracks: List<DownloadedTrack>,
    onBatchHealTracks: (List<DownloadedTrack>, Boolean) -> Unit,
    onExecuteDuplicatePurge: (DuplicatePurgePlan) -> Unit,
    onPlayTrack: (DownloadedTrack) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Overview & Batch Healer, 1 = Duplicate Finder, 2 = Tag & Path Auditor, 3 = Authenticity
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val warmCachedReport = remember(libraryTracks, context) {
        LibraryIntegrityDoctorEngine.getCachedReportIfValid(libraryTracks, context)
    }
    var asyncAuditReport by remember {
        mutableStateOf(
            warmCachedReport ?: LibraryHealthAuditReport(
                totalTracks = libraryTracks.size,
                totalLibrarySizeMb = 0.0,
                healthScorePercent = 100,
                healthGradeBadge = "Scanning...",
                duplicateClusters = emptyList(),
                totalRedundantTracksCount = 0,
                reclaimableDuplicateMb = 0.0,
                tracksMissingAcousticTags = 0,
                tracksMissingLyrics = 0,
                tracksMissingArtwork = 0,
                tracksBrokenPathCount = 0,
                diagnosticIssues = emptyList()
            )
        )
    }
    LaunchedEffect(libraryTracks, context) {
        val cached = LibraryIntegrityDoctorEngine.getCachedReportIfValid(libraryTracks, context)
        if (cached != null) {
            asyncAuditReport = cached
        } else {
            asyncAuditReport = withContext(Dispatchers.IO) {
                LibraryIntegrityDoctorEngine.auditLibraryHealth(libraryTracks, context)
            }
        }
    }
    val auditReport = warmCachedReport ?: asyncAuditReport

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("library_integrity_doctor_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                            .background(colors.primary.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = "Library Integrity Doctor",
                            tint = colors.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Library Integrity Doctor",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${auditReport.totalTracks} Tracks • ${formatFixed(auditReport.totalLibrarySizeMb, 1)} MB • ${auditReport.healthGradeBadge}",
                            fontSize = 11.5.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_library_doctor_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Library Doctor",
                        tint = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 4-Mode Tab Bar (Health, Duplicates, Tags, Authenticity)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp14,
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                val tabs = remember(auditReport.duplicateClusters.size, auditReport.diagnosticIssues.size) {
                    listOf(
                        "Health",
                        "Dupes (${auditReport.duplicateClusters.size})",
                        "Tags (${auditReport.diagnosticIssues.size})",
                        "Authenticity"
                    )
                }
                tabs.forEachIndexed { idx, label ->
                    val selected = activeTab == idx
                    Surface(
                        color = if (selected) colors.primary else Color.Transparent,
                        shape = ObsidianShapes.Dp10,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { activeTab = idx }
                            .testTag("library_doctor_tab_$idx")
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) colors.onPrimary else colors.textSecondary,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 3.dp),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            statusMessage?.let { msg ->
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = colors.primary.copy(alpha = 0.18f),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (activeTab) {
                0 -> LibraryDoctorHealthTab(
                    libraryTracks = libraryTracks,
                    auditReport = auditReport,
                    onBatchHealTracks = onBatchHealTracks,
                    onExecuteDuplicatePurge = onExecuteDuplicatePurge,
                    onStatusMessage = { statusMessage = it }
                )

                1 -> LibraryDoctorDuplicatesTab(
                    auditReport = auditReport,
                    onExecuteDuplicatePurge = onExecuteDuplicatePurge,
                    onStatusMessage = { statusMessage = it }
                )

                2 -> LibraryDoctorTagsTab(
                    auditReport = auditReport,
                    onBatchHealTracks = onBatchHealTracks,
                    onPlayTrack = onPlayTrack,
                    onStatusMessage = { statusMessage = it }
                )

                else -> LibraryDoctorAuthenticityTab(
                    libraryTracks = libraryTracks,
                    useAsyncDoctorAudit = true,
                    onStatusMessage = { statusMessage = it }
                )
            }
        }
    }
}
