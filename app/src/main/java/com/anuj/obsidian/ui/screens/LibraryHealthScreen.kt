package com.anuj.obsidian.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.repository.LibraryExtractionStatus
import com.anuj.obsidian.data.repository.LibraryHealthAuditReport
import com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal enum class LibraryHealthTab(val label: String) {
    OVERVIEW("Overview"),
    UNAVAILABLE("Unavailable"),
    ART_AND_TAGS("Art & Tags"),
    DUPLICATES("Duplicates")
}

@Composable
fun LibraryHealthScreen(
    viewModel: ObsidianViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val extractionStatus by viewModel.libraryExtractionStatus.collectAsStateWithLifecycle()

    var activeTab by remember { mutableStateOf(LibraryHealthTab.OVERVIEW) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var auditRefreshNonce by remember { mutableStateOf(0) }
    val initialCachedReport = remember(tracks, context) {
        LibraryIntegrityDoctorEngine.getCachedReportIfValid(tracks, context)
    }
    var isAuditing by remember { mutableStateOf(initialCachedReport == null) }
    var auditReport by remember {
        mutableStateOf(
            initialCachedReport ?: LibraryHealthAuditReport(
                totalTracks = tracks.size,
                totalLibrarySizeMb = 0.0,
                healthScorePercent = 100,
                healthGradeBadge = "AUDITING LIBRARY...",
                duplicateClusters = emptyList(),
                totalRedundantTracksCount = 0,
                reclaimableDuplicateMb = 0.0,
                tracksMissingAcousticTags = 0,
                tracksMissingLyrics = 0,
                tracksMissingArtwork = 0,
                tracksBrokenPathCount = 0,
                diagnosticIssues = emptyList(),
                tracksMissingIdentityTags = 0
            )
        )
    }

    LaunchedEffect(tracks, auditRefreshNonce, extractionStatus.isExtracting) {
        if (extractionStatus.isExtracting) return@LaunchedEffect
        val warm = LibraryIntegrityDoctorEngine.getCachedReportIfValid(tracks, context)
        if (warm != null) {
            auditReport = warm
            isAuditing = false
            return@LaunchedEffect
        }
        isAuditing = true
        auditReport = withContext(Dispatchers.IO) {
            LibraryIntegrityDoctorEngine.auditLibraryHealth(tracks, context)
        }
        isAuditing = false
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = runCatching {
                DocumentFile.fromTreeUri(context, treeUri)?.name
            }.getOrNull().orEmpty().ifBlank { "Selected Music Folder" }
            viewModel.addLinkedMusicFolder(treeUri.toString(), displayName, context) { found ->
                statusBanner = "Scanned \"$displayName\" — indexed $found track${if (found == 1) "" else "s"}."
                LibraryIntegrityDoctorEngine.invalidateCache()
                auditRefreshNonce++
            }
        }
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("library_health_back_btn")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Library Health",
                    color = colors.textPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = if (isAuditing) {
                        "Checking files, artwork, tags & duplicates…"
                    } else {
                        "${auditReport.totalTracks} tracks · ${formatFixed(auditReport.totalLibrarySizeMb, 1)} MB · Score ${auditReport.healthScorePercent}%"
                    },
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = {
                    LibraryIntegrityDoctorEngine.invalidateCache()
                    viewModel.rescanLibrary(context) { scanned ->
                        statusBanner = "Library rescan finished ($scanned track${if (scanned == 1) "" else "s"} verified)."
                        auditRefreshNonce++
                    }
                },
                enabled = !extractionStatus.isExtracting,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("library_health_rescan_btn")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Rescan library",
                    tint = if (extractionStatus.isExtracting) colors.textMuted else colors.primary
                )
            }
        }

        // Live Scan Progress & Quick Scan Controls Card
        LibraryHealthScanProgressCard(
            extractionStatus = extractionStatus,
            isAuditing = isAuditing,
            totalTracks = auditReport.totalTracks,
            healthScorePercent = auditReport.healthScorePercent,
            onScanDevice = {
                LibraryIntegrityDoctorEngine.invalidateCache()
                viewModel.rescanLibrary(context) { scanned ->
                    statusBanner = "Device music scan complete ($scanned track${if (scanned == 1) "" else "s"})."
                    auditRefreshNonce++
                }
            },
            onPickFolder = { folderPickerLauncher.launch(null) },
            modifier = Modifier.padding(horizontal = 16.dp)
        )

        statusBanner?.let { msg ->
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = colors.primary.copy(alpha = 0.14f),
                shape = ObsidianShapes.Dp12,
                border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.30f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    text = msg,
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4 Accessible Review Tabs (>= 48dp height)
        val tabCounts = remember(auditReport) {
            mapOf(
                LibraryHealthTab.OVERVIEW to null,
                LibraryHealthTab.UNAVAILABLE to auditReport.tracksBrokenPathCount,
                LibraryHealthTab.ART_AND_TAGS to (auditReport.tracksMissingArtwork + auditReport.tracksMissingIdentityTags),
                LibraryHealthTab.DUPLICATES to auditReport.totalRedundantTracksCount
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(LibraryHealthTab.entries, key = { it.name }, contentType = { "health_tab" }) { tab ->
                val isSelected = activeTab == tab
                val badgeCount = tabCounts[tab]
                val labelText = if (badgeCount != null && badgeCount > 0) {
                    "${tab.label} ($badgeCount)"
                } else {
                    tab.label
                }
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = if (isSelected) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(
                        0.75.dp,
                        if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(ObsidianShapes.Dp14)
                        .semantics {
                            selected = isSelected
                            contentDescription = "$labelText tab"
                        }
                        .clickable(role = Role.Tab) { activeTab = tab }
                        .testTag("library_health_tab_${tab.name.lowercase(Locale.ROOT)}")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = labelText,
                            color = if (isSelected) colors.primary else colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (activeTab) {
                LibraryHealthTab.OVERVIEW -> LibraryHealthOverviewTab(
                    auditReport = auditReport,
                    onJumpToTab = { activeTab = it },
                    onBatchHealMissingTags = {
                        scope.launch {
                            val healed = withContext(Dispatchers.Default) {
                                tracks.mapNotNull { track ->
                                    val updated = LibraryIntegrityDoctorEngine.healTrackAcousticAndIdentityTags(track)
                                    if (updated != track) updated else null
                                }
                            }
                            if (healed.isEmpty()) {
                                statusBanner = "All acoustic and identity tags are already complete."
                            } else {
                                LibraryIntegrityDoctorEngine.invalidateCache()
                                viewModel.batchHealTracksFromDoctor(healed, fetchMissingLyrics = true)
                                statusBanner = "Enriched acoustic & identity tags for ${healed.size} track${if (healed.size == 1) "" else "s"}."
                                auditRefreshNonce++
                            }
                        }
                    }
                )

                LibraryHealthTab.UNAVAILABLE -> LibraryHealthUnavailableTab(
                    unavailableTracks = auditReport.unavailableTracks,
                    onRescanFiles = {
                        LibraryIntegrityDoctorEngine.invalidateCache()
                        viewModel.rescanLibrary(context) {
                            auditRefreshNonce++
                        }
                    },
                    onConfirmRemoveSelected = { selectedTracks ->
                        viewModel.removeTracksFromLibrary(selectedTracks) { removed ->
                            statusBanner = "Removed $removed unavailable entr${if (removed == 1) "y" else "ies"} from library."
                            auditRefreshNonce++
                        }
                    }
                )

                LibraryHealthTab.ART_AND_TAGS -> LibraryHealthArtAndTagsTab(
                    diagnosticIssues = auditReport.diagnosticIssues,
                    onEditTags = { track -> viewModel.openTagInspector(track) },
                    onPlayTrack = { track -> viewModel.playTrackFromList(track, tracks) },
                    onHealSingleTrack = { track, fetchLyrics ->
                        val healed = LibraryIntegrityDoctorEngine.healTrackAcousticAndIdentityTags(track)
                        LibraryIntegrityDoctorEngine.invalidateCache()
                        viewModel.batchHealTracksFromDoctor(listOf(healed), fetchLyrics)
                        Toast.makeText(context, "Healed tags for \"${healed.title}\"", Toast.LENGTH_SHORT).show()
                        auditRefreshNonce++
                    }
                )

                LibraryHealthTab.DUPLICATES -> LibraryHealthDuplicatesTab(
                    clusters = auditReport.duplicateClusters,
                    onConfirmRemoveSelected = { selectedPlan ->
                        LibraryIntegrityDoctorEngine.invalidateCache()
                        viewModel.executeDuplicatePurgePlan(selectedPlan)
                        statusBanner = "Removed ${selectedPlan.redundantTracksToDelete.size} duplicate cop${if (selectedPlan.redundantTracksToDelete.size == 1) "y" else "ies"} (~${formatFixed(selectedPlan.reclaimedSizeMb, 1)} MB reclaimed)."
                        auditRefreshNonce++
                    }
                )
            }
        }
    }
}

@Composable
private fun LibraryHealthScanProgressCard(
    extractionStatus: LibraryExtractionStatus,
    isAuditing: Boolean,
    totalTracks: Int,
    healthScorePercent: Int,
    onScanDevice: () -> Unit,
    onPickFolder: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    Surface(
        color = if (extractionStatus.isExtracting) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        shape = ObsidianShapes.Dp16,
        border = BorderStroke(0.75.dp, if (extractionStatus.isExtracting) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        imageVector = Icons.Default.HealthAndSafety,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = when {
                            extractionStatus.isExtracting -> extractionStatus.phase.ifBlank { "Scanning music library…" }
                            isAuditing -> "Auditing file & tag integrity…"
                            else -> "Scan Status: Up to Date"
                        },
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (extractionStatus.isExtracting && extractionStatus.totalCount > 0) {
                    Text(
                        text = "${extractionStatus.processedCount}/${extractionStatus.totalCount}",
                        color = colors.primary,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                } else if (!isAuditing) {
                    Text(
                        text = "$healthScorePercent%",
                        color = colors.primary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            if (extractionStatus.isExtracting || isAuditing) {
                if (extractionStatus.isExtracting && extractionStatus.totalCount > 0) {
                    val progress = (extractionStatus.processedCount.toFloat() / extractionStatus.totalCount.toFloat())
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        color = colors.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(ObsidianShapes.Dp4)
                    )
                } else {
                    LinearProgressIndicator(
                        color = colors.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(ObsidianShapes.Dp4)
                    )
                }
                if (extractionStatus.currentLabel.isNotBlank()) {
                    Text(
                        text = extractionStatus.currentLabel,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = "$totalTracks track${if (totalTracks == 1) "" else "s"} indexed. Review issues below — nothing is removed without your confirmation.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onScanDevice,
                    enabled = !extractionStatus.isExtracting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("library_health_scan_device_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Scan Library", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onPickFolder,
                    enabled = !extractionStatus.isExtracting,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("library_health_scan_folder_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Scan Folder", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
