package com.anuj.obsidian.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.util.MusicAccessStatus
import com.anuj.obsidian.util.ObsidianPermissionHelper

/**
 * Self-healing music access & permission recovery banner.
 * Automatically re-checks Android runtime media permission and persisted SAF folder grants
 * on ON_RESUME, guiding the user to restore access or scan a music folder if Android revokes it.
 */
@Composable
fun PermissionRecoveryBanner(
    viewModel: ObsidianViewModel,
    localTrackCount: Int,
    linkedMusicFolders: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    showWhenEmptyOnlyIfMissingAccess: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var resumeTick by remember { mutableIntStateOf(0) }
    var deniedInSession by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Offload ContentResolver.persistedUriPermissions & SharedPreferences inspection off the UI thread.
    // Initialize to null so READY libraries never flicker or block composition.
    var accessReport by remember { mutableStateOf<com.anuj.obsidian.util.MusicAccessReport?>(null) }
    LaunchedEffect(context, linkedMusicFolders, localTrackCount, resumeTick) {
        accessReport = withContext(Dispatchers.IO) {
            ObsidianPermissionHelper.inspectMusicAccess(
                context = context,
                linkedMusicFolders = linkedMusicFolders,
                localTrackCount = localTrackCount
            )
        }
    }

    val resolvedReport = accessReport ?: return
    val shouldHide = resolvedReport.status == MusicAccessStatus.READY ||
        (showWhenEmptyOnlyIfMissingAccess && resolvedReport.status == MusicAccessStatus.NO_LIBRARY_SCANNED)
    if (shouldHide) return

    PermissionRecoveryBannerBody(
        viewModel = viewModel,
        accessReport = resolvedReport,
        deniedInSession = deniedInSession,
        onDeniedInSessionChange = { deniedInSession = it },
        onBumpResumeTick = { resumeTick++ },
        modifier = modifier
    )
}

@Composable
private fun PermissionRecoveryBannerBody(
    viewModel: ObsidianViewModel,
    accessReport: com.anuj.obsidian.util.MusicAccessReport,
    deniedInSession: Boolean,
    onDeniedInSessionChange: (Boolean) -> Unit,
    onBumpResumeTick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = ObsidianTheme.colors
    val extractionStatus by viewModel.libraryExtractionStatus.collectAsStateWithLifecycle()

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            ObsidianPermissionHelper.markMediaPermissionGranted(context)
            onDeniedInSessionChange(false)
            onBumpResumeTick()
            viewModel.rescanLibrary(context) { found ->
                Toast.makeText(
                    context,
                    "Music access restored — found $found track${if (found == 1) "" else "s"}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            onDeniedInSessionChange(true)
            onBumpResumeTick()
        }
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
            }.getOrNull().orEmpty().ifBlank { "Music Folder" }
            viewModel.addLinkedMusicFolder(treeUri.toString(), displayName, context) { found ->
                Toast.makeText(
                    context,
                    "Linked \"$displayName\" ($found track${if (found == 1) "" else "s"})",
                    Toast.LENGTH_SHORT
                ).show()
                onBumpResumeTick()
            }
        }
    }

    val isRevokedWarning = accessReport.status == MusicAccessStatus.MEDIA_PERMISSION_REVOKED ||
        accessReport.status == MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED
    val accent = if (isRevokedWarning) WarningAmber else colors.primary

    val title = when (accessReport.status) {
        MusicAccessStatus.MEDIA_PERMISSION_REVOKED -> "Music Access Was Revoked by Android"
        MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED -> "Folder Access Expired"
        MusicAccessStatus.NEEDS_INITIAL_ACCESS -> "Grant Music Access to Build Your Library"
        MusicAccessStatus.NO_LIBRARY_SCANNED -> "Scan Your Music Library"
        MusicAccessStatus.READY -> ""
    }

    val description = when (accessReport.status) {
        MusicAccessStatus.MEDIA_PERMISSION_REVOKED ->
            "Android turned off music permission (for example after inactivity or a settings change). Restore access or pick a folder to resume offline playback."
        MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED -> {
            val names = accessReport.revokedSafFolders.joinToString(", ") { it.second }.ifBlank { "your music folder" }
            "Android revoked folder access for $names. Re-link the folder to restore playback without losing playlists."
        }
        MusicAccessStatus.NEEDS_INITIAL_ACCESS ->
            "Allow music access to scan your device automatically, or pick a specific music folder directly."
        MusicAccessStatus.NO_LIBRARY_SCANNED ->
            "Music access is active, but no local tracks are indexed yet. Run a scan or choose a music folder."
        MusicAccessStatus.READY -> ""
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        shape = ObsidianShapes.Dp16,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("permission_recovery_banner")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (isRevokedWarning) Icons.Default.Warning else Icons.Default.LockOpen,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = description,
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }

            if (extractionStatus.isExtracting) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (extractionStatus.totalCount > 0) {
                        LinearProgressIndicator(
                            progress = {
                                (extractionStatus.processedCount.toFloat() / extractionStatus.totalCount.toFloat())
                                    .coerceIn(0f, 1f)
                            },
                            color = accent,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(ObsidianShapes.Dp4)
                        )
                    } else {
                        LinearProgressIndicator(
                            color = accent,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(ObsidianShapes.Dp4)
                        )
                    }
                    Text(
                        text = extractionStatus.currentLabel.ifBlank { extractionStatus.phase },
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (accessReport.status) {
                    MusicAccessStatus.SAF_FOLDER_ACCESS_REVOKED -> {
                        Button(
                            onClick = { folderPickerLauncher.launch(null) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accent,
                                contentColor = computeContrastOnColor(accent)
                            ),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("recovery_relink_folder_btn")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Re-link Folder", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    MusicAccessStatus.NO_LIBRARY_SCANNED -> {
                        Button(
                            onClick = { viewModel.rescanLibrary(context) },
                            enabled = !extractionStatus.isExtracting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            ),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("recovery_scan_device_btn")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan Device", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            enabled = !extractionStatus.isExtracting,
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("recovery_pick_folder_btn")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan Folder", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    else -> {
                        Button(
                            onClick = {
                                if (deniedInSession) {
                                    runCatching {
                                        context.startActivity(ObsidianPermissionHelper.createAppSettingsIntent(context))
                                    }
                                } else {
                                    mediaPermissionLauncher.launch(ObsidianPermissionHelper.mediaReadPermission())
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accent,
                                contentColor = computeContrastOnColor(accent)
                            ),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("recovery_grant_access_btn")
                        ) {
                            Icon(
                                imageVector = if (deniedInSession) Icons.Default.Settings else Icons.Default.LockOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    deniedInSession -> "Open App Settings"
                                    isRevokedWarning -> "Restore Access"
                                    else -> "Grant Access"
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("recovery_pick_folder_btn")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pick Folder", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (isRevokedWarning && accessReport.status == MusicAccessStatus.MEDIA_PERMISSION_REVOKED && !deniedInSession) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(ObsidianPermissionHelper.createAppSettingsIntent(context))
                        }
                    },
                    border = BorderStroke(0.75.dp, accent.copy(alpha = 0.30f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = accent.copy(alpha = 0.16f),
                        contentColor = accent
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("recovery_open_settings_btn")
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Fix in Android App Settings", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
