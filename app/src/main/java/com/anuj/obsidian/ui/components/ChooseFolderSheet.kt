package com.anuj.obsidian.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.repository.FolderSyncResult
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.anuj.obsidian.ui.components.mornye.MornyeTextField
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

internal fun formatFolderSyncSummary(result: FolderSyncResult): String {
    if (!result.isComplete) {
        val reason = result.errorMessage?.takeIf { it.isNotBlank() } ?: "Could not read all items"
        return if (result.hasChanges) {
            val parts = buildList {
                if (result.addedCount > 0) add("+${result.addedCount} added")
                if (result.updatedCount > 0) add("${result.updatedCount} updated")
                if (result.removedCount > 0) add("${result.removedCount} removed")
            }
            "Partial sync for ${result.folderName} (${parts.joinToString(", ")}): $reason"
        } else {
            "Sync incomplete for ${result.folderName}: $reason"
        }
    }
    return if (result.hasChanges) {
        val parts = buildList {
            if (result.addedCount > 0) add("+${result.addedCount} added")
            if (result.updatedCount > 0) add("${result.updatedCount} updated")
            if (result.removedCount > 0) add("${result.removedCount} removed")
        }
        "Synced ${result.folderName}: ${parts.joinToString(", ")}"
    } else {
        "${result.folderName} is up to date (${result.totalTracksInFolder} songs)"
    }
}

private val ChooseFolderRemoveTint = Color(0xFFFF5252)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChooseFolderSheet(
    viewModel: ObsidianViewModel,
    onDismiss: () -> Unit,
    onOpenFolderExplorer: () -> Unit
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    val linkedMusicFolders by remember(viewModel) {
        viewModel.settings.map { it.linkedMusicFolders }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.linkedMusicFolders)
    val hiddenLibraryFolders by remember(viewModel) {
        viewModel.settings.map { it.hiddenLibraryFolders }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.settings.value.hiddenLibraryFolders)
    val syncingFolders by viewModel.syncingFolders.collectAsStateWithLifecycle()

    var draftSelection by remember {
        mutableStateOf(linkedMusicFolders.distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) })
    }
    LaunchedEffect(linkedMusicFolders) {
        draftSelection = linkedMusicFolders.distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
    }

    var availableFolders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isIndexingCustomFolder by remember { mutableStateOf(false) }
    var isApplyingSelection by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var lastSyncBanner by remember { mutableStateOf<String?>(null) }

    // SAF Document Tree Folder Picker
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            isIndexingCustomFolder = true
            Toast.makeText(context, "Syncing selected directory...", Toast.LENGTH_SHORT).show()
            viewModel.syncSpecificFolder(
                folderUriOrPath = treeUri.toString(),
                pruneMissing = true,
                ensureLinked = true,
                context = context
            ) { result ->
                isIndexingCustomFolder = false
                val msg = formatFolderSyncSummary(result)
                lastSyncBanner = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        availableFolders = viewModel.getAvailableAudioFolders()
        isLoading = false
    }

    val selectedNormSet = remember(draftSelection) {
        draftSelection.mapTo(HashSet(draftSelection.size.coerceAtLeast(4))) {
            LibraryScannerRepository.normalizeFolderIdentifier(it.first)
        }
    }
    val availableNormSet = remember(availableFolders) {
        availableFolders.mapTo(HashSet(availableFolders.size.coerceAtLeast(4))) {
            LibraryScannerRepository.normalizeFolderIdentifier(it.first)
        }
    }

    val customOrExternalLinked = remember(draftSelection, availableNormSet, searchQuery) {
        val q = searchQuery.trim()
        draftSelection.filter { (rawUri, name) ->
            val norm = LibraryScannerRepository.normalizeFolderIdentifier(rawUri)
            val isNotInDetected = !availableNormSet.contains(norm)
            val matchesQuery = q.isBlank() || name.contains(q, ignoreCase = true) || norm.contains(q, ignoreCase = true)
            isNotInDetected && matchesQuery
        }
    }

    val filteredAvailableFolders = remember(availableFolders, searchQuery) {
        val q = searchQuery.trim()
        val mapped = availableFolders.map { (path, count) ->
            Triple(
                LibraryScannerRepository.normalizeFolderIdentifier(path),
                LibraryScannerRepository.extractFolderDisplayName(path),
                count
            )
        }
        if (q.isBlank()) mapped
        else mapped.filter { (path, displayName, _) ->
            displayName.contains(q, ignoreCase = true) || path.contains(q, ignoreCase = true)
        }
    }

    MornyeModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        dragHandle = {
            MornyeSurface(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 38.dp, height = 4.dp),
                shape = CircleShape,
                color = appColors.surfaceBorder
            ) {}
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("choose_folder_sheet")
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "FOLDER SOURCES & SYNC",
                        color = appColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.4.sp
                    )
                    Text(
                        text = "Select & Sync Folders",
                        color = appColors.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                MornyeIconButton(
                    onClick = {
                        isLoading = true
                        scope.launch {
                            availableFolders = viewModel.getAvailableAudioFolders()
                            isLoading = false
                        }
                    },
                    modifier = Modifier.size(48.dp).testTag("choose_folder_refresh_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Folder List", tint = appColors.primary)
                }

                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp).testTag("choose_folder_close_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = appColors.textSecondary)
                }
            }

            Text(
                text = if (draftSelection.isEmpty()) {
                    "All device folders are included. Tap Sync to rescan, or tap the eye icon to show/hide a folder in your Library."
                } else {
                    "${draftSelection.size} folder(s) selected for sync. Tap the eye icon on any folder to show or hide it in Library."
                },
                color = appColors.textSecondary,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            if (hiddenLibraryFolders.isNotEmpty()) {
                MornyeSurface(
                    shape = ObsidianShapes.Dp10,
                    color = appColors.surfaceElevated,
                    border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("choose_folder_hidden_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${hiddenLibraryFolders.size} folder(s) hidden from Library",
                            color = appColors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        MornyeTextButton(
                            onClick = { viewModel.showAllHiddenFolders() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) {
                            Text("Show All", color = appColors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (!lastSyncBanner.isNullOrBlank()) {
                MornyeSurface(
                    shape = ObsidianShapes.Dp10,
                    color = appColors.primary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("choose_folder_sync_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastSyncBanner.orEmpty(),
                            color = appColors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Action Buttons Strip: System Picker & Full Explorer
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MornyeButton(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("choose_folder_custom_saf_button"),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.AddCircleOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isIndexingCustomFolder) "Syncing..." else "+ Custom Folder",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        maxLines = 1
                    )
                }

                MornyeOutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenFolderExplorer()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("choose_folder_explorer_button"),
                    shape = ObsidianShapes.Dp10,
                    border = BorderStroke(1.dp, appColors.surfaceBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = appColors.textPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Browse Hierarchy",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Quick Search Filter
            MornyeTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search folders...", fontSize = 12.5.sp, color = appColors.textMuted) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        MornyeIconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear Search", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = ObsidianShapes.Dp10,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = appColors.surfaceBorder,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary,
                    focusedContainerColor = appColors.surfaceElevated,
                    unfocusedContainerColor = appColors.surfaceElevated
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("choose_folder_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Select All / All Auto Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "FOLDERS (${filteredAvailableFolders.size + customOrExternalLinked.size})",
                    color = appColors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Select All",
                        color = appColors.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable {
                                val merged = (customOrExternalLinked + availableFolders.map {
                                    LibraryScannerRepository.normalizeFolderIdentifier(it.first) to
                                        LibraryScannerRepository.extractFolderDisplayName(it.first)
                                }).distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
                                draftSelection = merged
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                            .testTag("choose_folder_select_all_button")
                    )
                    Text(text = "•", color = appColors.textMuted, fontSize = 12.sp)
                    Text(
                        text = "All Folders",
                        color = appColors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable { draftSelection = emptyList() }
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                            .testTag("choose_folder_clear_all_button")
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MornyeCircularProgress(color = appColors.primary, modifier = Modifier.size(32.dp))
                }
            } else if (filteredAvailableFolders.isEmpty() && customOrExternalLinked.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (searchQuery.isBlank()) "No default audio folders detected" else "No matching folders",
                            color = appColors.textSecondary,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        MornyeTextButton(onClick = { folderPickerLauncher.launch(null) }) {
                            Text("Pick folder from Storage", color = appColors.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (customOrExternalLinked.isNotEmpty()) {
                        itemsIndexed(
                            items = customOrExternalLinked,
                            key = { index, linked -> "linked_${linked.first}_$index" },
                            contentType = { _, _ -> "linked_folder" }
                        ) { _, linked ->
                            val normUri = LibraryScannerRepository.normalizeFolderIdentifier(linked.first)
                            val isSaf = normUri.startsWith("content://")
                            val displayName = linked.second.ifBlank { LibraryScannerRepository.extractFolderDisplayName(normUri) }
                            val isSyncingThis = syncingFolders.contains(normUri)
                            val isHiddenThis = com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows.isFolderHidden(
                                normUri,
                                hiddenLibraryFolders
                            )

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = ObsidianShapes.Dp10,
                                        containerColor = appColors.surfaceElevated,
                                        elevated = !isHiddenThis,
                                        accentTint = if (isHiddenThis) null else appColors.primary,
                                        accentBlend = if (isHiddenThis) 0f else 0.14f,
                                        borderColor = if (isHiddenThis) appColors.surfaceBorder else appColors.primary.copy(alpha = 0.45f)
                                    ),
                                shape = ObsidianShapes.Dp10,
                                color = Color.Transparent
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isSaf) Icons.Default.FolderSpecial else Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = if (isHiddenThis) appColors.textMuted else appColors.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = displayName,
                                            color = if (isHiddenThis) appColors.textMuted else appColors.textPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                if (isHiddenThis) append("Hidden • ")
                                                append(if (isSaf) "Linked Storage Tree" else normUri)
                                            },
                                            color = appColors.textSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    MornyeIconButton(
                                        onClick = { viewModel.toggleFolderVisibility(normUri) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("choose_folder_visibility_btn_$displayName")
                                    ) {
                                        Icon(
                                            imageVector = if (isHiddenThis) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (isHiddenThis) "Show $displayName in Library" else "Hide $displayName from Library",
                                            tint = if (isHiddenThis) appColors.textMuted else appColors.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    MornyeIconButton(
                                        onClick = {
                                            viewModel.syncSpecificFolder(
                                                folderUriOrPath = normUri,
                                                displayName = displayName,
                                                pruneMissing = true,
                                                ensureLinked = false,
                                                context = context
                                            ) { result ->
                                                val msg = formatFolderSyncSummary(result)
                                                lastSyncBanner = msg
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        enabled = !isSyncingThis,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        if (isSyncingThis) {
                                            MornyeCircularProgress(
                                                color = appColors.primary,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Sync,
                                                contentDescription = "Sync $displayName",
                                                tint = appColors.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    MornyeIconButton(
                                        onClick = {
                                            draftSelection = draftSelection.filterNot {
                                                LibraryScannerRepository.normalizeFolderIdentifier(it.first) == normUri
                                            }
                                            viewModel.removeLinkedMusicFolder(normUri, context)
                                        },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove $displayName",
                                            tint = ChooseFolderRemoveTint,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Detected device folders
                    itemsIndexed(
                        items = filteredAvailableFolders,
                        key = { index, folder -> "avail_${folder.first}_$index" },
                        contentType = { _, _ -> "available_folder" }
                    ) { _, (normPath, displayName, songCount) ->
                        val isSelected = selectedNormSet.contains(normPath)
                        val isSyncingThis = syncingFolders.contains(normPath)
                        val isHiddenThis = com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows.isFolderHidden(
                            normPath,
                            hiddenLibraryFolders
                        )

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = ObsidianShapes.Dp10,
                                    containerColor = appColors.surfaceElevated,
                                    elevated = isSelected && !isHiddenThis,
                                    accentTint = if (isSelected && !isHiddenThis) appColors.primary else null,
                                    accentBlend = if (isSelected && !isHiddenThis) 0.14f else 0f,
                                    borderColor = if (isSelected) appColors.primary.copy(alpha = 0.45f) else null
                                )
                                .clickable {
                                    draftSelection = if (isSelected) {
                                        draftSelection.filterNot {
                                            LibraryScannerRepository.normalizeFolderIdentifier(it.first) == normPath
                                        }
                                    } else {
                                        (draftSelection + (normPath to displayName))
                                            .distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
                                    }
                                }
                                .testTag("choose_folder_row_$displayName"),
                            shape = ObsidianShapes.Dp10,
                            color = Color.Transparent,
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = if (isHiddenThis) appColors.textMuted else if (isSelected) appColors.primary else appColors.textMuted,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = displayName,
                                        color = if (isHiddenThis) appColors.textMuted else appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isHiddenThis) "Hidden from Library • $songCount songs • $normPath" else "$songCount songs • $normPath",
                                        color = appColors.textSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                MornyeIconButton(
                                    onClick = { viewModel.toggleFolderVisibility(normPath) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("choose_folder_visibility_btn_$displayName")
                                ) {
                                    Icon(
                                        imageVector = if (isHiddenThis) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (isHiddenThis) "Show $displayName in Library" else "Hide $displayName from Library",
                                        tint = if (isHiddenThis) appColors.textMuted else appColors.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                MornyeIconButton(
                                    onClick = {
                                        viewModel.syncSpecificFolder(
                                            folderUriOrPath = normPath,
                                            displayName = displayName,
                                            pruneMissing = true,
                                            ensureLinked = false,
                                            context = context
                                        ) { result ->
                                            val msg = formatFolderSyncSummary(result)
                                            lastSyncBanner = msg
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            scope.launch {
                                                availableFolders = viewModel.getAvailableAudioFolders()
                                            }
                                        }
                                    },
                                    enabled = !isSyncingThis,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("choose_folder_sync_btn_$displayName")
                                ) {
                                    if (isSyncingThis) {
                                        MornyeCircularProgress(
                                            color = appColors.primary,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Sync,
                                            contentDescription = "Sync $displayName",
                                            tint = appColors.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = appColors.primary,
                                        uncheckedColor = appColors.textSecondary,
                                        checkmarkColor = appColors.onPrimary
                                    )
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Done / Apply & Sync Selected Button
            MornyeButton(
                onClick = {
                    isApplyingSelection = true
                    val targetSelection = draftSelection
                    viewModel.syncSelectedFolders(
                        folders = targetSelection,
                        pruneUnselectedTracks = targetSelection.isNotEmpty(),
                        context = context
                    ) { results ->
                        isApplyingSelection = false
                        val added = results.sumOf { it.addedCount }
                        val updated = results.sumOf { it.updatedCount }
                        val removed = results.sumOf { it.removedCount }
                        val incompleteCount = results.count { !it.isComplete }
                        val summary = if (incompleteCount > 0) {
                            val firstError = results.firstOrNull { !it.isComplete }?.errorMessage?.takeIf { it.isNotBlank() }
                            if (firstError != null) {
                                "Partial sync ($incompleteCount incomplete): $firstError"
                            } else {
                                "Partial sync ($incompleteCount incomplete): +$added added, $updated updated"
                            }
                        } else if (targetSelection.isEmpty()) {
                            "Synced all device folders (+$added added)"
                        } else {
                            "Synced ${targetSelection.size} folder(s): +$added added, $updated updated, $removed removed"
                        }
                        Toast.makeText(context, summary, Toast.LENGTH_SHORT).show()
                        onDismiss()
                    }
                },
                enabled = !isApplyingSelection,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("choose_folder_apply_button"),
                shape = ObsidianShapes.Dp12,
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = appColors.onPrimary
                )
            ) {
                if (isApplyingSelection) {
                    MornyeCircularProgress(
                        color = appColors.onPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Syncing Folders...", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                } else {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (draftSelection.isEmpty()) {
                            "Sync All Device Folders"
                        } else {
                            "Apply & Sync ${draftSelection.size} Folder(s)"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}
