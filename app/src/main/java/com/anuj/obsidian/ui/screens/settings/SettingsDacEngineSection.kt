package com.anuj.obsidian.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.dac.UsbDacManager
import com.anuj.obsidian.audio.dualdeck.PlaybackEngineCore
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.components.AudioLatencyDiagnosticSheet
import com.anuj.obsidian.ui.components.UsbDacInspectorDialog
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.util.formatFixed
import com.anuj.obsidian.util.formatSignedFixed

private val DacReplayGainModes = listOf(
    "SMART_AUTO" to "Smart Auto",
    "TRACK_GAIN" to "Track",
    "ALBUM_GAIN" to "Album",
    "OFF" to "Bypass"
)
private val DacTargetRates = listOf("Native Bit-Perfect", "44.1 kHz Standard", "48.0 kHz Studio")
private val DacCanvasPresets = listOf(
    Pair("cosmic_nebula", "Cosmic Nebula"),
    Pair("liquid_aurora", "Liquid Aurora"),
    Pair("vinyl_turntable", "Vinyl Turntable"),
    Pair("cyberpunk_grid", "Cyberpunk Grid"),
    Pair("vacuum_tube", "Tube Glow"),
    Pair("audio_reactive_waves", "Harmonic Waves")
)
private val DacShape14 = ObsidianShapes.Dp14
private val DacShape12 = ObsidianShapes.Dp12
private val DacShape10 = ObsidianShapes.Dp10
private val DacShape8 = ObsidianShapes.Dp8
private val DacShape6 = ObsidianShapes.Dp6

fun LazyListScope.settingsDacEngineSection(
    dspState: DspState,
    settings: AppSettings,
    sleepTimerMinutes: Int?,
    viewModel: ObsidianViewModel,
    onManageFolders: () -> Unit
) {
    item {
        val colors = ObsidianTheme.colors
        val dacStatus by UsbDacManager.dacStatus.collectAsStateWithLifecycle()
        val dacInfo by UsbDacOutputManager.dacInfo.collectAsStateWithLifecycle()
        val dualDeckTelemetry by viewModel.dualDeckEngineTelemetry.collectAsStateWithLifecycle()
        var showDacInspector by remember { mutableStateOf(false) }
        var showLatencyDiagnostic by remember { mutableStateOf(false) }

        if (showDacInspector) {
            UsbDacInspectorDialog(
                onDismiss = { showDacInspector = false },
                viewModel = viewModel
            )
        }

        if (showLatencyDiagnostic) {
            AudioLatencyDiagnosticSheet(
                lowLatencyPipelineEnabled = settings.dualDeckAAudioLowLatency,
                onDismiss = { showLatencyDiagnostic = false }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsStudioSectionHeader(
                overline = "AUDIOPHILE HARDWARE PIPELINE",
                title = "Audio Engine & DAC Pipeline",
                subtitle = "Direct USB-C bit-perfect output, dual-deck AutoMix & gapless Float32 mastering",
                icon = Icons.Default.GraphicEq,
                badgeText = if (dspState.isBitPerfectDac) "BIT-PERFECT" else "DUAL-DECK FLOAT32"
            )

            com.anuj.obsidian.ui.components.AudioTroubleshootingCard(viewModel = viewModel)

            // 0. Unified Dual-Deck AutoMix & Low-Latency Engine
            SettingsStudioCard(
                title = "Dual-Deck Audio Engine & AutoMix",
                subtitle = "Beat-aligned dual-deck crossfading, EBU R128 leveling & Float32 low-latency buffer",
                icon = Icons.Default.AutoAwesome,
                trailingHeaderContent = {
                    Surface(
                        shape = ObsidianShapes.Dp8,
                        color = colors.primary.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = dualDeckTelemetry.activeDeck.label,
                            color = colors.primary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            ) {
                // Live Engine Telemetry Strip
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.surfaceBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = dualDeckTelemetry.outputPipelineLabel,
                                color = colors.textPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = if (dualDeckTelemetry.isAutoMixTransitioning) {
                                    "MIX ${(dualDeckTelemetry.autoMixBlendFraction * 100).toInt()}%"
                                } else {
                                    "GAIN ${formatSignedFixed(dualDeckTelemetry.appliedReplayGainDb, 1, includePlusOnZero = true)} dB"
                                },
                                color = colors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        val bpmText = dualDeckTelemetry.detectedBpm.takeIf { it > 0f }
                            ?.let { "${formatFixed(it, 0)} BPM" }
                            ?: "Tempo Ready"
                        val gainModeText = dualDeckTelemetry.replayGainMode.name.replace('_', ' ')
                        val cuedText = if (dualDeckTelemetry.cuedNextTrackId > 0L && dualDeckTelemetry.cuedNextTrackTitle.isNotBlank()) {
                            "Cued: ${dualDeckTelemetry.cuedNextTrackTitle}"
                        } else {
                            "Standby"
                        }
                        Text(
                            text = "$bpmText  ·  $gainModeText  ·  $cuedText",
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1
                        )
                    }
                }

                SettingsStudioToggleRow(
                    title = "Beat-Aligned Dual-Deck AutoMix",
                    description = "Equal-power dual-deck crossfade snapped cleanly to musical bar boundaries",
                    checked = settings.dualDeckAutoMixEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setDualDeckAutoMixConfig(enabled, settings.dualDeckAutoMixDurationSec)
                    },
                    switchTestTag = "switch_automix_engine"
                )

                if (settings.dualDeckAutoMixEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "AutoMix Crossfade Window",
                                color = colors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${formatFixed(settings.dualDeckAutoMixDurationSec, 1)} sec",
                                color = colors.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Slider(
                            value = settings.dualDeckAutoMixDurationSec.coerceIn(1f, 12f),
                            onValueChange = { viewModel.setDualDeckAutoMixConfig(true, it) },
                            valueRange = 1f..12f,
                            steps = 21,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.primary,
                                activeTrackColor = colors.primary,
                                inactiveTrackColor = colors.surfaceElevated
                            ),
                            modifier = Modifier.testTag("automix_duration_slider")
                        )
                    }
                }

                SettingsStudioToggleRow(
                    title = "Low-Latency Float32 Buffer Pipeline",
                    description = "Reduces decoder pre-buffer headroom for responsive scrubbing & AutoMix cues",
                    checked = settings.dualDeckAAudioLowLatency,
                    onCheckedChange = { viewModel.setDualDeckAAudioLowLatency(it) },
                    switchTestTag = "switch_low_latency_float32"
                )

                    Text(
                        text = "EBU R128 / ReplayGain 2.0 Normalization",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DacReplayGainModes.forEach { (rgKey, rgLabel) ->
                            val isSelected = settings.dualDeckReplayGainMode.equals(rgKey, ignoreCase = true)
                            Surface(
                                shape = DacShape10,
                                color = if (isSelected) colors.primary else colors.surfaceElevated,
                                border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.surfaceBorder),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(DacShape10)
                                    .clickable { viewModel.setDualDeckReplayGainMode(rgKey) }
                                    .testTag("dual_deck_rg_${rgKey.lowercase()}")
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                    Text(
                                        text = rgLabel,
                                        color = if (isSelected) computeContrastOnColor(colors.primary) else colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
            }

            // 1. Hardware DAC & Mastering Card
            SettingsStudioCard(
                title = "Hardware Output & Resampling",
                subtitle = "Configure USB DAC bypass, harmonic coloration & target sample rate",
                icon = Icons.Default.Headphones
            ) {
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = if (dacInfo.isConnected || dacStatus.isUsbDacConnected) colors.primary.copy(alpha = 0.12f) else colors.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (dacInfo.isConnected || dacStatus.isUsbDacConnected) colors.primary.copy(alpha = 0.5f) else colors.surfaceBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 64.dp)
                        .clip(ObsidianShapes.Dp14)
                        .clickable { showDacInspector = true }
                        .testTag("settings_usb_dac_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Surface(
                                shape = ObsidianShapes.Dp10,
                                color = if (dacInfo.isConnected) colors.primary.copy(alpha = 0.2f) else colors.surfaceCard,
                                border = BorderStroke(1.dp, colors.surfaceBorder),
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Headphones,
                                        contentDescription = "Hardware DAC",
                                        tint = if (dacInfo.isConnected) colors.primary else colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = dacInfo.deviceName.ifBlank { dacStatus.deviceName },
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${dacInfo.classification.label} • ${dacInfo.outputFramesPerBuffer}f (${dacInfo.estimatedLatencyMs}ms) • Tap to inspect",
                                    color = if (dacInfo.isConnected) colors.primary else colors.textSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                        }

                        val isDirectActive = (dacInfo.isConnected || dacStatus.isUsbDacConnected) && dspState.isBitPerfectDac
                        Surface(
                            shape = ObsidianShapes.Dp6,
                            color = if (isDirectActive) colors.goldAccent else colors.surfaceCard,
                            border = BorderStroke(1.dp, if (isDirectActive) colors.goldAccent else colors.surfaceBorder)
                        ) {
                            Text(
                                text = when {
                                    dacInfo.isApi34BitPerfectMixerActive -> "DIRECT"
                                    isDirectActive -> "BIT-PERFECT"
                                    else -> "ACTIVE"
                                },
                                color = if (isDirectActive) computeContrastOnColor(colors.goldAccent) else colors.primary,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                SettingsStudioToggleRow(
                    title = "Bit-Perfect Direct USB DAC Mode",
                    description = "Bypasses standard Android AudioFlinger mixer for unadulterated high-resolution stream delivery",
                    checked = dspState.isBitPerfectDac,
                    onCheckedChange = { viewModel.setBitPerfectDac(it) },
                    badge = if (dspState.isBitPerfectDac) "DIRECT" else null,
                    switchTestTag = "switch_bit_perfect_dac"
                )

                SettingsStudioToggleRow(
                    title = "Vacuum Tube Even-Harmonic Warmth",
                    description = "Simulates triode tube amplifier 2nd-order harmonic richness",
                    checked = dspState.tubeWarmth,
                    onCheckedChange = { viewModel.toggleTubeWarmth() },
                    switchTestTag = "switch_tube_warmth"
                )

                SettingsStudioToggleRow(
                    title = "Studio Dynamic Range Compression",
                    description = "Balances quiet whispering nuances with loud orchestra peaks",
                    checked = dspState.dynamicRangeCompression,
                    onCheckedChange = { viewModel.toggleDynamicRangeCompression() },
                    switchTestTag = "switch_drc"
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Target Audio Resampling Rate",
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DacTargetRates.forEach { rate ->
                            val isSel = dspState.resamplingRate == rate
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(DacShape10)
                                    .clickable { viewModel.setResamplingRate(rate) },
                                shape = DacShape10,
                                color = if (isSel) colors.primary.copy(alpha = 0.18f) else colors.surfaceElevated,
                                border = BorderStroke(
                                    if (isSel) 1.5.dp else 1.dp,
                                    if (isSel) colors.primary else colors.surfaceBorder
                                )
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)) {
                                    Text(
                                        text = rate,
                                        color = if (isSel) colors.primary else colors.textSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2
                                    )
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = { showLatencyDiagnostic = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.primary
                    ),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                    shape = ObsidianShapes.Dp12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_open_audio_latency_profiler")
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "Audio Output Latency & Hi-Res Buffer Diagnostic",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 2. Dynamic Canvas & Folder Explorer Quick Access Card
            SettingsStudioCard(
                title = "Dynamic Canvas & Directory Explorer",
                subtitle = "Motion artwork backgrounds & recursive folder hierarchy browser",
                icon = Icons.Default.FolderOpen,
                accentColor = colors.goldAccent
            ) {
                SettingsStudioToggleRow(
                    title = "Dynamic Canvas & Animated Covers",
                    description = "Render audio-reactive motion artwork on the player canvas",
                    checked = settings.dynamicCanvasEnabled,
                    onCheckedChange = {
                        viewModel.setDynamicCanvasSettings(it, settings.dynamicCanvasPreset)
                    }
                )

                if (settings.dynamicCanvasEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DacCanvasPresets.forEach { (id, label) ->
                            val isSelected = settings.dynamicCanvasPreset == id
                            Surface(
                                shape = DacShape10,
                                color = if (isSelected) colors.primary else colors.surfaceElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) colors.primary else colors.surfaceBorder
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(DacShape10)
                                    .clickable { viewModel.setDynamicCanvasSettings(true, id) }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                    Text(
                                        text = label,
                                        color = if (isSelected) colors.onPrimary else colors.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.surfaceBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(ObsidianShapes.Dp12)
                        .clickable { onManageFolders() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Folder Hierarchy Tree Explorer",
                                color = colors.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Browse directories with recursive folder quick-play buttons",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        Button(
                            onClick = onManageFolders,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            ),
                            shape = ObsidianShapes.Dp10,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Explore", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // 7. Per-Device DSP Auto-Switch & EBU R128 / BPM / Key Library Analyzer
            val context = androidx.compose.ui.platform.LocalContext.current
            val activeOutputRoute by com.anuj.obsidian.ui.dsp.DspDeviceProfileManager.currentRoute.collectAsStateWithLifecycle()
            SettingsStudioCard(
                title = "Per-Device DSP Auto-Switch & EBU R128 Analyzer",
                subtitle = "Automatic acoustic profile routing & background LUFS / True-Peak / BPM / Camelot Key scanner",
                icon = Icons.Default.Headphones,
                accentColor = colors.primary
            ) {
                SettingsStudioToggleRow(
                    title = "Auto-Switch DSP Profile by Audio Output Route",
                    description = "Automatically saves & restores independent Parametric/10-Band EQ and DSP settings for Speaker, Wired Analog, Bluetooth HD, and USB-C Direct DAC (Active: ${activeOutputRoute.displayName})",
                    checked = settings.autoSwitchDspByDevice,
                    onCheckedChange = { enabled ->
                        viewModel.setAutoSwitchDspByDevice(enabled)
                    },
                    switchTestTag = "switch_per_device_dsp_auto"
                )

                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.surfaceBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "EBU R128 Loudness, BPM & Musical Key Scanner",
                                color = colors.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Analyzes local tracks in background for integrated LUFS, true-peak dBTP, tempo BPM & Camelot key",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        Button(
                            onClick = {
                                viewModel.triggerAudioLibraryAnalysis()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary
                            ),
                            shape = ObsidianShapes.Dp10,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("btn_trigger_r128_analysis")
                        ) {
                            Text("Scan Library", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // 8. Last.fm & ListenBrainz Scrobbling Card
            val pendingScrobbles by viewModel.pendingScrobblesCount.collectAsStateWithLifecycle()
            var lfmApiKey by remember(settings.lastFmApiKey) { mutableStateOf(settings.lastFmApiKey) }
            var lfmSecret by remember(settings.lastFmApiSecret) { mutableStateOf(settings.lastFmApiSecret) }
            var lfmUsername by remember(settings.lastFmUsername) { mutableStateOf(settings.lastFmUsername) }
            var lfmPassword by remember { mutableStateOf("") }
            var lfmSessionKey by remember(settings.lastFmSessionKey) { mutableStateOf(settings.lastFmSessionKey) }
            var lbToken by remember(settings.listenBrainzToken) { mutableStateOf(settings.listenBrainzToken) }
            var scrobbleAuthStatus by remember { mutableStateOf<String?>(null) }

            SettingsStudioCard(
                title = "Last.fm & ListenBrainz Scrobbling",
                subtitle = "Real-time Now Playing & 50%/240s scrobble submission with offline Room retry queue ($pendingScrobbles queued)",
                icon = Icons.Default.Tune,
                accentColor = colors.secondary
            ) {
                SettingsStudioToggleRow(
                    title = "Enable Last.fm Scrobbling",
                    description = if (settings.lastFmSessionKey.isNotBlank()) "Connected as ${settings.lastFmUsername.ifBlank { "Authenticated Session" }}" else "Sign in with Last.fm API credentials below",
                    checked = settings.lastFmEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.saveScrobbleConfig(
                            lastFmEnabled = enabled,
                            lastFmUsername = lfmUsername,
                            lastFmSessionKey = lfmSessionKey,
                            lastFmApiKey = lfmApiKey,
                            lastFmApiSecret = lfmSecret
                        )
                    },
                    switchTestTag = "switch_lastfm_enabled"
                )

                androidx.compose.material3.OutlinedTextField(
                    value = lfmApiKey,
                    onValueChange = { nextKey: String -> lfmApiKey = nextKey },
                    label = { Text("Last.fm API Key", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                androidx.compose.material3.OutlinedTextField(
                    value = lfmSecret,
                    onValueChange = { nextSec: String -> lfmSecret = nextSec },
                    label = { Text("Last.fm Shared Secret", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = lfmUsername,
                        onValueChange = { nextUser: String -> lfmUsername = nextUser },
                        label = { Text("Last.fm Username", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = lfmPassword,
                        onValueChange = { nextPass: String -> lfmPassword = nextPass },
                        label = { Text("Password (for Session)", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (lfmPassword.isNotBlank() && lfmUsername.isNotBlank() && lfmApiKey.isNotBlank() && lfmSecret.isNotBlank()) {
                                viewModel.authenticateLastFmSession(
                                    username = lfmUsername,
                                    password = lfmPassword,
                                    apiKey = lfmApiKey,
                                    apiSecret = lfmSecret,
                                    onResult = { _: Boolean, msg: String ->
                                        scrobbleAuthStatus = msg
                                    }
                                )
                            } else {
                                viewModel.saveScrobbleConfig(
                                    lastFmEnabled = settings.lastFmEnabled,
                                    lastFmUsername = lfmUsername,
                                    lastFmSessionKey = lfmSessionKey,
                                    lastFmApiKey = lfmApiKey,
                                    lastFmApiSecret = lfmSecret
                                )
                                scrobbleAuthStatus = "Saved Last.fm credentials"
                            }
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
                        Text("Authenticate / Save Last.fm", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                SettingsStudioToggleRow(
                    title = "Enable ListenBrainz Scrobbling",
                    description = "Submits open-source ListenBrainz listens & playing_now payloads",
                    checked = settings.listenBrainzEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.saveScrobbleConfig(
                            listenBrainzEnabled = enabled,
                            listenBrainzToken = lbToken
                        )
                    },
                    switchTestTag = "switch_listenbrainz_enabled"
                )

                androidx.compose.material3.OutlinedTextField(
                    value = lbToken,
                    onValueChange = { nextTok: String ->
                        lbToken = nextTok
                        viewModel.saveScrobbleConfig(
                            listenBrainzEnabled = settings.listenBrainzEnabled,
                            listenBrainzToken = nextTok
                        )
                    },
                    label = { Text("ListenBrainz User Token", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                val discordState by viewModel.discordPresenceState.collectAsStateWithLifecycle()
                var discordToken by remember(settings.discordUserToken) { mutableStateOf(settings.discordUserToken) }
                SettingsStudioToggleRow(
                    title = "Discord Rich Presence (Direct)",
                    description = "Connects directly to Discord's Gateway from Auvelis — no Kizzy or DiscordRP companion app needed.",
                    checked = settings.discordRichPresenceEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setDiscordRichPresenceEnabled(enabled)
                    },
                    switchTestTag = "switch_discord_rich_presence"
                )

                androidx.compose.material3.OutlinedTextField(
                    value = discordToken,
                    onValueChange = { nextTok: String -> discordToken = nextTok },
                    label = { Text("Discord User Token", fontSize = 11.sp) },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    supportingText = {
                        Text(
                            text = "Unofficial use of a user token may violate Discord's Terms of Service and can result in account action. Token stays on this device and is excluded from backups.",
                            fontSize = 10.sp
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            viewModel.setDiscordUserToken(discordToken.trim())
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
                        Text("Save Token", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    val statusText = when {
                        !settings.discordRichPresenceEnabled -> "Off"
                        discordState == com.anuj.obsidian.util.DiscordGatewayState.CONNECTING -> "Connecting…"
                        discordState == com.anuj.obsidian.util.DiscordGatewayState.CONNECTED -> "Connected"
                        discordState == com.anuj.obsidian.util.DiscordGatewayState.INVALID_TOKEN -> "Invalid token"
                        discordState == com.anuj.obsidian.util.DiscordGatewayState.ERROR -> "Error (retrying)"
                        settings.discordUserToken.isBlank() -> "Add a token"
                        else -> "Not connected"
                    }
                    Text(
                        text = statusText,
                        color = if (discordState == com.anuj.obsidian.util.DiscordGatewayState.CONNECTED) colors.primary else colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (!scrobbleAuthStatus.isNullOrBlank()) {
                    Text(
                        text = scrobbleAuthStatus.orEmpty(),
                        color = colors.primary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (pendingScrobbles > 0) {
                    Button(
                        onClick = {
                            viewModel.flushPendingScrobblesNow()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceElevated,
                            contentColor = colors.primary
                        ),
                        shape = ObsidianShapes.Dp10,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Flush Queued Scrobbles ($pendingScrobbles)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
