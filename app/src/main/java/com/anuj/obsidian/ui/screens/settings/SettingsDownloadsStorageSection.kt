package com.anuj.obsidian.ui.screens.settings

import androidx.compose.material3.MaterialTheme
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.AvailableAudioQualities
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.getActiveThemePalette

private val WarningAmber = androidx.compose.ui.graphics.Color(0xFFFFB74D)

private val FORMAT_OPTIONS = listOf("FLAC", "WAV", "MP3", "M4A")
private val DOWNLOAD_DEST_MODES = listOf(
    "APP_MUSIC" to "App Music",
    "SYSTEM_MUSIC" to "Music/Auvelis",
    "CUSTOM_FOLDER" to "Custom SAF"
)
private val FILENAME_PRESETS = listOf(
    "{artist} - {title}",
    "{title} - {artist}",
    "{album} - {title}",
    "{trackNumber}. {artist} - {title}"
)
private val AUTO_BACKUP_DATE_FORMAT = object : ThreadLocal<java.text.SimpleDateFormat>() {
    override fun initialValue(): java.text.SimpleDateFormat =
        java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
}

fun LazyListScope.settingsDownloadsStorageSection(
    settings: AppSettings,
    viewModel: ObsidianViewModel,
    context: Context,
    onManageFolders: () -> Unit,
    onOpenLibraryHealth: () -> Unit = {},
    downloadFolderPickerLauncher: ActivityResultLauncher<Uri?>,
    exportBackupLauncher: ActivityResultLauncher<String>,
    importBackupLauncher: ActivityResultLauncher<Array<String>>
) {
    item {
        val colors = ObsidianTheme.colors
        val activePalette = getActiveThemePalette(settings)

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsStudioSectionHeader(
                overline = "LOCAL ARCHIVE & FILE SYSTEM",
                title = "Storage, Downloads & SAF",
                subtitle = "Master FLAC output format, SAF directory linking & full library backups",
                icon = Icons.Default.Folder,
                badgeText = settings.downloadFormat.uppercase()
            )

            val settingsLocalTrackCount by remember(viewModel) {
                viewModel.tracks.map { it.size }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size)

            com.anuj.obsidian.ui.components.PermissionRecoveryBanner(
                viewModel = viewModel,
                localTrackCount = settingsLocalTrackCount,
                linkedMusicFolders = settings.linkedMusicFolders,
                showWhenEmptyOnlyIfMissingAccess = true
            )

            SettingsStudioCard(
                title = "Library Health & Integrity",
                subtitle = "Scan progress, unavailable files, missing artwork or tags & duplicate review",
                icon = Icons.Default.HealthAndSafety,
                accentColor = colors.primary
            ) {
                Text(
                    text = "Audit your entire music library for unreadable files, missing covers or ID3 tags, and duplicate candidates. You review every item before removing anything.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
                Button(
                    onClick = onOpenLibraryHealth,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_open_library_health_btn")
                ) {
                    Icon(Icons.Default.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Library Health", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            // 1. Downloaded Audio Customization Card
            SettingsStudioCard(
                title = "Downloaded Audio Mastering",
                subtitle = "Container encoding, filename template & metadata embedding",
                icon = Icons.Default.CloudDownload
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Output Audio Format",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FORMAT_OPTIONS.forEach { fmt ->
                            val isSel = settings.downloadFormat.equals(fmt, ignoreCase = true)
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 56.dp)
                                    .clip(ObsidianShapes.Dp10)
                                    .clickable { viewModel.updateDownloadFormat(fmt) }
                                    .testTag("download_format_$fmt"),
                                shape = ObsidianShapes.Dp10,
                                color = if (isSel) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSel) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = fmt,
                                        color = if (isSel) colors.primary else colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = when (fmt) {
                                            "FLAC" -> "16-bit"
                                            "WAV" -> "PCM"
                                            "MP3" -> "320k"
                                            else -> "AAC"
                                        },
                                        color = colors.textMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Filename Naming Format",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    OutlinedTextField(
                        value = settings.filenameFormat,
                        onValueChange = { viewModel.updateFilenamePattern(it) },
                        placeholder = { Text("{artist} - {title}", color = colors.textMuted) },
                        singleLine = true,
                        shape = ObsidianShapes.Dp10,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(
                            items = FILENAME_PRESETS,
                            key = { it },
                            contentType = { "filename_preset" }
                        ) { preset ->
                            Surface(
                                shape = ObsidianShapes.Dp8,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp8)
                                    .clickable { viewModel.updateFilenamePattern(preset) }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(
                                        text = preset,
                                        color = colors.primary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    val sampleName = settings.filenameFormat
                        .replace("{artist}", "The Weeknd")
                        .replace("{title}", "Blinding Lights")
                        .replace("{album}", "After Hours")
                        .replace("{trackNumber}", "01")
                    Text(
                        text = "Preview: $sampleName.${settings.downloadFormat.lowercase()}",
                        color = colors.goldAccent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Default Download Stream Quality",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    AvailableAudioQualities.forEach { quality ->
                        val isSelected = settings.audioQualityId == quality.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .clip(ObsidianShapes.Dp12)
                                .background(if (isSelected) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                                .border(
                                    0.75.dp,
                                    if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    ObsidianShapes.Dp12
                                )
                                .clickable { viewModel.updateQualitySetting(quality.id) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = quality.title,
                                    color = if (isSelected) colors.primary else colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = quality.description,
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            FormatChip(
                                text = if (quality.isLossless) "LOSSLESS" else "320 KBPS",
                                color = if (quality.isLossless) colors.goldAccent else colors.primary
                            )
                        }
                    }
                }

                SettingsStudioToggleRow(
                    title = "Embed Full Vorbis & ID3 Metadata",
                    description = "Writes cover art and lyrics into the audio file so other players read them",
                    checked = settings.embedLyrics,
                    onCheckedChange = { viewModel.toggleEmbedLyrics(it) }
                )

                SettingsStudioToggleRow(
                    title = "Generate Companion .LRC File",
                    description = "Saves synchronized timestamped lyrics for desktop audiophile players",
                    checked = settings.generateLrcFile,
                    onCheckedChange = { viewModel.toggleGenerateLrc(it) }
                )

                SettingsStudioToggleRow(
                    title = "Embed Max Resolution Cover Art",
                    description = "Fetches and embeds uncompressed high-res album art",
                    checked = settings.embedMaxCoverArt,
                    onCheckedChange = { viewModel.toggleEmbedMaxCoverArt(it) }
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Concurrent Download Streams (${settings.downloadConcurrentThreads})",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        (1..5).forEach { count ->
                            val isSelected = settings.downloadConcurrentThreads.coerceIn(1, 5) == count
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp10)
                                    .clickable { viewModel.setDownloadConcurrentThreads(count) }
                                    .testTag("download_threads_$count"),
                                shape = ObsidianShapes.Dp10,
                                color = if (isSelected) colors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "${count}x",
                                        color = if (isSelected) colors.primary else colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                SettingsStudioToggleRow(
                    title = "Wi-Fi Only Downloads",
                    description = "Block audio downloads when on cellular data to save mobile bandwidth",
                    checked = settings.downloadOverWifiOnly,
                    onCheckedChange = { viewModel.setDownloadOverWifiOnly(it) },
                    switchTestTag = "switch_download_wifi_only"
                )

                SettingsStudioToggleRow(
                    title = "Auto-Retry Failed Downloads",
                    description = "Automatically retry stream handshake once if a decentralized node drops",
                    checked = settings.autoRetryFailed,
                    onCheckedChange = { viewModel.setAutoRetryFailed(it) },
                    switchTestTag = "switch_download_auto_retry"
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Save Destination Mode",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DOWNLOAD_DEST_MODES.forEach { (modeKey, modeLabel) ->
                            val isSelected = settings.downloadDestinationMode == modeKey
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp10)
                                    .clickable {
                                        if (modeKey == "CUSTOM_FOLDER" && settings.customDownloadFolderUri.isBlank()) {
                                            downloadFolderPickerLauncher.launch(null)
                                        } else {
                                            viewModel.setDownloadDestinationMode(modeKey)
                                        }
                                    }
                                    .testTag("download_dest_$modeKey"),
                                shape = ObsidianShapes.Dp10,
                                color = if (isSelected) colors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSelected) colors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                                    Text(
                                        text = modeLabel,
                                        color = if (isSelected) colors.primary else colors.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Directories & SAF Folders Card
            SettingsStudioCard(
                title = "Storage Directories & SAF Folders",
                subtitle = "Configure target download path & direct SAF library folders",
                icon = Icons.Default.FolderOpen,
                accentColor = colors.goldAccent
            ) {
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Custom Song Download Directory",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (settings.customDownloadFolderUri.isNotBlank())
                                "Target Folder: ${settings.customDownloadFolderName}\nDownloaded master FLAC & audio files save directly into this directory."
                            else
                                "Target: Default Music Directory (${settings.storagePath})\nTap below to set a custom folder (e.g., SD card or custom lossless library).",
                            color = if (settings.customDownloadFolderUri.isNotBlank()) colors.goldAccent else colors.textSecondary,
                            fontSize = 11.5.sp
                        )

                        // SAF provider checks are Binder round-trips: never run them during composition.
                        val customSafAccessLost by androidx.compose.runtime.produceState(
                            initialValue = false,
                            key1 = settings.customDownloadFolderUri
                        ) {
                            value = if (settings.customDownloadFolderUri.isBlank()) {
                                false
                            } else {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching {
                                        val parsed = Uri.parse(settings.customDownloadFolderUri)
                                        val hasGrant = context.contentResolver.persistedUriPermissions.any {
                                            it.uri == parsed && it.isWritePermission
                                        }
                                        val doc = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, parsed)
                                        !hasGrant || doc == null || !doc.exists() || !doc.canWrite()
                                    }.getOrDefault(true)
                                }
                            }
                        }
                        if (customSafAccessLost) {
                            Surface(
                                shape = ObsidianShapes.Dp8,
                                color = WarningAmber.copy(alpha = 0.14f),
                                border = BorderStroke(0.75.dp, WarningAmber.copy(alpha = 0.30f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Folder access expired after reboot or reinstall. Tap \"Re-pick Folder\" below to restore download saving, or Reset to use Music/Auvelis.",
                                    color = WarningAmber,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { downloadFolderPickerLauncher.launch(null) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (customSafAccessLost) WarningAmber else colors.goldAccent,
                                    contentColor = computeContrastOnColor(if (customSafAccessLost) WarningAmber else colors.goldAccent)
                                ),
                                shape = ObsidianShapes.Dp10,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        customSafAccessLost -> "Re-pick Folder"
                                        settings.customDownloadFolderUri.isNotBlank() -> "Change Folder"
                                        else -> "Set Custom Folder"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp
                                )
                            }

                            if (settings.customDownloadFolderUri.isNotBlank()) {
                                Button(
                                    onClick = {
                                        viewModel.clearCustomDownloadFolder()
                                        Toast.makeText(context, "Reset to default Music directory", Toast.LENGTH_SHORT).show()
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                        contentColor = colors.textSecondary
                                    ),
                                    shape = ObsidianShapes.Dp10,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(text = "Reset", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        if (settings.customDownloadFolderUri.isBlank()) {
                            OutlinedTextField(
                                value = settings.storagePath,
                                onValueChange = { viewModel.updateStorageDirectory(it) },
                                label = { Text("Public Download Directory Path", fontSize = 11.sp) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                    focusedBorderColor = colors.primary,
                                    unfocusedLabelColor = colors.textSecondary,
                                    focusedLabelColor = colors.primary,
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary
                                ),
                                textStyle = TextStyle(fontSize = 11.5.sp)
                            )
                        }
                    }
                }

                // SAF & Music Source Folders
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val syncingFolders by viewModel.syncingFolders.collectAsStateWithLifecycle()
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Music Source Folders & Sync",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )

                        if (settings.linkedMusicFolders.isEmpty()) {
                            Text(
                                text = "Scanning all detected device folders automatically. Choose folders below to limit or sync specific directories.",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                        } else {
                            val persistedReadableUris = remember(settings.linkedMusicFolders) {
                                runCatching {
                                    context.contentResolver.persistedUriPermissions
                                        .filter { it.isReadPermission }
                                        .map { it.uri.toString() }
                                        .toSet()
                                }.getOrDefault(emptySet())
                            }
                            settings.linkedMusicFolders.forEach { folder ->
                                val normFolder = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(folder.first)
                                val isSyncingThis = syncingFolders.contains(normFolder)
                                val accessLost = folder.first.startsWith("content://") &&
                                    !persistedReadableUris.contains(folder.first)
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.FolderOpen,
                                            contentDescription = null,
                                            tint = if (accessLost) WarningAmber else colors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = folder.second,
                                                color = colors.textPrimary,
                                                fontSize = 13.sp
                                            )
                                            if (accessLost) {
                                                Text(
                                                    text = "Access lost — tap Re-pick Folder below to restore",
                                                    color = WarningAmber,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                viewModel.syncSpecificFolder(
                                                    folderUriOrPath = folder.first,
                                                    displayName = folder.second,
                                                    pruneMissing = true,
                                                    ensureLinked = false,
                                                    context = context
                                                ) { result ->
                                                    Toast.makeText(
                                                        context,
                                                        com.anuj.obsidian.ui.components.formatFolderSyncSummary(result),
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            },
                                            enabled = !isSyncingThis && !accessLost,
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            if (isSyncingThis) {
                                                CircularProgressIndicator(
                                                    color = colors.primary,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            } else {
                                                Icon(
                                                    Icons.Default.Sync,
                                                    contentDescription = "Sync ${folder.second}",
                                                    tint = colors.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                viewModel.removeLinkedMusicFolder(folder.first, context)
                                                Toast.makeText(context, "Folder removed", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Remove ${folder.second}", tint = ErrorRed, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }

                        val anyLinkedLost = remember(settings.linkedMusicFolders) {
                            runCatching {
                                val grants = context.contentResolver.persistedUriPermissions
                                    .filter { it.isReadPermission }
                                    .map { it.uri.toString() }
                                    .toSet()
                                settings.linkedMusicFolders.any { it.first.startsWith("content://") && !grants.contains(it.first) }
                            }.getOrDefault(false)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onManageFolders() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (anyLinkedLost) WarningAmber else colors.primary,
                                    contentColor = if (anyLinkedLost) computeContrastOnColor(WarningAmber) else colors.onPrimary
                                ),
                                shape = ObsidianShapes.Dp10,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (anyLinkedLost) "Re-pick Folders" else "Choose Folders",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    viewModel.syncSelectedFolders(
                                        folders = settings.linkedMusicFolders,
                                        pruneUnselectedTracks = settings.linkedMusicFolders.isNotEmpty(),
                                        context = context
                                    ) { results ->
                                        val added = results.sumOf { it.addedCount }
                                        val removed = results.sumOf { it.removedCount }
                                        Toast.makeText(
                                            context,
                                            "Synced folders: +$added added, $removed removed",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                shape = ObsidianShapes.Dp10,
                                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(imageVector = Icons.Default.Sync, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sync Now", fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                // Completed Downloads Queue
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .padding(14.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Completed Downloads Queue", color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("Clear completed history items from manager", color = colors.textSecondary, fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.clearCompletedDownloads()
                                Toast.makeText(context, "Completed download items cleared", Toast.LENGTH_SHORT).show()
                            },
                            shape = ObsidianShapes.Dp10,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear Queue", fontSize = 11.5.sp)
                        }
                    }
                }
            }

            // 3. Storage & Cache Cleanup Tool (Consolidated in Storage tab only)
            StorageCleanupToolSection(
                viewModel = viewModel,
                context = context,
                activePalette = activePalette
            )

            // 4. Library Backup & Export Card
            SettingsStudioCard(
                title = "Library Backup & Restore",
                subtitle = "Playlists, liked tracks, custom DSP presets & theme preferences",
                icon = Icons.Default.CloudUpload
            ) {
                Text(
                    text = "Export all your playlists, liked library tracks, custom DSP equalizer parameters, and theme preferences to a portable JSON backup file.",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val defaultFileName = "auvelis_backup_${System.currentTimeMillis() / 1000}.json"
                            exportBackupLauncher.launch(defaultFileName)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.primary,
                            contentColor = colors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp10,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(imageVector = Icons.Default.CloudUpload, contentDescription = "Export Backup", modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export Backup", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }

                    Button(
                        onClick = {
                            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                            contentColor = colors.textPrimary
                        ),
                        shape = ObsidianShapes.Dp10,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(imageVector = Icons.Default.CloudDownload, contentDescription = "Restore Backup", tint = colors.goldAccent, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Restore Backup", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }

                val autoBackupDescription = remember(settings.lastAutoBackupTimestamp) {
                    if (settings.lastAutoBackupTimestamp > 0L) {
                        val fmt = AUTO_BACKUP_DATE_FORMAT.get()
                            ?: java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
                        "Automatically snapshots playlists, smart rules, favorites & DSP settings weekly (Last: ${fmt.format(java.util.Date(settings.lastAutoBackupTimestamp))})"
                    } else {
                        "Automatically snapshots playlists, smart rules, favorites & DSP settings weekly to internal backup storage"
                    }
                }
                SettingsStudioToggleRow(
                    title = "Scheduled Weekly Auto-Backup",
                    description = autoBackupDescription,
                    checked = settings.scheduledAutoBackupEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setScheduledAutoBackupEnabled(enabled)
                    },
                    switchTestTag = "switch_scheduled_auto_backup"
                )

                OutlinedButton(
                    onClick = {
                        viewModel.triggerImmediateAutoBackup()
                    },
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_backup_now_internal")
                ) {
                    Text("Run Snapshot Auto-Backup Now", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
