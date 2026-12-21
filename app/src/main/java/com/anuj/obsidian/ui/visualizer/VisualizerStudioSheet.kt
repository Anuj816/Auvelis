package com.anuj.obsidian.ui.visualizer

import androidx.compose.material3.MaterialTheme
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun VisualizerStudioSheet(
    albumPrimaryColor: Color,
    albumSecondaryColor: Color,
    albumAccentColor: Color,
    isPlaying: Boolean,
    onPresetSaved: (VisualizerPreset) -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var params by remember {
        mutableStateOf(
            MilkDropPresetSynthesizer.defaultParamsForArchetype(
                archetype = MilkDropArchetype.NEBULA_VORTEX,
                primaryColor = albumPrimaryColor,
                secondaryColor = albumSecondaryColor,
                accentColor = albumAccentColor
            )
        )
    }

    val effectiveParams = remember(params, albumPrimaryColor, albumSecondaryColor, albumAccentColor) {
        MilkDropPresetSynthesizer.injectAlbumPalette(
            params = params,
            albumPrimary = albumPrimaryColor,
            albumSecondary = albumSecondaryColor,
            albumAccent = albumAccentColor
        )
    }

    var liveMilkContent by remember { mutableStateOf(MilkDropPresetSynthesizer.synthesizePreset(effectiveParams)) }

    // 120ms debounced procedural regeneration (dispatched to GL thread via ProjectMVisualizer)
    LaunchedEffect(effectiveParams) {
        snapshotFlow { effectiveParams }
            .distinctUntilChanged()
            .debounce(120)
            .collect { settled ->
                liveMilkContent = MilkDropPresetSynthesizer.synthesizePreset(settled)
            }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = appColors.background,
        dragHandle = null,
        modifier = Modifier
            .fillMaxSize()
            .testTag("visualizer_studio_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = appColors.primary
                    )
                    Column {
                        Text(
                            text = "Procedural MilkDrop Studio",
                            color = appColors.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Live GLES3 shader & projectm-eval equation synthesizer",
                            color = appColors.textSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = {
                            params = MilkDropPresetSynthesizer.defaultParamsForArchetype(
                                archetype = params.archetype,
                                primaryColor = albumPrimaryColor,
                                secondaryColor = albumSecondaryColor,
                                accentColor = albumAccentColor
                            )
                        },
                        modifier = Modifier.testTag("studio_reset_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reset Preset", tint = appColors.textPrimary)
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("studio_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Studio", tint = appColors.textPrimary)
                    }
                }
            }

            // Live hardware-accelerated preview box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(175.dp)
                    .clip(ObsidianShapes.Dp16)
                    .background(Color.Black)
            ) {
                val studioPresetIr = remember(liveMilkContent, params.presetName) {
                    runCatching {
                        MilkdropPresetParser.parse(liveMilkContent, params.presetName, null)
                    }.getOrNull()
                }
                ProjectMVisualizer(
                    modifier = Modifier.fillMaxSize(),
                    isPlaying = isPlaying,
                    presetPath = null,
                    presetContent = liveMilkContent,
                    presetIR = studioPresetIr,
                    beatSensitivity = effectiveParams.beatSensitivity,
                    meshCols = effectiveParams.meshCols,
                    meshRows = effectiveParams.meshRows,
                    softCutSeconds = effectiveParams.softCutSeconds.toDouble(),
                    smoothPresetTransition = true,
                    onFallbackRequired = {}
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                item(key = "preset_name") {
                    OutlinedTextField(
                        value = params.presetName,
                        onValueChange = { params = params.copy(presetName = it) },
                        label = { Text("Preset Name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = appColors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = appColors.textPrimary,
                            unfocusedTextColor = appColors.textPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("studio_name_input")
                    )
                }

                item(key = "archetypes") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Archetype", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(
                                items = MilkDropArchetype.entries,
                                key = { it.name },
                                contentType = { "milkdrop_archetype_chip" }
                            ) { arch ->
                                val selected = params.archetype == arch
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        params = MilkDropPresetSynthesizer.defaultParamsForArchetype(
                                            archetype = arch,
                                            primaryColor = albumPrimaryColor,
                                            secondaryColor = albumSecondaryColor,
                                            accentColor = albumAccentColor
                                        ).copy(
                                            presetName = arch.displayName,
                                            syncAlbumPalette = params.syncAlbumPalette
                                        )
                                    },
                                    label = { Text(arch.displayName, fontSize = 12.sp) },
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
                }

                item(key = "shaders") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("GLES3 Post-Shader", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(
                                items = MilkDropShaderTemplate.entries,
                                key = { it.name },
                                contentType = { "milkdrop_shader_chip" }
                            ) { shader ->
                                val selected = params.shaderTemplate == shader
                                FilterChip(
                                    selected = selected,
                                    onClick = { params = params.copy(shaderTemplate = shader) },
                                    label = { Text(shader.displayName, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = appColors.secondary,
                                        selectedLabelColor = appColors.onSecondary,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                        labelColor = appColors.textSecondary
                                    )
                                )
                            }
                        }
                    }
                }

                item(key = "album_palette_toggle") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        shape = ObsidianShapes.Dp12,
                        tonalElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Sync Album Art Colors", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text("Live palette injection into wave & border equations", color = appColors.textSecondary, fontSize = 11.sp)
                            }
                            com.anuj.obsidian.ui.components.ObsidianSwitch(
                                checked = params.syncAlbumPalette,
                                onCheckedChange = { params = params.copy(syncAlbumPalette = it) },
                                activeColor = appColors.primary
                            )
                        }
                    }
                }

                item(key = "equation_sliders") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                        shape = ObsidianShapes.Dp12,
                        tonalElevation = 0.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StudioSliderRow("Zoom Base", params.zoomBase, 0.94f..1.10f) { params = params.copy(zoomBase = it) }
                            StudioSliderRow("Bass Zoom", params.bassZoomGain, 0f..0.18f) { params = params.copy(bassZoomGain = it) }
                            StudioSliderRow("Rotation", params.rotSpeed, -0.08f..0.08f) { params = params.copy(rotSpeed = it) }
                            StudioSliderRow("Warp Field", params.warpAmount, 0f..1.2f) { params = params.copy(warpAmount = it) }
                            StudioSliderRow("Trail Decay", params.decay, 0.90f..0.992f) { params = params.copy(decay = it) }
                            StudioSliderRow("Wave Scale", params.waveScale, 0.5f..2.5f) { params = params.copy(waveScale = it) }
                            StudioSliderRow("Beat React", params.beatSensitivity, 0.4f..3.0f) { params = params.copy(beatSensitivity = it) }
                            StudioSliderRow("Soft Cut (s)", params.softCutSeconds, 0.2f..6.0f) { params = params.copy(softCutSeconds = it) }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        coroutineScope.launch {
                            val data = MilkDropPresetSynthesizer.toCustomPresetData(effectiveParams, -1)
                            val res = CustomMilkdropManager.exportPresetShareUri(context, data)
                            res.onSuccess { uri ->
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, "${effectiveParams.presetName}.milk")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Share MilkDrop Preset"))
                                }.onFailure {
                                    Toast.makeText(context, "No compatible app found to share preset", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("studio_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share .milk", fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = {
                        coroutineScope.launch {
                            val saved = CustomMilkdropManager.saveSynthesizedPreset(context, effectiveParams)
                            val visualizerPreset = VisualizerPreset(
                                id = saved.id,
                                name = saved.name,
                                category = VisualizerCategory.OBSIDIAN_MILKDROP,
                                description = saved.description,
                                primaryColor = saved.primaryColor,
                                secondaryColor = saved.secondaryColor
                            )
                            onPresetSaved(visualizerPreset)
                            Toast.makeText(context, "Saved '${saved.name}' to Custom Presets", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    ),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .weight(1.3f)
                        .height(48.dp)
                        .testTag("studio_save_button")
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save & Activate", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun StudioSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    val appColors = ObsidianTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, color = appColors.textPrimary.copy(alpha = 0.88f), fontSize = 11.5.sp, modifier = Modifier.width(86.dp))
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = appColors.primary,
                activeTrackColor = appColors.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatFixed(value, 2),
            color = appColors.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(42.dp)
        )
    }
}
