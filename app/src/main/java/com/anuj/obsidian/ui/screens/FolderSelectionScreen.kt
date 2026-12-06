package com.anuj.obsidian.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import java.io.File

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
    var availableFolders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var isIndexingCustomFolder by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    androidx.activity.compose.BackHandler {
        onBack()
    }

    // SAF Document Tree Folder Picker
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            isIndexingCustomFolder = true
            Toast.makeText(context, "Scanning selected directory tree...", Toast.LENGTH_SHORT).show()
            viewModel.scanSelectedDirectory(treeUri, context) { count ->
                isIndexingCustomFolder = false
                Toast.makeText(
                    context,
                    if (count > 0) "Indexed $count tracks from folder!" else "Folder added.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    var refreshJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val folderSelectionListState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(folderSelectionListState) {
        snapshotFlow { folderSelectionListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            refreshJob?.cancel()
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false)
        }
    }

    LaunchedEffect(Unit) {
        availableFolders = viewModel.getAvailableAudioFolders()
        isLoading = false
    }

    val selectedFolders = remember(linkedMusicFolders) {
        linkedMusicFolders.mapTo(HashSet(linkedMusicFolders.size.coerceAtLeast(4))) { it.first }
    }

    val indexedFolders = remember(availableFolders) {
        availableFolders.map { (path, count) ->
            val displayName = path.trimEnd('/').substringAfterLast('/').ifBlank { path }
            Triple(path, displayName, count)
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
                        Text("Choose Offline Folders", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            text = "${linkedMusicFolders.size} active linked folder(s)",
                            color = appColors.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = appColors.textPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        isLoading = true
                        refreshJob?.cancel()
                        viewModel.rescanLibrary(context) {
                            refreshJob = scope.launch {
                                availableFolders = viewModel.getAvailableAudioFolders()
                                isLoading = false
                            }
                        }
                    }) {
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
        ) {
            // Header explanation & Custom folder picker action
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = "Select internal storage folders or browse custom directories to load your offline songs from.",
                    color = appColors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Custom Folder Picker Button (SAF)
                Button(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.surfaceElevated,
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
                        text = if (isIndexingCustomFolder) "Indexing Custom Folder..." else "+ Choose Folder via System Picker",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Search & Quick Select All / Clear Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Filter folders...", fontSize = 12.sp, color = appColors.textMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = appColors.primary,
                            unfocusedBorderColor = appColors.surfaceBorder,
                            focusedTextColor = appColors.textPrimary,
                            unfocusedTextColor = appColors.textPrimary,
                            focusedContainerColor = appColors.surfaceCard,
                            unfocusedContainerColor = appColors.surfaceCard
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    TextButton(
                        onClick = {
                            val allNew = availableFolders.map { Pair(it.first, File(it.first).name) }
                            viewModel.setLinkedMusicFolders(allNew, context) {
                                Toast.makeText(context, "Selected all folders (${allNew.size})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Select All", color = appColors.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    TextButton(
                        onClick = {
                            viewModel.setLinkedMusicFolders(emptyList(), context) {
                                Toast.makeText(context, "Cleared all linked folders", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Clear", color = appColors.textSecondary, fontSize = 12.sp)
                    }
                }
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = appColors.primary)
                }
            } else if (availableFolders.isEmpty() && linkedMusicFolders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOff, contentDescription = null, tint = appColors.textMuted, modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("No audio folders detected automatically.", color = appColors.textSecondary)
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { folderPickerLauncher.launch(null) },
                            colors = ButtonDefaults.buttonColors(containerColor = appColors.primary)
                        ) {
                            Text("Pick Folder Manually", color = Color.Black, fontWeight = FontWeight.Bold)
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
                    // Display Custom Linked Folders first if any exist
                    if (linkedMusicFolders.isNotEmpty()) {
                        item(key = "linked_folders_header", contentType = "section_header") {
                            Text(
                                text = "ACTIVE LINKED FOLDERS",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.2.sp,
                                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                            )
                        }

                        itemsIndexed(
                            items = linkedMusicFolders,
                            key = { index, it -> "linked_${it.first}_$index" },
                            contentType = { _, _ -> "linked_folder" }
                        ) { _, linked ->
                            val folderUri = linked.first
                            val folderName = linked.second.ifBlank { folderUri.trimEnd('/').substringAfterLast('/') }
                            val isSaf = folderUri.startsWith("content://")

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = RoundedCornerShape(12.dp),
                                        containerColor = appColors.surfaceElevated,
                                        elevated = true
                                    )
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isSaf) Icons.Default.FolderSpecial else Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = appColors.primary,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folderName,
                                        color = appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isSaf) "System Storage Tree • Linked" else folderUri,
                                        color = appColors.textSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.removeLinkedMusicFolder(folderUri, context)
                                        Toast.makeText(context, "Unlinked $folderName", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Remove Folder",
                                        tint = Color(0xFFFF5252)
                                    )
                                }
                            }
                        }
                    }

                    item(key = "detected_folders_header", contentType = "section_header") {
                        Text(
                            text = "DETECTED DEVICE FOLDERS",
                            color = appColors.textSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.2.sp,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                        )
                    }

                    itemsIndexed(
                        items = filteredFolders,
                        key = { index, it -> "device_${it.first}_$index" },
                        contentType = { _, _ -> "device_folder" }
                    ) { _, folder ->
                        val (folderPath, folderDisplayName, songCount) = folder
                        val isSelected = selectedFolders.contains(folderPath) || (selectedFolders.isEmpty() && folderPath.contains("Music", ignoreCase = true))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = RoundedCornerShape(12.dp),
                                    containerColor = appColors.surfaceCard,
                                    elevated = isSelected,
                                    accentTint = if (isSelected) appColors.primary else null,
                                    accentBlend = if (isSelected) 0.14f else 0f,
                                    borderColor = if (isSelected) appColors.primary.copy(alpha = 0.55f) else null
                                )
                                .clickable {
                                    if (isSelected) {
                                        viewModel.removeLinkedMusicFolder(folderPath, context)
                                    } else {
                                        viewModel.addLinkedMusicFolder(folderPath, folderDisplayName)
                                        viewModel.fullLibraryRescan(context)
                                    }
                                }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = if (isSelected) appColors.primary else appColors.textSecondary,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folderDisplayName,
                                    color = appColors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$folderPath • $songCount songs",
                                    color = appColors.textSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = appColors.primary,
                                    uncheckedColor = appColors.textSecondary,
                                    checkmarkColor = Color.Black
                                )
                            )
                        }
                    }

                    item(key = "apply_sync_footer", contentType = "action_footer") {
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = {
                                viewModel.fullLibraryRescan(context)
                                Toast.makeText(context, "Syncing offline files...", Toast.LENGTH_SHORT).show()
                                onBack()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = appColors.primary),
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Apply & Sync Offline Files", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}
