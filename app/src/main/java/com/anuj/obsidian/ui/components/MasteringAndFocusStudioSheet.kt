package com.anuj.obsidian.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.mastering.FocusFrequencyPreset
import com.anuj.obsidian.audio.mastering.MasteringAndAcousticIntelligenceEngine
import com.anuj.obsidian.audio.mastering.NeuralFocusSynthController
import com.anuj.obsidian.audio.mastering.SetlistArcMode
import com.anuj.obsidian.audio.mastering.SetlistArcResult
import com.anuj.obsidian.audio.mastering.TrueLosslessIntegrityReport
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.anuj.obsidian.ui.components.mornye.MornyeSlider
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeDragHandle
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val MasteringTabLabels = listOf("True-Lossless & DR", "Neural Focus Synth", "Setlist Arc DJ")
private val MasteringCardShape16 = ObsidianShapes.Dp16
private val MasteringCardShape14 = ObsidianShapes.Dp14
private val MasteringChipShape12 = ObsidianShapes.Dp12
private val MasteringItemShape10 = ObsidianShapes.Dp10
private val MasteringBadgeShape8 = ObsidianShapes.Dp8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MasteringAndFocusStudioSheet(
    currentTrack: DownloadedTrack,
    candidateTracks: List<DownloadedTrack>,
    onApplySetlistArc: (List<QueueEntry>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Lossless & DR Inspector, 1 = Neural Focus Synth, 2 = DJ Setlist Arc

    var integrityReport by remember(currentTrack.id) {
        mutableStateOf<TrueLosslessIntegrityReport?>(null)
    }

    LaunchedEffect(currentTrack.id) {
        integrityReport = withContext(Dispatchers.Default) {
            MasteringAndAcousticIntelligenceEngine.inspectTrackLosslessIntegrity(
                context = context,
                track = currentTrack
            )
        }
    }

    val isFocusRunning by NeuralFocusSynthController.isRunning.collectAsStateWithLifecycle()
    val activeFocusPreset by NeuralFocusSynthController.activePreset.collectAsStateWithLifecycle()
    val focusMasterLevel by NeuralFocusSynthController.masterLevel.collectAsStateWithLifecycle()
    val focusNoiseBlend by NeuralFocusSynthController.noiseBlend.collectAsStateWithLifecycle()

    var selectedArcMode by remember { mutableStateOf(SetlistArcMode.WARMUP_TO_PEAK) }
    val useAsyncArc = candidateTracks.size > 150
    val syncArcResult = remember(currentTrack.id, candidateTracks, selectedArcMode, useAsyncArc) {
        if (useAsyncArc) {
            null
        } else {
            MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                anchorTrack = currentTrack,
                candidates = candidateTracks,
                arcMode = selectedArcMode
            )
        }
    }
    var asyncArcResult by remember {
        mutableStateOf(
            SetlistArcResult(
                mode = selectedArcMode,
                orderedTracks = listOf(currentTrack),
                averageHarmonicScorePercent = 100,
                bpmSpanLabel = "Analyzing...",
                keyJourneyPreview = "…"
            )
        )
    }
    LaunchedEffect(currentTrack.id, candidateTracks, selectedArcMode, useAsyncArc) {
        if (useAsyncArc) {
            asyncArcResult = withContext(Dispatchers.Default) {
                MasteringAndAcousticIntelligenceEngine.buildDjSetlistEnergyArc(
                    anchorTrack = currentTrack,
                    candidates = candidateTracks,
                    arcMode = selectedArcMode
                )
            }
        }
    }
    val arcResult = syncArcResult ?: asyncArcResult

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            dragHandle = { MornyeDragHandle() },
            
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("mastering_focus_studio_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .graphicsLayer {
                                shape = CircleShape
                                clip = true
                            }
                            .background(colors.primary.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (activeTab) {
                                0 -> Icons.Default.Verified
                                1 -> Icons.Default.Waves
                                else -> Icons.Default.AutoAwesome
                            },
                            contentDescription = "Mastering & Acoustic Lab",
                            tint = colors.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Mastering & Acoustic Lab",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${currentTrack.title} • ${currentTrack.artist}",
                            fontSize = 12.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_mastering_lab_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Mastering Lab",
                        tint = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 3-Mode Tab Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = MasteringCardShape14,
                        containerColor = colors.surfaceCard,
                        borderColor = colors.surfaceBorder
                    )
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MasteringTabLabels.forEachIndexed { idx, label ->
                    val selected = activeTab == idx
                    Surface(
                        color = if (selected) colors.primary else Color.Transparent,
                        shape = MasteringItemShape10,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { activeTab = idx }
                            .testTag("mastering_tab_$idx")
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) colors.background else colors.textSecondary,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            when (activeTab) {
                0 -> {
                    val report = integrityReport
                    if (report != null) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(410.dp),
                            contentPadding = PaddingValues(bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item(key = "mastering_verdict_card", contentType = "mastering_verdict_card") {
                                Surface(
                                    color = Color.Transparent,
                                    shape = MasteringCardShape16,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .obsidianMaterialSurface(
                                            shape = MasteringCardShape16,
                                            containerColor = colors.surfaceCard,
                                            borderColor = colors.primary.copy(alpha = 0.35f),
                                            elevated = true,
                                            accentTint = colors.primary,
                                            accentBlend = 0.08f
                                        )
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "SPECTRAL AUTHENTICITY VERDICT",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = colors.primary
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = report.authenticityVerdict,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = colors.textPrimary
                                                )
                                                Text(
                                                    text = report.claimedFormat,
                                                    fontSize = 11.5.sp,
                                                    color = colors.textSecondary
                                                )
                                            }
                                            Surface(
                                                color = colors.primary.copy(alpha = 0.22f),
                                                shape = MasteringChipShape12
                                            ) {
                                                Text(
                                                    text = "DR${report.dynamicRangeDrScore}",
                                                    fontSize = 18.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = colors.primary,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(14.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            MasteringMetricCell("SPECTRAL CUTOFF", "${report.effectiveCutoffHz / 1000.0} kHz")
                                            MasteringMetricCell("CREST FACTOR", "${formatFixed(report.crestFactorDb, 1)} dB")
                                            MasteringMetricCell("CLIPPED PEAKS", "${report.clippedSamplesCount} smp")
                                            MasteringMetricCell("CONFIDENCE", "${report.authenticityConfidencePercent}%")
                                        }
                                    }
                                }
                            }

                            item(key = "mastering_spectral_chart", contentType = "mastering_spectral_chart") {
                                Surface(
                                    color = Color.Transparent,
                                    shape = MasteringCardShape16,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .obsidianMaterialSurface(
                                            shape = MasteringCardShape16,
                                            containerColor = colors.surfaceCard,
                                            borderColor = colors.surfaceBorder
                                        )
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Text(
                                            text = "32-Band Ultrasonic & Nyquist Spectral Roll-Off (0 Hz – ${report.nyquistHz / 1000} kHz)",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.textPrimary
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        val barAccent = colors.primary
                                        val barSecondary = colors.secondary
                                        val bgTrack = colors.background
                                        Canvas(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(92.dp)
                                        ) {
                                            val bins = report.bandEnergiesDb
                                            if (bins.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
                                            val count = bins.size
                                            val slotW = size.width / count
                                            val barW = (slotW * 0.72f).coerceAtLeast(3f)

                                            for (i in 0 until count) {
                                                val rawDb = bins[i]
                                                val db = if (rawDb.isFinite()) rawDb.coerceIn(-96f, 0f) else -96f
                                                val norm = ((db + 96f) / 96f).coerceIn(0.06f, 1f)
                                                val barH = size.height * norm
                                                val x = i * slotW + (slotW - barW) * 0.5f

                                                drawRoundRect(
                                                    color = bgTrack,
                                                    topLeft = Offset(x, 0f),
                                                    size = Size(barW, size.height),
                                                    cornerRadius = CornerRadius(4f, 4f)
                                                )
                                                drawRoundRect(
                                                    color = if (i >= 22) barSecondary else barAccent,
                                                    topLeft = Offset(x, size.height - barH),
                                                    size = Size(barW, barH),
                                                    cornerRadius = CornerRadius(4f, 4f)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("1 kHz", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                            Text("8 kHz", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                            Text("16 kHz (Lossy Shelf)", fontSize = 10.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                                            Text("${report.nyquistHz / 1000} kHz", fontSize = 10.sp, color = colors.primary, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(410.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item(key = "focus_toggle_button", contentType = "focus_toggle_button") {
                            MornyeButton(
                                onClick = { NeuralFocusSynthController.toggle() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isFocusRunning) colors.secondary else colors.primary,
                                    contentColor = colors.background
                                ),
                                shape = MasteringCardShape14,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("toggle_neural_focus_synth_button")
                            ) {
                                Icon(
                                    imageVector = if (isFocusRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = "Toggle Neural Focus Synth",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isFocusRunning) {
                                        "Stop Neural Focus Overlay (${activeFocusPreset.title})"
                                    } else {
                                        "Start Neural Binaural & Solfeggio Overlay"
                                    },
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        itemsIndexed(
                            items = FocusFrequencyPreset.entries,
                            key = { _, preset -> preset.name },
                            contentType = { _, _ -> "focus_frequency_preset" }
                        ) { idx, preset ->
                            val isSelected = activeFocusPreset == preset
                            Surface(
                                color = Color.Transparent,
                                shape = MasteringCardShape14,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = MasteringCardShape14,
                                        containerColor = colors.surfaceCard,
                                        borderColor = if (isSelected) colors.primary else colors.surfaceBorder,
                                        elevated = isSelected,
                                        accentTint = if (isSelected) colors.primary else null,
                                        accentBlend = 0.14f
                                    )
                                    .clickable { NeuralFocusSynthController.selectPreset(preset) }
                                    .testTag("focus_preset_$idx")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = preset.title,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) colors.primary else colors.textPrimary
                                        )
                                        Text(
                                            text = preset.subtitle,
                                            fontSize = 11.5.sp,
                                            color = colors.textSecondary
                                        )
                                    }
                                    Surface(
                                        color = colors.primary.copy(alpha = 0.22f),
                                        shape = MasteringBadgeShape8
                                    ) {
                                        Text(
                                            text = "${preset.binauralBeatHz.toInt()} Hz • ${preset.noiseType}",
                                            fontSize = 10.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "focus_sliders_card", contentType = "focus_sliders_card") {
                            Surface(
                                color = Color.Transparent,
                                shape = MasteringCardShape14,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .obsidianMaterialSurface(
                                        shape = MasteringCardShape14,
                                        containerColor = colors.surfaceCard,
                                        borderColor = colors.surfaceBorder
                                    )
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Overlay Master Gain", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                        Text("${(focusMasterLevel * 100).toInt()}%", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                                    }
                                    MornyeSlider(
                                        value = focusMasterLevel,
                                        onValueChange = { NeuralFocusSynthController.setMasterLevel(it) },
                                        valueRange = 0.02f..0.75f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = colors.primary,
                                            activeTrackColor = colors.primary
                                        )
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Acoustic Noise Bed Blend", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                        Text("${(focusNoiseBlend * 100).toInt()}%", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                                    }
                                    MornyeSlider(
                                        value = focusNoiseBlend,
                                        onValueChange = { NeuralFocusSynthController.setNoiseBlend(it) },
                                        valueRange = 0f..1f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = colors.primary,
                                            activeTrackColor = colors.primary
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(410.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SetlistArcMode.entries.forEachIndexed { idx, mode ->
                                val selected = selectedArcMode == mode
                                MornyeSurface(
                                    color = if (selected) colors.primary else colors.surfaceCard,
                                    shape = MasteringItemShape10,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { selectedArcMode = mode }
                                        .testTag("arc_mode_$idx")
                                ) {
                                    Text(
                                        text = mode.title.substringBefore(" "),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) colors.background else colors.textSecondary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Surface(
                            color = Color.Transparent,
                            shape = MasteringCardShape14,
                            modifier = Modifier
                                .fillMaxWidth()
                                .obsidianMaterialSurface(
                                    shape = MasteringCardShape14,
                                    containerColor = colors.surfaceCard,
                                    borderColor = colors.primary.copy(alpha = 0.35f),
                                    elevated = true,
                                    accentTint = colors.primary,
                                    accentBlend = 0.08f
                                )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = selectedArcMode.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = selectedArcMode.description,
                                    fontSize = 11.5.sp,
                                    color = colors.textSecondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Harmonic Continuity: ${arcResult.averageHarmonicScorePercent}% • ${arcResult.bpmSpanLabel} • Keys: ${arcResult.keyJourneyPreview}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.primary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        MornyeButton(
                            onClick = {
                                val entries = MasteringAndAcousticIntelligenceEngine.toQueueEntries(
                                    arcResult.orderedTracks.drop(1)
                                )
                                onApplySetlistArc(entries)
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.background
                            ),
                            shape = MasteringCardShape14,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("apply_dj_setlist_arc_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = "Apply DJ Setlist Arc",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Commit Setlist Energy Arc (${arcResult.orderedTracks.size} Tracks)",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(
                                arcResult.orderedTracks,
                                key = { index, t ->
                                    if (t.id > 0L) "arc_${t.id}_$index" else "arc_${t.localFilePath.ifBlank { "${t.title}_${t.artist}" }}_$index"
                                },
                                contentType = { _, _ -> "setlist_arc_track" }
                            ) { idx, track ->
                                val keyAndBpmBadge = remember(track.id, track.musicalKey, track.bpm) {
                                    val keyStr = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.resolveCamelotCode(track).toString()
                                    val bpmVal = com.anuj.obsidian.audio.dj.HarmonicAutomixEngine.resolveEffectiveBpm(track).toInt()
                                    "$keyStr • $bpmVal BPM"
                                }
                                Surface(
                                    color = Color.Transparent,
                                    shape = MasteringItemShape10,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .obsidianMaterialSurface(
                                            shape = MasteringItemShape10,
                                            containerColor = colors.surfaceCard,
                                            borderColor = colors.surfaceBorder
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${idx + 1}. ${track.title}",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = track.artist,
                                                fontSize = 11.sp,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = keyAndBpmBadge,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasteringMetricCell(label: String, value: String) {
    val colors = ObsidianTheme.colors
    Column {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textMuted
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary
        )
    }
}
