package com.anuj.obsidian.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderSelectionScreen(
    viewModel: ObsidianViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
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
    var searchQuery by remember { mutableStateOf("") }
    var isIndexingCustomFolder by remember { mutableStateOf(false) }
    var isApplyingSelection by remember { mutableStateOf(false) }
    var lastSyncBanner by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    BackHandler {
        onBack()
    }

    // SAF Document Tree Folder Picker
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            isIndexingCustomFolder = true
            Toast.makeText(context, "Syncing selected directory tree...", Toast.LENGTH_SHORT).show()
            viewModel.syncSpecificFolder(
                folderUriOrPath = treeUri.toString(),
                pruneMissing = true,
                ensureLinked = true,
                context = context
            ) { result ->
                isIndexingCustomFolder = false
                val msg = formatFolderSyncSummary(result)
                lastSyncBanner = msg
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    var refreshJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val folderSelectionListState = rememberLazyListState()

    LaunchedEffect(folderSelectionListState) {
        snapshotFlow { folderSelectionListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(folderSelectionListState, scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            refreshJob?.cancel()
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(folderSelectionListState, false)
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

    val indexedFolders = remember(availableFolders) {
        availableFolders.map { (path, count) ->
            val norm = LibraryScannerRepository.normalizeFolderIdentifier(path)
            val displayName = LibraryScannerRepository.extractFolderDisplayName(norm)
            Triple(norm, displayName, count)
        }
    }

    val filteredFolders = remember(indexedFolders, searchQuery) {
        val q = searchQuery.trim()
        if (q.isBlank()) indexedFolders
        else indexedFolders.filter { (path, displayName, _) ->
            displayName.contains(q, ignoreCase = true) || path.contains(q, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Select & Sync Folders", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            text = if (draftSelection.isEmpty()) "All device folders active" else "${draftSelection.size} folder(s) selected",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.caption
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = appColors.textPrimary)
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            isLoading = true
                            refreshJob?.cancel()
                            refreshJob = scope.launch {
                                availableFolders = viewModel.getAvailableAudioFolders()
                                isLoading = false
                            }
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Folders", tint = appColors.primary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appColors.background,
                    titleContentColor = appColors.textPrimary,
                    navigationIconContentColor = appColors.textPrimary
                )
            )
        },
        containerColor = appColors.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("folder_selection_screen")
        ) {
            // Header explanation & Custom folder picker action
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = if (draftSelection.isEmpty()) {
                        "Scanning all detected folders. Tap Sync beside any folder to rescan, or tap the eye icon to show/hide a folder in your Library."
                    } else {
                        "Check folders to sync in your library, or tap the eye icon on any folder to show/hide its songs."
                    },
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body,
                    lineHeight = 18.sp
                )

                if (hiddenLibraryFolders.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.VisibilityOff, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${hiddenLibraryFolders.size} folder(s) hidden from Library",
                                color = appColors.textPrimary,
                                fontSize = DesignTokens.Type.caption,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { viewModel.showAllHiddenFolders() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Show All", color = appColors.primary, fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (!lastSyncBanner.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = appColors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = lastSyncBanner.orEmpty(),
                                color = appColors.textPrimary,
                                fontSize = DesignTokens.Type.caption,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Custom Folder Picker Button (SAF)
                Button(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("folder_selection_custom_picker_button"),
                    shape = ObsidianShapes.Dp14,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        contentColor = appColors.primary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.CreateNewFolder,
                        contentDescription = null,
                        tint = appColors.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isIndexingCustomFolder) "Syncing Custom Folder..." else "+ Choose Folder via System Picker",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Search & Quick Select All / All Auto Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Filter folders...", fontSize = DesignTokens.Type.caption, color = appColors.textMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = ObsidianShapes.Dp14,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = appColors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = appColors.textPrimary,
                            unfocusedTextColor = appColors.textPrimary,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("folder_selection_search_input")
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    TextButton(
                        onClick = {
                            val merged = (customOrExternalLinked + availableFolders.map {
                                LibraryScannerRepository.normalizeFolderIdentifier(it.first) to
                                    LibraryScannerRepository.extractFolderDisplayName(it.first)
                            }).distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
                            draftSelection = merged
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Select All", color = appColors.primary, fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.Bold)
                    }

                    TextButton(
                        onClick = { draftSelection = emptyList() },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("All Auto", color = appColors.textSecondary, fontSize = DesignTokens.Type.caption)
                    }
                }
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ObsidianLoadingSpinner(size = 28.dp)
                }
            } else if (filteredFolders.isEmpty() && customOrExternalLinked.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOff, contentDescription = null, tint = appColors.textMuted, modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (searchQuery.isBlank()) "No audio folders detected automatically." else "No matching folders.",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.body,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { folderPickerLauncher.launch(null) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Pick Folder Manually", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = folderSelectionListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (customOrExternalLinked.isNotEmpty()) {
                        item(key = "linked_folders_header", contentType = "section_header") {
                            Text(
                                text = "CUSTOM & SAF FOLDERS",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                            )
                        }

                        itemsIndexed(
                            items = customOrExternalLinked,
                            key = { index, it -> "linked_${it.first}_$index" },
                            contentType = { _, _ -> "linked_folder" }
                        ) { _, linked ->
                            val folderUri = LibraryScannerRepository.normalizeFolderIdentifier(linked.first)
                            val folderName = linked.second.ifBlank { LibraryScannerRepository.extractFolderDisplayName(folderUri) }
                            val isSaf = folderUri.startsWith("content://")
                            val isSyncingThis = syncingFolders.contains(folderUri)
                            val isHiddenThis = com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows.isFolderHidden(
                                folderUri,
                                hiddenLibraryFolders
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth().clip(ObsidianShapes.Dp12)
                                    .background(if (!isHiddenThis) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                                    .border(0.75.dp, if (!isHiddenThis) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp12)
                                    .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.sm),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isSaf) Icons.Default.FolderSpecial else Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = if (isHiddenThis) appColors.textMuted else appColors.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folderName,
                                        color = if (isHiddenThis) appColors.textMuted else appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = DesignTokens.Type.headline,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            if (isHiddenThis) append("Hidden • ")
                                            append(if (isSaf) "System Storage Tree • Linked" else folderUri)
                                        },
                                        color = appColors.textSecondary,
                                        fontSize = DesignTokens.Type.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.toggleFolderVisibility(folderUri) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isHiddenThis) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (isHiddenThis) "Show $folderName in Library" else "Hide $folderName from Library",
                                        tint = if (isHiddenThis) appColors.textMuted else appColors.primary
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.syncSpecificFolder(
                                            folderUriOrPath = folderUri,
                                            displayName = folderName,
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
                                        ObsidianLoadingSpinner(
                                            size = 18.dp,
                                            strokeWidth = 2.dp,
                                            trackColor = Color.Transparent
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Sync,
                                            contentDescription = "Sync $folderName",
                                            tint = appColors.primary
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        draftSelection = draftSelection.filterNot {
                                            LibraryScannerRepository.normalizeFolderIdentifier(it.first) == folderUri
                                        }
                                        viewModel.removeLinkedMusicFolder(folderUri, context)
                                        Toast.makeText(context, "Unlinked $folderName", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Remove $folderName",
                                        tint = Color(0xFFFF5252)
                                    )
                                }
                            }
                        }
                    }

                    item(key = "detected_folders_header", contentType = "section_header") {
                        Text(
                            text = "DETECTED DEVICE FOLDERS",
                            color = appColors.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                        )
                    }

                    itemsIndexed(
                        items = filteredFolders,
                        key = { index, it -> "device_${it.first}_$index" },
                        contentType = { _, _ -> "device_folder" }
                    ) { _, (folderPath, folderDisplayName, songCount) ->
                        val isSelected = selectedNormSet.contains(folderPath)
                        val isSyncingThis = syncingFolders.contains(folderPath)
                        val isHiddenThis = com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows.isFolderHidden(
                            folderPath,
                            hiddenLibraryFolders
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth().clip(ObsidianShapes.Dp12)
                                .background(if (isSelected && !isHiddenThis) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                                .border(0.75.dp, if (isSelected && !isHiddenThis) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp12)
                                .clickable {
                                    draftSelection = if (isSelected) {
                                        draftSelection.filterNot {
                                            LibraryScannerRepository.normalizeFolderIdentifier(it.first) == folderPath
                                        }
                                    } else {
                                        (draftSelection + (folderPath to folderDisplayName))
                                            .distinctBy { LibraryScannerRepository.normalizeFolderIdentifier(it.first) }
                                    }
                                }
                                .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = if (isHiddenThis) appColors.textMuted else if (isSelected) appColors.primary else appColors.textSecondary,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folderDisplayName,
                                    color = if (isHiddenThis) appColors.textMuted else appColors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = DesignTokens.Type.headline,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isHiddenThis) "Hidden from Library • $songCount songs • $folderPath" else "$songCount songs • $folderPath",
                                    color = appColors.textSecondary,
                                    fontSize = DesignTokens.Type.caption,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { viewModel.toggleFolderVisibility(folderPath) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (isHiddenThis) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isHiddenThis) "Show $folderDisplayName in Library" else "Hide $folderDisplayName from Library",
                                    tint = if (isHiddenThis) appColors.textMuted else appColors.primary
                                )
                            }
                            IconButton(
                                onClick = {
                                    viewModel.syncSpecificFolder(
                                        folderUriOrPath = folderPath,
                                        displayName = folderDisplayName,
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
                                modifier = Modifier.size(48.dp)
                            ) {
                                if (isSyncingThis) {
                                    ObsidianLoadingSpinner(
                                        size = 18.dp,
                                        strokeWidth = 2.dp,
                                        trackColor = Color.Transparent
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = "Sync $folderDisplayName",
                                        tint = appColors.primary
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

                    item(key = "apply_sync_footer", contentType = "action_footer") {
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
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
                                    val msg = if (targetSelection.isEmpty()) {
                                        "Synced all device folders (+$added added)"
                                    } else {
                                        "Synced ${targetSelection.size} folder(s): +$added added, $updated updated, $removed removed"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    onBack()
                                }
                            },
                            enabled = !isApplyingSelection,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("folder_selection_apply_button"),
                            shape = ObsidianShapes.Dp14
                        ) {
                            if (isApplyingSelection) {
                                ObsidianLoadingSpinner(
                                    size = 18.dp,
                                    strokeWidth = 2.dp,
                                    color = appColors.onPrimary,
                                    trackColor = Color.Transparent
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Syncing Selected Folders...", fontWeight = FontWeight.Bold, fontSize = DesignTokens.Type.headline)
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
                                    fontSize = DesignTokens.Type.headline
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}
