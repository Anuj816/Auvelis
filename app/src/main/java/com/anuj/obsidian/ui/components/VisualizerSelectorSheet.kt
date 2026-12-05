package com.anuj.obsidian.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import com.anuj.obsidian.ui.visualizer.CustomMilkdropEditorSheet
import com.anuj.obsidian.ui.visualizer.CustomMilkdropManager
import com.anuj.obsidian.ui.visualizer.FreeVisualizerType
import com.anuj.obsidian.ui.visualizer.MilkdropCustomPresetData
import com.anuj.obsidian.ui.visualizer.MilkdropPresetLibrary
import com.anuj.obsidian.ui.visualizer.ParsedMilkdropPreset
import com.anuj.obsidian.ui.visualizer.VisualizerCategory
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.ui.visualizer.VisualizerPreset
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisualizerSelectorSheet(
    selectedPresetId: Int,
    isBackgroundVisualizerEnabled: Boolean,
    visualizerAlpha: Float,
    visualizerCycleMode: String = "off",
    visualizerColorMode: String = "ORIGINAL",
    onSelectPreset: (VisualizerPreset) -> Unit,
    onToggleBackgroundVisualizer: (Boolean) -> Unit,
    onAlphaChanged: (Float) -> Unit,
    onCycleModeChanged: (String) -> Unit = {},
    onColorModeChanged: (String) -> Unit = {},
    onOpenFullscreenVisualizer: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Shaders", "Free", "MilkDrop", "Custom", "Settings")

    val settings by com.anuj.obsidian.ObsidianApplication.repository.settings.collectAsStateWithLifecycle()
    val initialCategory = remember(settings.visualizerStyleCategory) {
        when (settings.visualizerStyleCategory) {
            "MILKDROP" -> VisualizerCategory.OBSIDIAN_MILKDROP
            "BARS" -> VisualizerCategory.SPECTRUM_BARS
            "CIRCULAR" -> VisualizerCategory.CIRCULAR_RADIAL
            "WAVEFORM" -> VisualizerCategory.WAVEFORMS_CURVES
            "PARTICLES" -> VisualizerCategory.PARTICLES_CONSTELLATIONS
            else -> null
        }
    }
    var selectedCategory by remember { mutableStateOf<VisualizerCategory?>(initialCategory) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showLiveTuning by remember { mutableStateOf(false) }

    // Live Customizer State
    var customSensitivity by remember { mutableFloatStateOf(1.0f) }
    var customSpeed by remember { mutableFloatStateOf(1.0f) }
    var customBeatResponse by remember { mutableFloatStateOf(1.0f) }

    // Custom Milkdrop Subsystem State
    val customPresetsList by CustomMilkdropManager.customPresets.collectAsStateWithLifecycle()
    var showEditorSheet by remember { mutableStateOf(false) }
    var showProceduralStudio by remember { mutableStateOf(false) }
    var editingPresetData by remember { mutableStateOf<MilkdropCustomPresetData?>(null) }
    var milkdropFilterIndex by rememberSaveable { mutableIntStateOf(0) } // 0: All, 1: Built-in, 2: Custom Folder

    LaunchedEffect(Unit) {
        CustomMilkdropManager.initialize(context)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            coroutineScope.launch {
                var importedCount = 0
                for (uri in uris) {
                    val result = CustomMilkdropManager.importFromUri(context, uri)
                    if (result.isSuccess) importedCount++
                }
                Toast.makeText(context, "Imported $importedCount preset(s) into Milkdrop folder!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val livePresets by VisualizerLibrary.presetsStateFlow.collectAsStateWithLifecycle()
    val allPresets = if (livePresets.isNotEmpty()) livePresets else remember { VisualizerLibrary.presets }
    val categoryCounts = remember(allPresets) { allPresets.groupingBy { it.category }.eachCount() }
    val builtinMilkdropPresets = remember(allPresets) {
        val md = allPresets.filter { it.category == VisualizerCategory.OBSIDIAN_MILKDROP && it.id in 2000..2999 }
        if (md.isNotEmpty()) md else allPresets.filter { it.id in 2000..2999 }
    }

    val isPresetFilterActive = selectedCategory != null || searchQuery.isNotBlank()
    val useAsyncPresetFilter = isPresetFilterActive && allPresets.size > 150
    val syncFilteredPresets = remember(allPresets, selectedCategory, searchQuery, isPresetFilterActive, useAsyncPresetFilter) {
        if (!isPresetFilterActive) {
            allPresets
        } else if (useAsyncPresetFilter) {
            null
        } else {
            val q = searchQuery.trim()
            allPresets.filter { preset ->
                (selectedCategory == null || preset.category == selectedCategory) &&
                    (q.isEmpty() || preset.name.contains(q, ignoreCase = true) || preset.category.displayName.contains(q, ignoreCase = true))
            }
        }
    }
    var asyncFilteredPresets by remember { mutableStateOf(allPresets) }
    LaunchedEffect(allPresets, selectedCategory, searchQuery, useAsyncPresetFilter) {
        if (useAsyncPresetFilter) {
            val q = searchQuery.trim()
            asyncFilteredPresets = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                allPresets.filter { preset ->
                    (selectedCategory == null || preset.category == selectedCategory) &&
                        (q.isEmpty() || preset.name.contains(q, ignoreCase = true) || preset.category.displayName.contains(q, ignoreCase = true))
                }
            }
        }
    }
    val filteredPresets = syncFilteredPresets ?: asyncFilteredPresets

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = appColors.background,
        dragHandle = null,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(top = 16.dp, bottom = 12.dp)
            ) {
            // Top Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = "Auvelis Visualizer Studio",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 18.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "${allPresets.size} SHADERS • ${customPresetsList.size} MILKDROP PRESETS",
                        color = appColors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (onOpenFullscreenVisualizer != null) {
                        IconButton(
                            onClick = {
                                onDismiss()
                                onOpenFullscreenVisualizer()
                            },
                            modifier = Modifier.testTag("visualizer_open_fullscreen_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fullscreen,
                                contentDescription = "Open Full-Screen Visualizer",
                                tint = appColors.primary
                            )
                        }
                    }

                    IconButton(
                        onClick = { showProceduralStudio = true },
                        modifier = Modifier
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Procedural Preset Studio",
                            tint = appColors.secondary
                        )
                    }

                    IconButton(
                        onClick = {
                            try {
                                val randomPreset = if (
                                    selectedTabIndex == 2 ||
                                    selectedTabIndex == 3 ||
                                    selectedCategory == VisualizerCategory.OBSIDIAN_MILKDROP ||
                                    selectedCategory == null
                                ) {
                                    VisualizerLibrary.generateRandomMilkdropPreset(excludeId = selectedPresetId)
                                } else {
                                    val pool = filteredPresets.filter { it.id != selectedPresetId }
                                    pool.randomOrNull() ?: VisualizerLibrary.generateRandomPreset(excludeId = selectedPresetId)
                                }
                                Log.d("VisualizerSelector", "Shuffled to preset: ${randomPreset.name} (ID: ${randomPreset.id})")
                                onSelectPreset(randomPreset)
                                Toast.makeText(context, "Shuffled: ${randomPreset.name}", Toast.LENGTH_SHORT).show()
                            } catch (e: Throwable) {
                                Log.e("VisualizerSelector", "Shuffle button crash: ${e.message}", e)
                                ObsidianCrashLogger.logException(e, "VisualizerSelectorSheet.shuffle")
                                Toast.makeText(
                                    context,
                                    "Visualizer shuffle failed: ${e.message ?: "Unknown error"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Randomize",
                            tint = appColors.primary
                        )
                    }

                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = appColors.textSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Navigation Tab Bar
            TabRow(
                selectedTabIndex = selectedTabIndex,
                containerColor = appColors.background,
                contentColor = appColors.primary,
                indicator = { tabPositions ->
                    if (selectedTabIndex < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                            color = appColors.primary,
                            height = 3.dp
                        )
                    }
                }
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        text = {
                            Text(
                                text = title,
                                fontWeight = if (selectedTabIndex == index) FontWeight.Bold else FontWeight.Normal,
                                color = if (selectedTabIndex == index) appColors.primary else appColors.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val reducedMotion = isObsidianReducedMotion()
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                AnimatedContent(
                    targetState = selectedTabIndex,
                    transitionSpec = {
                        if (reducedMotion) {
                            ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut
                        } else {
                            fadeIn(ObsidianMotion.PlayerFadeEnterSpring) togetherWith
                                fadeOut(ObsidianMotion.PlayerFadeExitSpring)
                        }
                    },
                    label = "visualizer_sheet_tab_transition"
                ) { activeTabIndex ->
                when (activeTabIndex) {
                0 -> VisualizerShadersTab(
                    allPresets = allPresets,
                    filteredPresets = filteredPresets,
                    categoryCounts = categoryCounts,
                    selectedCategory = selectedCategory,
                    onSelectCategory = { selectedCategory = it },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    selectedPresetId = selectedPresetId,
                    onSelectPreset = onSelectPreset,
                    appColors = appColors
                )
                1 -> VisualizerFreeTab(
                    selectedPresetId = selectedPresetId,
                    onSelectPreset = onSelectPreset,
                    appColors = appColors
                )
                2 -> VisualizerMilkdropTab(
                    selectedPresetId = selectedPresetId,
                    visualizerCycleMode = visualizerCycleMode,
                    builtinMilkdropPresets = builtinMilkdropPresets,
                    customPresetsList = customPresetsList,
                    milkdropFilterIndex = milkdropFilterIndex,
                    onMilkdropFilterChange = { milkdropFilterIndex = it },
                    onSelectPreset = onSelectPreset,
                    onCycleModeChanged = onCycleModeChanged,
                    onOpenImportPicker = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onOpenProceduralStudio = { showProceduralStudio = true },
                    onEditCustomPreset = { customItem ->
                        editingPresetData = customItem
                        showEditorSheet = true
                    },
                    appColors = appColors
                )
                3 -> VisualizerCustomBrowserTab(
                    onSelectPreset = onSelectPreset,
                    onNavigateBackToMilkdrop = { selectedTabIndex = 2 }
                )
                4 -> VisualizerSettingsTab(
                    selectedPresetId = selectedPresetId,
                    isBackgroundVisualizerEnabled = isBackgroundVisualizerEnabled,
                    visualizerAlpha = visualizerAlpha,
                    visualizerCycleMode = visualizerCycleMode,
                    visualizerColorMode = visualizerColorMode,
                    showLiveTuning = showLiveTuning,
                    onToggleLiveTuning = { showLiveTuning = !showLiveTuning },
                    customSensitivity = customSensitivity,
                    onCustomSensitivityChange = { customSensitivity = it },
                    customSpeed = customSpeed,
                    onCustomSpeedChange = { customSpeed = it },
                    customBeatResponse = customBeatResponse,
                    onCustomBeatResponseChange = { customBeatResponse = it },
                    onSelectPreset = onSelectPreset,
                    onToggleBackgroundVisualizer = onToggleBackgroundVisualizer,
                    onAlphaChanged = onAlphaChanged,
                    onCycleModeChanged = onCycleModeChanged,
                    onColorModeChanged = onColorModeChanged,
                    onOpenFullscreenVisualizer = onOpenFullscreenVisualizer,
                    onDismiss = onDismiss,
                    appColors = appColors
                )
                }
            }
            }
        }
        }
    }

    if (showEditorSheet) {
        CustomMilkdropEditorSheet(
            initialPreset = editingPresetData,
            onDismiss = { showEditorSheet = false },
            onSave = { savedData ->
                coroutineScope.launch {
                    val savedPreset = CustomMilkdropManager.saveCustomPreset(context, savedData)
                    val visualizerPreset = VisualizerPreset(
                        id = savedPreset.id,
                        name = savedPreset.name,
                        category = VisualizerCategory.OBSIDIAN_MILKDROP,
                        description = savedPreset.description,
                        primaryColor = savedPreset.primaryColor,
                        secondaryColor = savedPreset.secondaryColor
                    )
                    onSelectPreset(visualizerPreset)
                    Toast.makeText(context, "Preset '${savedPreset.name}' saved and activated!", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    if (showProceduralStudio) {
        com.anuj.obsidian.ui.visualizer.VisualizerStudioSheet(
            albumPrimaryColor = appColors.primary,
            albumSecondaryColor = appColors.secondary,
            albumAccentColor = appColors.tertiary,
            isPlaying = com.anuj.obsidian.ObsidianApplication.playerManager.playWhenReady(),
            onPresetSaved = { visualizerPreset ->
                onSelectPreset(visualizerPreset)
            },
            onDismiss = { showProceduralStudio = false }
        )
    }
}
