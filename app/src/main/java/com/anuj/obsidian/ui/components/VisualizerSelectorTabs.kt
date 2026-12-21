package com.anuj.obsidian.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.visualizer.CustomMilkdropManager
import com.anuj.obsidian.ui.visualizer.FreeVisualizerType
import com.anuj.obsidian.ui.visualizer.MilkdropCustomPresetData
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import com.anuj.obsidian.ui.visualizer.VisualizerCategory
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.ui.visualizer.VisualizerPreset
import kotlinx.coroutines.launch

private val TabSearchFieldShape = ObsidianShapes.Dp10
private val TabPresetBadgeShape = ObsidianShapes.Dp8
private val TabPresetCardShape = ObsidianShapes.Dp12
private val TabPresetCategoryPillShape = ObsidianShapes.Dp6
private val TabPresetTagShape = ObsidianShapes.Dp4
private val TabMilkdropHeaderShape = ObsidianShapes.Dp14

@Composable
internal fun VisualizerShadersTab(
    allPresets: List<VisualizerPreset>,
    filteredPresets: List<VisualizerPreset>,
    categoryCounts: Map<VisualizerCategory, Int>,
    selectedCategory: VisualizerCategory?,
    onSelectCategory: (VisualizerCategory?) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedPresetId: Int,
    onSelectPreset: (VisualizerPreset) -> Unit,
    appColors: AppThemePalette
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "shaders_search_bar", contentType = "search_bar") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search GPU shaders...", fontSize = 12.sp, color = appColors.textMuted) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(16.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        IconButton(onClick = { onSearchQueryChange("") }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear",
                                tint = appColors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = TabSearchFieldShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            )
        }

        item(key = "shaders_category_row", contentType = "category_chip_row") {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "category_all", contentType = "visualizer_category") {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = {
                            onSelectCategory(null)
                            com.anuj.obsidian.ObsidianApplication.repository.persistVisualizerStyleCategory("ALL")
                        },
                        label = { Text("All (${allPresets.size})", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = appColors.primary,
                            selectedLabelColor = appColors.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            labelColor = appColors.textSecondary
                        )
                    )
                }

                items(
                    items = VisualizerCategory.entries,
                    key = { it.name },
                    contentType = { "visualizer_category" }
                ) { cat ->
                    val count = categoryCounts[cat] ?: 0
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = {
                            onSelectCategory(cat)
                            val catCode = when (cat) {
                                VisualizerCategory.OBSIDIAN_MILKDROP -> "MILKDROP"
                                VisualizerCategory.SPECTRUM_BARS -> "BARS"
                                VisualizerCategory.CIRCULAR_RADIAL -> "CIRCULAR"
                                VisualizerCategory.WAVEFORMS_CURVES -> "WAVEFORM"
                                VisualizerCategory.PARTICLES_CONSTELLATIONS -> "PARTICLES"
                                else -> "ALL"
                            }
                            com.anuj.obsidian.ObsidianApplication.repository.persistVisualizerStyleCategory(catCode)
                        },
                        label = { Text("${cat.displayName} ($count)", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = appColors.primary,
                            selectedLabelColor = appColors.onPrimary,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                            labelColor = appColors.textSecondary
                        )
                    )
                }
            }
        }

        itemsIndexed(
            items = filteredPresets,
            key = { index, preset -> "preset_${preset.id}_$index" },
            contentType = { _, _ -> "visualizer_preset" }
        ) { _, preset ->
            val isSelected = preset.id == selectedPresetId
            val badgeBrush = remember(preset.primaryColor, preset.secondaryColor) {
                Brush.linearGradient(listOf(preset.primaryColor, preset.secondaryColor))
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectPreset(preset) },
                shape = TabPresetCardShape,
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                ),
                border = BorderStroke(
                    0.75.dp,
                    if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(badgeBrush, TabPresetBadgeShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = remember(preset.primaryColor) { computeContrastOnColor(preset.primaryColor) },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "#${preset.id} ${preset.name}",
                            color = if (isSelected) appColors.primary else appColors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = preset.description,
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1
                        )
                    }

                    Surface(
                        shape = TabPresetCategoryPillShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                    ) {
                        Text(
                            text = preset.category.displayName,
                            color = appColors.textMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun VisualizerFreeTab(
    selectedPresetId: Int,
    onSelectPreset: (VisualizerPreset) -> Unit,
    appColors: AppThemePalette
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(
            items = FreeVisualizerType.entries,
            key = { it.id },
            contentType = { "free_visualizer" }
        ) { freeType ->
            val isSelected = selectedPresetId == freeType.id
            val preset = remember(freeType) { VisualizerLibrary.getPresetById(freeType.id) }
            val badgeBrush = remember(preset.primaryColor, preset.secondaryColor) {
                Brush.linearGradient(listOf(preset.primaryColor, preset.secondaryColor))
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectPreset(preset) },
                shape = TabPresetCardShape,
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                ),
                border = BorderStroke(
                    0.75.dp,
                    if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(badgeBrush, TabPresetBadgeShape),
                        contentAlignment = Alignment.Center
                    ) {
                        val swatchTint = remember(preset.primaryColor) { computeContrastOnColor(preset.primaryColor) }
                        if (isSelected) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = swatchTint)
                        } else {
                            Icon(Icons.Default.Waves, contentDescription = null, tint = swatchTint.copy(alpha = 0.85f))
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = freeType.displayName,
                            color = if (isSelected) appColors.primary else appColors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = preset.description,
                            color = appColors.textSecondary,
                            fontSize = 12.sp
                        )
                    }

                    Surface(
                        shape = TabPresetCategoryPillShape,
                        color = appColors.primary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "FREE",
                            color = appColors.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun VisualizerMilkdropTab(
    selectedPresetId: Int,
    visualizerCycleMode: String,
    builtinMilkdropPresets: List<VisualizerPreset>,
    customPresetsList: List<MilkdropCustomPresetData>,
    milkdropFilterIndex: Int,
    onMilkdropFilterChange: (Int) -> Unit,
    onSelectPreset: (VisualizerPreset) -> Unit,
    onCycleModeChanged: (String) -> Unit,
    onOpenImportPicker: () -> Unit,
    onOpenProceduralStudio: () -> Unit,
    onEditCustomPreset: (MilkdropCustomPresetData) -> Unit,
    appColors: AppThemePalette
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val milkFolder = remember(context) { CustomMilkdropManager.getMilkdropFolder(context) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "milkdrop_header_card", contentType = "milkdrop_header") {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                shape = TabMilkdropHeaderShape,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val milkdropBadgeBrush = remember(appColors.primary, appColors.secondary) {
                            Brush.linearGradient(listOf(appColors.primary, appColors.secondary))
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(milkdropBadgeBrush, TabPresetBadgeShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.GraphicEq, contentDescription = null, tint = appColors.onPrimary, modifier = Modifier.size(18.dp))
                        }
                        Column {
                            Text("MilkDrop 2.0 Engine", fontWeight = FontWeight.Bold, color = appColors.textPrimary, fontSize = 15.sp)
                            Text("Dynamic Equations • Warp Meshes • Custom .milk Files", color = appColors.textSecondary, fontSize = 11.5.sp)
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        shape = TabSearchFieldShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("PRESETS FOLDER", color = appColors.primary, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                Text(milkFolder.absolutePath, color = appColors.textSecondary, fontSize = 11.sp, maxLines = 1)
                            }
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    if (clipboard != null) {
                                        val clip = ClipData.newPlainText("Milkdrop Folder Path", milkFolder.absolutePath)
                                        clipboard.setPrimaryClip(clip)
                                        Toast.makeText(context, "Folder path copied to clipboard!", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy Path", tint = appColors.textSecondary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenImportPicker,
                            shape = TabSearchFieldShape,
                            colors = ButtonDefaults.buttonColors(containerColor = appColors.primary, contentColor = appColors.onPrimary),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Import .milk", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    val count = CustomMilkdropManager.scanAndSyncFolder(context)
                                    Toast.makeText(context, "Folder synced! $count custom preset(s) active.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = TabSearchFieldShape,
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Sync Folder", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = onOpenProceduralStudio,
                            shape = TabSearchFieldShape,
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Studio", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val randomPreset = VisualizerLibrary.generateRandomMilkdropPreset(excludeId = selectedPresetId)
                                onSelectPreset(randomPreset)
                                Toast.makeText(context, "MilkDrop Shuffle: ${randomPreset.name}", Toast.LENGTH_SHORT).show()
                            },
                            shape = TabSearchFieldShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                contentColor = appColors.primary
                            ),
                            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                            modifier = Modifier.weight(1.1f).height(36.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Shuffle MilkDrop", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        val isWildActive = visualizerCycleMode == "random_wild"
                        Button(
                            onClick = {
                                val nextMode = if (isWildActive) "off" else "random_wild"
                                onCycleModeChanged(nextMode)
                                Toast.makeText(
                                    context,
                                    if (nextMode == "random_wild") "Wild Dynamic Auto-Cycle: ON" else "Auto-Cycle: OFF",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            shape = TabSearchFieldShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isWildActive) appColors.primary else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                contentColor = if (isWildActive) appColors.onPrimary else appColors.textPrimary
                            ),
                            border = BorderStroke(0.75.dp, if (isWildActive) appColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.weight(1f).height(36.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (isWildActive) "Wild Dynamic: ON" else "Wild Dynamic", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item(key = "milkdrop_filter_chips", contentType = "filter_chips") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = milkdropFilterIndex == 0,
                    onClick = { onMilkdropFilterChange(0) },
                    label = { Text("All (${builtinMilkdropPresets.size + customPresetsList.size})", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = appColors.primary,
                        selectedLabelColor = appColors.onPrimary
                    )
                )
                FilterChip(
                    selected = milkdropFilterIndex == 1,
                    onClick = { onMilkdropFilterChange(1) },
                    label = { Text("Built-in (${builtinMilkdropPresets.size})", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = appColors.primary,
                        selectedLabelColor = appColors.onPrimary
                    )
                )
                FilterChip(
                    selected = milkdropFilterIndex == 2,
                    onClick = { onMilkdropFilterChange(2) },
                    label = { Text("Bundled & Imported (${customPresetsList.size})", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = appColors.primary,
                        selectedLabelColor = appColors.onPrimary
                    )
                )
            }
        }

        if (milkdropFilterIndex == 0 || milkdropFilterIndex == 2) {
            itemsIndexed(
                items = customPresetsList,
                key = { index, item -> "custom_${item.id}_$index" },
                contentType = { _, _ -> "custom_milkdrop_preset" }
            ) { _, customItem ->
                val isSelected = customItem.id == selectedPresetId
                var showMenu by remember { mutableStateOf(false) }
                val p = remember(customItem.id) { customItem.toPreset() }
                val badgeBrush = remember(p.primaryColor, p.secondaryColor) {
                    Brush.linearGradient(listOf(p.primaryColor, p.secondaryColor))
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val visualizerPreset = VisualizerPreset(
                                id = customItem.id,
                                name = customItem.name,
                                category = VisualizerCategory.OBSIDIAN_MILKDROP,
                                description = customItem.description,
                                primaryColor = p.primaryColor,
                                secondaryColor = p.secondaryColor
                            )
                            onSelectPreset(visualizerPreset)
                        },
                    shape = TabPresetCardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                    ),
                    border = BorderStroke(
                        0.75.dp,
                        if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .background(badgeBrush, TabPresetBadgeShape),
                            contentAlignment = Alignment.Center
                        ) {
                            val swatchTint = remember(p.primaryColor) { computeContrastOnColor(p.primaryColor) }
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = swatchTint)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = swatchTint.copy(alpha = 0.88f), modifier = Modifier.size(20.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    customItem.name,
                                    fontFamily = ObsidianTheme.displayFont,
                                    fontWeight = FontWeight.Bold,
                                    color = appColors.textPrimary,
                                    fontSize = 14.sp,
                                    maxLines = 1
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                val badgeColor = if (customItem.isUserCreated) appColors.secondary else appColors.primary
                                val badgeLabel = if (customItem.isUserCreated) "CUSTOM" else "BUNDLED"
                                Surface(
                                    color = badgeColor.copy(alpha = 0.18f),
                                    shape = TabPresetTagShape,
                                    border = BorderStroke(0.5.dp, badgeColor.copy(alpha = 0.45f))
                                ) {
                                    Text(
                                        badgeLabel,
                                        color = badgeColor,
                                        fontFamily = ObsidianTheme.monoFont,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            val hasFileOrMilk = customItem.sourceFileName != null || !customItem.rawMilkContent.isNullOrBlank()
                            val engineBadge = com.anuj.obsidian.ui.visualizer.resolveEngineBadgeLabel(
                                hasFileOrMilk = hasFileOrMilk,
                                isProjectMLoaded = ProjectMNative.isLoaded
                            )
                            Text(
                                "by ${customItem.author} • $engineBadge",
                                color = appColors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                        if (isSelected) {
                            Surface(
                                color = appColors.primary.copy(alpha = 0.16f),
                                shape = TabPresetCategoryPillShape
                            ) {
                                Text(
                                    "ACTIVE",
                                    color = appColors.primary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Preset Options", tint = appColors.textSecondary)
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Edit in Studio") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        onEditCustomPreset(customItem)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share .milk") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        coroutineScope.launch {
                                            val res = CustomMilkdropManager.exportPresetShareUri(context, customItem)
                                            res.onSuccess { uri ->
                                                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching {
                                                    context.startActivity(android.content.Intent.createChooser(intent, "Share Preset"))
                                                }.onFailure {
                                                    Toast.makeText(context, "No compatible app found to share preset", Toast.LENGTH_SHORT).show()
                                                }
                                            }.onFailure { err ->
                                                Toast.makeText(context, "Share failed: ${err.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Duplicate") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        coroutineScope.launch {
                                            CustomMilkdropManager.duplicatePreset(context, customItem.id)
                                            Toast.makeText(context, "Duplicated preset!", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                val errorColor = MaterialTheme.colorScheme.error
                                DropdownMenuItem(
                                    text = { Text("Delete", color = errorColor) },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = errorColor) },
                                    onClick = {
                                        showMenu = false
                                        coroutineScope.launch {
                                            CustomMilkdropManager.deleteCustomPreset(context, customItem.id)
                                            Toast.makeText(context, "Deleted preset", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (milkdropFilterIndex == 0 || milkdropFilterIndex == 1) {
            itemsIndexed(
                items = builtinMilkdropPresets,
                key = { index, preset -> "builtin_${preset.id}_$index" },
                contentType = { _, _ -> "builtin_milkdrop_preset" }
            ) { _, preset ->
                val isSelected = preset.id == selectedPresetId
                val badgeBrush = remember(preset.primaryColor, preset.secondaryColor) {
                    Brush.linearGradient(listOf(preset.primaryColor, preset.secondaryColor))
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectPreset(preset) },
                    shape = TabPresetCardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                    ),
                    border = BorderStroke(
                        0.75.dp,
                        if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .background(badgeBrush, TabPresetBadgeShape),
                            contentAlignment = Alignment.Center
                        ) {
                            val swatchTint = remember(preset.primaryColor) { computeContrastOnColor(preset.primaryColor) }
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = swatchTint)
                            } else {
                                Icon(Icons.Default.GraphicEq, contentDescription = null, tint = swatchTint.copy(alpha = 0.85f), modifier = Modifier.size(20.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(preset.name, fontWeight = FontWeight.Bold, color = appColors.textPrimary, fontSize = 14.sp)
                            Text("Auvelis GPU demo", color = appColors.textSecondary, fontSize = 11.5.sp)
                        }
                        if (isSelected) {
                            Surface(
                                color = appColors.primary.copy(alpha = 0.16f),
                                shape = TabPresetCategoryPillShape
                            ) {
                                Text(
                                    "ACTIVE",
                                    color = appColors.primary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                coroutineScope.launch {
                                    val copy = CustomMilkdropManager.duplicatePreset(context, preset.id)
                                    if (copy != null) {
                                        Toast.makeText(context, "Duplicated to custom folder!", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate Preset", tint = appColors.textSecondary.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}
