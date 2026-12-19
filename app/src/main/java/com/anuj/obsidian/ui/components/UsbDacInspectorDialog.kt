package com.anuj.obsidian.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.formatFixed
import java.util.Locale
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val UsbBannerShape = ObsidianShapes.Dp14
private val UsbActionShape = ObsidianShapes.Dp12
private val UsbRowShape = ObsidianShapes.Dp10
private val UsbPillShape = ObsidianShapes.Dp6

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsbDacInspectorDialog(
    onDismiss: () -> Unit,
    viewModel: com.anuj.obsidian.ui.ObsidianViewModel? = null,
    playbackSpeed: Float = 1.0f,
    playbackPitch: Float = 1.0f,
    currentTrackSampleRate: String = "",
    currentTrackBitDepth: String = "",
    onResetPlaybackParams: (() -> Unit)? = null
) {
    val appColors = ObsidianTheme.colors
    val dacInfo by UsbDacOutputManager.dacInfo.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var showLatencyProfiler by remember { mutableStateOf(false) }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            
        onDismissRequest = onDismiss,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(appColors.textMuted.copy(alpha = 0.4f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 36.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showLatencyProfiler) {
                        MornyeIconButton(
                            onClick = { showLatencyProfiler = false },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("usb_dac_latency_back")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Hardware Audio Sink",
                                tint = appColors.textPrimary
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.Usb,
                            contentDescription = null,
                            tint = if (dacInfo.isConnected) appColors.goldAccent else appColors.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = if (showLatencyProfiler) "AUDIO LATENCY & BUFFER PROFILER" else "HARDWARE AUDIO SINK",
                        color = appColors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.1.sp
                    )
                }

                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("usb_dac_inspector_close")
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close Hardware Audio Sink Inspector",
                        tint = appColors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (showLatencyProfiler) {
                AudioLatencyDiagnosticPanel(
                    context = context,
                    clipboardManager = clipboardManager
                )
                return@Column
            }

            // Active Hardware Banner
            Surface(
                shape = UsbBannerShape,
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = UsbBannerShape,
                        containerColor = appColors.surfaceCard,
                        borderColor = if (dacInfo.isConnected) appColors.goldAccent else appColors.surfaceBorder,
                        elevated = dacInfo.isConnected,
                        accentTint = if (dacInfo.isConnected) appColors.goldAccent else null,
                        accentBlend = 0.12f
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dacInfo.classification.label.uppercase(Locale.US),
                            color = if (dacInfo.isConnected) appColors.goldAccent else appColors.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.0.sp
                        )

                        Surface(
                            shape = UsbPillShape,
                            color = if (dacInfo.isBitPerfect) appColors.goldAccent.copy(alpha = 0.22f) else appColors.primary.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = when {
                                    dacInfo.isApi34BitPerfectMixerActive -> "DIRECT BIT-PERFECT"
                                    dacInfo.isBitPerfect -> "BIT-PERFECT"
                                    else -> "SYSTEM MIX"
                                },
                                color = if (dacInfo.isBitPerfect) appColors.goldAccent else appColors.primary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = dacInfo.deviceName.ifBlank { "Internal Audio Output" },
                        color = appColors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = dacInfo.hardwareRoutingStatus,
                        color = appColors.textSecondary,
                        fontSize = 12.5.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "STREAM & HARDWARE PROPERTIES",
                color = appColors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SpecRow(label = "Active Stream Rate", value = dacInfo.currentStreamSampleRate, isHighlight = true)
                SpecRow(label = "Active Bit Depth", value = dacInfo.currentStreamBitDepth, isHighlight = true)
                SpecRow(
                    label = "Live Sink Config",
                    value = "${dacInfo.actualSinkSampleRateHz} Hz • ${UsbDacOutputManager.getEncodingName(dacInfo.actualSinkEncoding)} (${dacInfo.actualSinkChannelCount}ch)"
                )
                SpecRow(
                    label = "Mixer Pipeline",
                    value = dacInfo.mixerBehaviorLabel,
                    isHighlight = dacInfo.isApi34BitPerfectMixerActive
                )
                SpecRow(
                    label = "Audio Offload",
                    value = when {
                        dacInfo.offloadActiveBySink -> "Hardware Offload Active"
                        dacInfo.isOffloadSupported -> "Hardware Offload Eligible"
                        else -> "PCM Software Path"
                    }
                )
                SpecRow(
                    label = "Buffer / Latency",
                    value = "${dacInfo.outputFramesPerBuffer} frames (~${dacInfo.estimatedLatencyMs} ms)"
                )
                SpecRow(
                    label = "Max Hardware Rate",
                    value = if (dacInfo.maxSampleRate > 0) {
                        val enc = dacInfo.encodings.lastOrNull()
                        if (enc != null) "${dacInfo.maxSampleRate / 1000} kHz • $enc" else "${dacInfo.maxSampleRate / 1000} kHz"
                    } else {
                        "Device Default"
                    }
                )
                SpecRow(label = "Direct DSD / DoP", value = if (dacInfo.isDoPSupported) "Supported (DoP v1.1)" else "PCM Only")
                SpecRow(
                    label = "Supported Rates",
                    value = if (dacInfo.sampleRates.isEmpty()) {
                        "System Default"
                    } else {
                        dacInfo.sampleRates.joinToString(", ") {
                            if (it % 1000 == 0) "${it / 1000}k" else "${formatFixed(it / 1000.0, 1)}k"
                        }
                    }
                )
                SpecRow(label = "Audio Underruns", value = "${dacInfo.audioUnderrunCount}")
            }

            Spacer(modifier = Modifier.height(16.dp))
            if (viewModel != null) {
                AudioTroubleshootingCard(viewModel = viewModel)
            } else {
                val btInfo by com.anuj.obsidian.util.BluetoothAudioCodecManager.bluetoothAudioInfo.collectAsStateWithLifecycle()
                val obsidianDsp by com.anuj.obsidian.ui.dsp.ObsidianDspEngine.dspState.collectAsStateWithLifecycle()
                val fallbackSnapshot = remember(
                    dacInfo,
                    btInfo,
                    obsidianDsp,
                    playbackSpeed,
                    playbackPitch,
                    currentTrackSampleRate,
                    currentTrackBitDepth
                ) {
                    com.anuj.obsidian.audio.diagnostics.buildAudioTroubleshootingSnapshot(
                        dacInfo = dacInfo,
                        btInfo = btInfo,
                        obsidianDsp = obsidianDsp,
                        dspState = com.anuj.obsidian.data.model.DspState(isBitPerfectDac = dacInfo.isBitPerfect),
                        settings = com.anuj.obsidian.data.model.AppSettings(
                            dualDeckAutoMixEnabled = false,
                            dualDeckAAudioLowLatency = false,
                            dualDeckReplayGainMode = "OFF"
                        ),
                        playbackSpeed = playbackSpeed,
                        playbackPitch = playbackPitch,
                        currentTrackSampleRate = currentTrackSampleRate,
                        currentTrackBitDepth = currentTrackBitDepth
                    )
                }
                AudioTroubleshootingContent(
                    snapshot = fallbackSnapshot,
                    onResetToStandardPlayback = {
                        com.anuj.obsidian.ui.dsp.ObsidianDspEngine.updateState {
                            it.copy(
                                isMasterEnabled = false,
                                isBassEnabled = false,
                                isClarityEnabled = false,
                                isFieldSurroundEnabled = false,
                                isTubeEnabled = false,
                                isConvolverEnabled = false,
                                isDdcEnabled = false,
                                isDynamicSystemEnabled = false,
                                isEqEnabled = false,
                                eqGains = List(it.eqGains.size.coerceAtLeast(10)) { 0f },
                                preampGainDb = 0f,
                                isParametricEqEnabled = false
                            )
                        }
                        UsbDacOutputManager.setBitPerfectPreference(false)
                        onResetPlaybackParams?.invoke()
                        android.widget.Toast.makeText(
                            context,
                            "Switched back to standard playback",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            MornyeButton(
                onClick = { showLatencyProfiler = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = computeContrastOnColor(appColors.primary)
                ),
                shape = UsbActionShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("usb_dac_open_latency_profiler")
            ) {
                Icon(
                    imageVector = Icons.Default.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Measure Latency & Hi-Res Buffers",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun SpecRow(label: String, value: String, isHighlight: Boolean = false) {
    val appColors = ObsidianTheme.colors
    Surface(
        shape = UsbRowShape,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = UsbRowShape,
                containerColor = appColors.surfaceCard,
                borderColor = if (isHighlight) appColors.secondary.copy(alpha = 0.4f) else appColors.surfaceBorder,
                elevated = isHighlight,
                accentTint = if (isHighlight) appColors.secondary else null,
                accentBlend = 0.08f
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, color = appColors.textSecondary, fontSize = 12.5.sp)
            Text(
                text = value,
                color = if (isHighlight) appColors.secondary else appColors.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
