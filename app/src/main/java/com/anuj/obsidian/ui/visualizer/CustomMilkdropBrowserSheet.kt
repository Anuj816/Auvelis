package com.anuj.obsidian.ui.visualizer

import android.util.Log
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.launch
import com.anuj.obsidian.ui.components.mornye.MornyeCard
import com.anuj.obsidian.ui.components.mornye.MornyeAlertDialog
import com.anuj.obsidian.ui.components.mornye.MornyeTextField
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.theme.MornyeTypography
import com.anuj.obsidian.ui.components.mornye.MornyeLinearProgress

@Composable
fun CustomMilkdropBrowserSheet(
    loaderService: CustomPresetLoaderService,
    onPresetSelected: (ParsedMilkdropPreset) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val customPresets by loaderService.customPresets.collectAsStateWithLifecycle()
    val discoveryInProgress by loaderService.discoveryInProgress.collectAsStateWithLifecycle()
    val discoveryError by loaderService.discoveryError.collectAsStateWithLifecycle()
    val discoveryProgress by loaderService.discoveryProgress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    
    val context = LocalContext.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showDirectoryInfo by rememberSaveable { mutableStateOf(false) }
    var selectedPresetForDebug by remember { mutableStateOf<ParsedMilkdropPreset?>(null) }
    var showDebugDialog by remember { mutableStateOf(false) }
    var showMixerStudio by remember { mutableStateOf(false) }

    // F2b: Import progress, cancellation, result banner, and saved SAF sync folder
    var importJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    var importDone by remember { mutableStateOf(0) }
    var importTotal by remember { mutableStateOf(0) }
    var importLabel by remember { mutableStateOf("") }
    var lastImportResult by remember { mutableStateOf<ImportResult?>(null) }
    var showImportErrors by remember { mutableStateOf(false) }
    var savedSyncTreeUri by remember { mutableStateOf(MilkdropImporter.getSavedSyncTreeUri(context)) }

    // F4: Failed GPU preset tracking
    val failedPresetKeys by MilkdropFailedPresetStore.failedKeysFlow.collectAsStateWithLifecycle()

    fun runImportTask(label: String, block: suspend ((Int, Int) -> Unit) -> ImportResult) {
        importJob?.cancel()
        importLabel = label
        isImporting = true
        importDone = 0
        importTotal = 0
        showImportErrors = false
        importJob = scope.launch {
            try {
                val result = block { done, total ->
                    importDone = done
                    importTotal = total
                }
                lastImportResult = result
                CustomMilkdropManager.initialize(context)
                loaderService.forceRefresh()
                if (result.textures > 0) {
                    ProjectMGLSurfaceView.refreshAllTexturePaths(force = true)
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                lastImportResult = ImportResult(
                    presets = 0,
                    textures = 0,
                    skipped = 0,
                    errors = listOf("Import cancelled")
                )
            } catch (e: Throwable) {
                Log.e("MilkDropBrowser", "Import failed: ${e.message}", e)
                lastImportResult = ImportResult(
                    presets = 0,
                    textures = 0,
                    skipped = 0,
                    errors = listOf(e.message ?: "Import failed")
                )
            } finally {
                isImporting = false
                importJob = null
            }
        }
    }

    // 1. Import multiple files (.milk, .milk2, textures)
    val multiFilesLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            runImportTask("Importing files...") { onProgress ->
                MilkdropImporter.importUris(context, uris, onProgress)
            }
        }
    }

    // 2. Import ZIP pack (.zip containing presets and/or textures)
    val zipPackLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runImportTask("Extracting ZIP pack...") { onProgress ->
                MilkdropImporter.importZip(context, uri, onProgress)
            }
        }
    }

    // 3. Sync a folder (SAF tree with persistable permission)
    val documentTreeLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Throwable) {
                Log.d("MilkDropBrowser", "Persistable tree URI permission notice: ${e.message}")
            }
            MilkdropImporter.saveSyncTreeUri(context, uri)
            savedSyncTreeUri = uri
            runImportTask("Syncing folder...") { onProgress ->
                MilkdropImporter.syncDocumentTree(context, uri, onProgress)
            }
        }
    }

    val filteredPresets = remember(customPresets, searchQuery) {
        if (searchQuery.isEmpty()) {
            customPresets.filter { !it.isDoublePreset }
        } else {
            loaderService.searchPresets(searchQuery).filter { !it.isDoublePreset }
        }
    }
    
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(appColors.surface),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Custom MilkDrop Presets",
                        style = MornyeTypography.sectionHeader,
                        color = appColors.textPrimary
                    )
                    Text(
                        "Supports MilkDrop 1-2 (.milk) presets & textures",
                        fontSize = 11.sp,
                        color = Color(0xFF00E5FF)
                    )
                }
                
                MornyeIconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = appColors.textPrimary)
                }
            }
        }

        // MilkDrop 3 Studio Launch Banner
        item(key = "studio_banner") {
            MornyeSurface(
                onClick = { showMixerStudio = true },
                modifier = Modifier.fillMaxWidth(),
                shape = ObsidianShapes.Dp12,
                color = Color(0xFF101726),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val badgeBrush = remember {
                            androidx.compose.ui.graphics.Brush.linearGradient(
                                listOf(Color(0xFF00E5FF), Color(0xFFFF2A85))
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(badgeBrush, ObsidianShapes.Dp8),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                androidx.compose.material.icons.Icons.Default.Tune,
                                contentDescription = null,
                                tint = Color.Black,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                "MilkDrop 3 Double Studio",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                "Mix 2 presets with Plasma, Iris & Wipe masks",
                                fontSize = 10.sp,
                                color = Color(0xFF88A0C0)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .background(Color(0xFF00E5FF).copy(alpha = 0.2f), ObsidianShapes.Dp6)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "OPEN MIXER",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00E5FF)
                        )
                    }
                }
            }
        }
        
        // Search bar
        item(key = "search_bar") {
            MornyeTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search presets...", color = appColors.textMuted) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.textSecondary) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = appColors.surfaceCard,
                    unfocusedContainerColor = appColors.surfaceCard,
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = appColors.surfaceBorder,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                ),
                shape = ObsidianShapes.Dp12,
                singleLine = true
            )
        }

        // F2b: Import Presets & Textures Card (Import files, Import ZIP pack, Sync a folder + Sync now)
        item(key = "import_card") {
            MornyeSurface(
                modifier = Modifier.fillMaxWidth(),
                color = appColors.primary.copy(alpha = 0.12f),
                shape = ObsidianShapes.Dp12,
                border = androidx.compose.foundation.BorderStroke(1.dp, appColors.primary.copy(alpha = 0.28f))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "Import Presets & Textures",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = appColors.primary
                    )
                    Text(
                        "Import .milk presets, texture images (.jpg/.png/.dds/.tga), ZIP packs, or sync a folder.",
                        fontSize = 11.sp,
                        color = appColors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeButton(
                            onClick = { multiFilesLauncher.launch(arrayOf("*/*")) },
                            enabled = !isImporting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = ObsidianShapes.Dp8
                        ) {
                            Text("Import files", fontSize = 11.sp, maxLines = 1)
                        }
                        MornyeOutlinedButton(
                            onClick = {
                                zipPackLauncher.launch(
                                    arrayOf(
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream"
                                    )
                                )
                            },
                            enabled = !isImporting,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.primary),
                            border = androidx.compose.foundation.BorderStroke(1.dp, appColors.primary),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = ObsidianShapes.Dp8
                        ) {
                            Text("Import ZIP pack", fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeOutlinedButton(
                            onClick = { documentTreeLauncher.launch(savedSyncTreeUri) },
                            enabled = !isImporting,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.primary),
                            border = androidx.compose.foundation.BorderStroke(1.dp, appColors.primary.copy(alpha = 0.7f)),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = ObsidianShapes.Dp8
                        ) {
                            Text("Sync a folder", fontSize = 11.sp, maxLines = 1)
                        }
                        if (savedSyncTreeUri != null) {
                            MornyeButton(
                                onClick = {
                                    val treeUri = savedSyncTreeUri ?: return@MornyeButton
                                    runImportTask("Syncing saved folder...") { onProgress ->
                                        MilkdropImporter.syncDocumentTree(context, treeUri, onProgress)
                                    }
                                },
                                enabled = !isImporting,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF00E5FF).copy(alpha = 0.2f),
                                    contentColor = Color(0xFF00E5FF)
                                ),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                shape = ObsidianShapes.Dp8
                            ) {
                                Text("Sync now", fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }

                    if (isImporting) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (importTotal > 0) {
                                    "$importLabel ($importDone / $importTotal)"
                                } else {
                                    "$importLabel ($importDone items)"
                                },
                                fontSize = 11.sp,
                                color = appColors.textPrimary
                            )
                            MornyeTextButton(
                                onClick = { importJob?.cancel() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Cancel", fontSize = 11.sp, color = Color(0xFFFF6B6B))
                            }
                        }
                        if (importTotal > 0) {
                            MornyeLinearProgress(
                                progress = { (importDone.toFloat() / importTotal.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = appColors.primary,
                                trackColor = appColors.surfaceBorder
                            )
                        } else {
                            MornyeLinearProgress(
                                modifier = Modifier.fillMaxWidth(),
                                color = appColors.primary,
                                trackColor = appColors.surfaceBorder
                            )
                        }
                    }

                    val summary = lastImportResult
                    if (!isImporting && summary != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        MornyeSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = summary.errors.isNotEmpty()) {
                                    showImportErrors = !showImportErrors
                                },
                            color = appColors.surfaceCard,
                            shape = ObsidianShapes.Dp8
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "Imported ${summary.presets} presets, ${summary.textures} textures, " +
                                        "${summary.unchanged} unchanged, ${summary.ignored} ignored" +
                                        if (summary.errors.isNotEmpty()) " (${summary.errors.size} notices — tap)" else "",
                                    fontSize = 11.sp,
                                    color = if (summary.errors.isNotEmpty()) Color(0xFFFFA726) else Color(0xFF4ADE80)
                                )
                                if (showImportErrors && summary.errors.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    summary.errors.take(12).forEach { err ->
                                        Text(
                                            text = "• $err",
                                            fontSize = 10.sp,
                                            color = appColors.textSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (summary.errors.size > 12) {
                                        Text(
                                            text = "...and ${summary.errors.size - 12} more",
                                            fontSize = 10.sp,
                                            color = appColors.textMuted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        
        // Error message
        if (discoveryError != null) {
            item(key = "discovery_error") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.Red.copy(alpha = 0.15f),
                    shape = ObsidianShapes.Dp8
                ) {
                    Text(
                        discoveryError ?: "",
                        modifier = Modifier.padding(12.dp),
                        fontSize = 12.sp,
                        color = Color(0xFFFF6B6B)
                    )
                }
            }
        }
        
        // Directory info toggle button
        item(key = "directory_toggle") {
            MornyeOutlinedButton(
                onClick = { showDirectoryInfo = !showDirectoryInfo },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = appColors.primary
                ),
                border = androidx.compose.foundation.BorderStroke(1.dp, appColors.surfaceBorder)
            ) {
                Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (showDirectoryInfo) "Hide Directory Paths" else "Show Directory Paths")
            }
        }
        
        // Directory info panel
        if (showDirectoryInfo) {
            item(key = "directory_panel") {
                DirectoryInfoPanel(loaderService = loaderService)
            }
        }
        
        // Loading indicator or presets list
        if (discoveryInProgress) {
            item(key = "loading_progress") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        if (discoveryProgress > 0f) {
                            MornyeCircularProgress(
                                progress = { discoveryProgress },
                                color = appColors.primary,
                                modifier = Modifier.size(44.dp)
                            )
                        } else {
                            MornyeCircularProgress(
                                color = appColors.primary,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            if (discoveryProgress > 0f) {
                                "Scanning & parsing presets... ${(discoveryProgress * 100).toInt()}%"
                            } else {
                                "Scanning & parsing MilkDrop presets..."
                            },
                            style = MornyeTypography.rowTitle,
                            color = appColors.textPrimary
                        )
                        if (discoveryProgress > 0f) {
                            Spacer(modifier = Modifier.height(10.dp))
                            MornyeLinearProgress(
                                progress = { discoveryProgress },
                                modifier = Modifier.fillMaxWidth(0.7f),
                                color = appColors.primary,
                                trackColor = appColors.surfaceBorder
                            )
                        }
                    }
                }
            }
        } else {
            if (filteredPresets.isEmpty()) {
                item(key = "empty_state") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Folder,
                                contentDescription = null,
                                tint = appColors.textMuted,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                "No custom presets found",
                                style = MornyeTypography.rowTitle,
                                color = appColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                "Use Import files, Import ZIP pack, or Sync a folder above to add MilkDrop presets and textures.",
                                textAlign = TextAlign.Center,
                                color = appColors.textSecondary,
                                style = MornyeTypography.rowSubtitle
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = filteredPresets,
                    key = { index, item -> "milk_${item.preset.id}_${item.sourceFile?.absolutePath ?: item.name}_$index" },
                    contentType = { _, _ -> "custom_milkdrop_browser_card" }
                ) { _, preset ->
                    val sourceFile = preset.sourceFile
                    val sourcePath = sourceFile?.absolutePath
                    val isFailedOnGpu = remember(failedPresetKeys, sourcePath) {
                        MilkdropFailedPresetStore.isFailed(context, sourceFile)
                    }
                    val failureReason = remember(failedPresetKeys, sourcePath) {
                        if (isFailedOnGpu) MilkdropFailedPresetStore.getFailureMessage(context, sourceFile) else null
                    }
                    val selectPresetAction: () -> Unit = {
                        Log.d("CustomMilkdropBrowserSheet", "Selected preset: ${preset.name} (ID: ${preset.preset.id})")
                        val existingFile = preset.sourceFile?.takeIf { it.exists() && it.canRead() }
                        val rawText = preset.rawMilkContent ?: existingFile?.let { f ->
                            MilkdropPresetValidator.readPresetTextWithFallback(f)
                        } ?: CustomMilkdropManager.generateBuiltinMilkContent(preset.preset)
                        val resolvedFile = existingFile ?: MilkdropFileStructure.getNativeCachePresetFile(
                            context = context,
                            fileName = "${preset.name}.milk",
                            text = rawText,
                            sourcePath = sourcePath
                        )
                        val updatedPreset = preset.copy(
                            sourceFile = resolvedFile,
                            rawMilkContent = rawText
                        )
                        VisualizerLibrary.registerCustomPresets(listOf(updatedPreset))
                        if (updatedPreset.isDoublePreset && updatedPreset.doublePreset != null) {
                            Milkdrop3Controller.setActiveDoublePreset(updatedPreset.doublePreset)
                        }
                        onPresetSelected(updatedPreset)
                        onDismiss()
                    }
                    PresetItemCard(
                        preset = preset,
                        isFailedOnGpu = isFailedOnGpu,
                        failureReason = failureReason,
                        onSelect = selectPresetAction,
                        onRetry = {
                            MilkdropFailedPresetStore.clearFailure(context, sourcePath)
                            selectPresetAction()
                        },
                        onLongPress = {
                            selectedPresetForDebug = preset
                            showDebugDialog = true
                        }
                    )
                }
            }
        }
        
        // Refresh button
        item(key = "refresh_button") {
            MornyeButton(
                onClick = {
                    scope.launch {
                        loaderService.forceRefresh()
                        ProjectMGLSurfaceView.refreshAllTexturePaths()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = Color.Black
                )
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Refresh Presets")
            }
        }
    }

    // MilkDrop 3 Studio Bottom Sheet
    if (showMixerStudio) {
        Milkdrop3MixerSheet(
            onDismissRequest = {
                showMixerStudio = false
                scope.launch { loaderService.forceRefresh() }
            }
        )
    }

    // Debug Info Dialog
    val debugPreset = selectedPresetForDebug
    if (showDebugDialog && debugPreset != null) {
        val preset = debugPreset
        val debugInfo = loaderService.getPresetDebugInfo(preset)
        
        MornyeAlertDialog(
            onDismissRequest = { showDebugDialog = false },
            title = { Text(preset.name, color = appColors.textPrimary) },
            text = {
                Column {
                    Text(
                        debugInfo,
                        style = MornyeTypography.rowSubtitle.copy(fontFamily = FontFamily.Monospace),
                        fontSize = 11.sp,
                        color = appColors.textSecondary
                    )
                }
            },
            confirmButton = {
                MornyeTextButton(onClick = { showDebugDialog = false }) {
                    Text("Close", color = appColors.primary)
                }
            },
            containerColor = appColors.surfaceCard
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetItemCard(
    preset: ParsedMilkdropPreset,
    isFailedOnGpu: Boolean = false,
    failureReason: String? = null,
    onSelect: () -> Unit,
    onRetry: () -> Unit = {},
    onLongPress: () -> Unit = {}
) {
    val appColors = ObsidianTheme.colors
    MornyeCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onSelect,
                onLongClick = onLongPress
            ),
        colors = CardDefaults.cardColors(
            containerColor = appColors.surfaceCard
        ),
        shape = ObsidianShapes.Dp12
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    preset.name,
                    style = MornyeTypography.rowTitle,
                    color = appColors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (preset.isDoublePreset) {
                    Box(
                        modifier = Modifier
                            .background(Color(0xFFFF2A85).copy(alpha = 0.2f), ObsidianShapes.Dp4)
                            .border(0.5.dp, Color(0xFFFF2A85), ObsidianShapes.Dp4)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            "MILKDROP 3 (.MILK2)",
                            color = Color(0xFFFF2A85),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .background(Color(0xFF00E5FF).copy(alpha = 0.2f), ObsidianShapes.Dp4)
                            .border(0.5.dp, Color(0xFF00E5FF), ObsidianShapes.Dp4)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            ".MILK",
                            color = Color(0xFF00E5FF),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
            Text(
                "By ${preset.author}",
                style = MornyeTypography.rowSubtitle,
                color = if (preset.isDoublePreset) Color(0xFFFF2A85) else appColors.primary
            )

            if (isFailedOnGpu) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFFF5252).copy(alpha = 0.14f), ObsidianShapes.Dp6)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = "Incompatible preset",
                            tint = Color(0xFFFF6B6B),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = failureReason?.takeIf { it.isNotBlank() }?.let { "Incompatible on this GPU: $it" }
                                ?: "Incompatible on this GPU",
                            style = MornyeTypography.tabularBadge,
                            color = Color(0xFFFF8A80),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    MornyeTextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("Retry", fontSize = 11.sp, color = Color(0xFF00E5FF))
                    }
                }
            }
            
            val hasUnsupportedFeatures = preset.presetIR?.diagnostics?.any { it.severity == DiagnosticSeverity.WARNING || it.severity == DiagnosticSeverity.ERROR } == true
            if (hasUnsupportedFeatures) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFA726), modifier = Modifier.size(12.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        "Partial support",
                        style = MornyeTypography.tabularBadge,
                        color = Color(0xFFFFA726)
                    )
                }
            }

            if (preset.description.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    preset.description,
                    style = MornyeTypography.rowSubtitle,
                    color = appColors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (preset.referencedTextures.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Textures: ${preset.referencedTextures.joinToString(", ")}",
                    style = MornyeTypography.tabularBadge,
                    fontSize = 10.sp,
                    color = appColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "(Long-press for debug info)",
                style = MornyeTypography.tabularBadge,
                fontSize = 10.sp,
                color = appColors.primary.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun DirectoryInfoPanel(
    loaderService: CustomPresetLoaderService
) {
    val appColors = ObsidianTheme.colors
    val dirs = loaderService.getDirectoryPaths()
    
    MornyeSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        color = appColors.surfaceCard,
        shape = ObsidianShapes.Dp12
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                "MilkDrop Directory Paths",
                style = MornyeTypography.rowTitle,
                color = appColors.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            
            dirs.forEach { (label, path) ->
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    Text(
                        label.uppercase(),
                        style = MornyeTypography.tabularBadge,
                        fontSize = 10.sp,
                        color = appColors.textPrimary
                    )
                    Text(
                        path,
                        style = MornyeTypography.rowSubtitle,
                        fontSize = 11.sp,
                        color = appColors.textSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(appColors.surfaceElevated, ObsidianShapes.Dp6)
                            .padding(8.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
