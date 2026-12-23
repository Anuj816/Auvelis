package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.diagnostics.AudioTroubleshootingSnapshot
import com.anuj.obsidian.audio.diagnostics.buildAudioTroubleshootingSnapshot
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.util.BluetoothAudioCodecManager
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val TroubleshootCardShape16 = ObsidianShapes.Dp16
private val TroubleshootBoxShape12 = ObsidianShapes.Dp12
private val TroubleshootChipShape10 = ObsidianShapes.Dp10
private val TroubleshootBadgeShape8 = ObsidianShapes.Dp8

@androidx.compose.runtime.Immutable
private data class AudioTroubleshootingPlayerSlice(
    val speed: Float,
    val pitch: Float,
    val trackId: Long?,
    val sampleRate: String,
    val bitDepth: String
)

@androidx.compose.runtime.Immutable
private data class AudioTroubleshootingSettingsSlice(
    val dualDeckAutoMixEnabled: Boolean,
    val dualDeckAutoMixDurationSec: Float,
    val dualDeckAAudioLowLatency: Boolean,
    val crossfadeDurationSec: Float,
    val skipSilenceEnabled: Boolean,
    val volumeNormalizationEnabled: Boolean,
    val dualDeckReplayGainMode: String
) {
    fun toAppSettingsProjection(): AppSettings = AppSettings(
        dualDeckAutoMixEnabled = dualDeckAutoMixEnabled,
        dualDeckAutoMixDurationSec = dualDeckAutoMixDurationSec,
        dualDeckAAudioLowLatency = dualDeckAAudioLowLatency,
        crossfadeDurationSec = crossfadeDurationSec,
        skipSilenceEnabled = skipSilenceEnabled,
        volumeNormalizationEnabled = volumeNormalizationEnabled,
        dualDeckReplayGainMode = dualDeckReplayGainMode
    )
}

@Composable
fun AudioTroubleshootingCard(
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier
) {
    val dacInfo by UsbDacOutputManager.dacInfo.collectAsStateWithLifecycle()
    val btInfo by BluetoothAudioCodecManager.bluetoothAudioInfo.collectAsStateWithLifecycle()
    val obsidianDsp by ObsidianDspEngine.dspState.collectAsStateWithLifecycle()
    val dspState by viewModel.dspState.collectAsStateWithLifecycle()

    val settingsSlice by remember(viewModel) {
        viewModel.settings.map { s ->
            AudioTroubleshootingSettingsSlice(
                dualDeckAutoMixEnabled = s.dualDeckAutoMixEnabled,
                dualDeckAutoMixDurationSec = s.dualDeckAutoMixDurationSec,
                dualDeckAAudioLowLatency = s.dualDeckAAudioLowLatency,
                crossfadeDurationSec = s.crossfadeDurationSec,
                skipSilenceEnabled = s.skipSilenceEnabled,
                volumeNormalizationEnabled = s.volumeNormalizationEnabled,
                dualDeckReplayGainMode = s.dualDeckReplayGainMode
            )
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let { s ->
            AudioTroubleshootingSettingsSlice(
                dualDeckAutoMixEnabled = s.dualDeckAutoMixEnabled,
                dualDeckAutoMixDurationSec = s.dualDeckAutoMixDurationSec,
                dualDeckAAudioLowLatency = s.dualDeckAAudioLowLatency,
                crossfadeDurationSec = s.crossfadeDurationSec,
                skipSilenceEnabled = s.skipSilenceEnabled,
                volumeNormalizationEnabled = s.volumeNormalizationEnabled,
                dualDeckReplayGainMode = s.dualDeckReplayGainMode
            )
        }
    )

    val playerSlice by remember(viewModel) {
        viewModel.playerState.map { p ->
            AudioTroubleshootingPlayerSlice(
                speed = p.speed,
                pitch = p.pitch,
                trackId = p.currentTrack?.id,
                sampleRate = p.currentTrack?.sampleRate.orEmpty(),
                bitDepth = p.currentTrack?.bitDepth.orEmpty()
            )
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { p ->
            AudioTroubleshootingPlayerSlice(
                speed = p.speed,
                pitch = p.pitch,
                trackId = p.currentTrack?.id,
                sampleRate = p.currentTrack?.sampleRate.orEmpty(),
                bitDepth = p.currentTrack?.bitDepth.orEmpty()
            )
        }
    )

    val snapshot = remember(dacInfo, btInfo, obsidianDsp, dspState, settingsSlice, playerSlice) {
        buildAudioTroubleshootingSnapshot(
            dacInfo = dacInfo,
            btInfo = btInfo,
            obsidianDsp = obsidianDsp,
            dspState = dspState,
            settings = settingsSlice.toAppSettingsProjection(),
            playbackSpeed = playerSlice.speed,
            playbackPitch = playerSlice.pitch,
            currentTrackSampleRate = playerSlice.sampleRate,
            currentTrackBitDepth = playerSlice.bitDepth
        )
    }

    AudioTroubleshootingContent(
        snapshot = snapshot,
        onResetToStandardPlayback = { viewModel.resetToStandardPlayback() },
        modifier = modifier
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioTroubleshootingContent(
    snapshot: AudioTroubleshootingSnapshot,
    onResetToStandardPlayback: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = ObsidianTheme.colors
    val statusAccent = if (snapshot.isStandardPlayback) colors.primary else WarningAmber

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        shape = TroubleshootCardShape16,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("audio_troubleshooting_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Headphones,
                        contentDescription = null,
                        tint = statusAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Audio Troubleshooting",
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = "Active route, sample rate & enabled audio effects",
                            color = colors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
                Surface(
                    shape = TroubleshootBadgeShape8,
                    color = statusAccent.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, statusAccent.copy(alpha = 0.30f))
                ) {
                    Text(
                        text = if (snapshot.isStandardPlayback) "STANDARD" else "${snapshot.activeEffects.size} ACTIVE",
                        color = statusAccent,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Route & Sample Rate Telemetry Rows
            Surface(
                shape = TroubleshootBoxShape12,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TroubleshootKeyValueRow(
                        label = "Output Route",
                        value = "${snapshot.outputRouteName} (${snapshot.outputRouteType})",
                        highlightColor = colors.primary
                    )
                    TroubleshootKeyValueRow(
                        label = "Audio Pipeline",
                        value = snapshot.pipelineMode
                    )
                    TroubleshootKeyValueRow(
                        label = "Source Stream",
                        value = snapshot.sourceSampleRateLabel
                    )
                    TroubleshootKeyValueRow(
                        label = "Output Sample Rate",
                        value = snapshot.outputSampleRateLabel,
                        highlightColor = colors.secondary
                    )
                    TroubleshootKeyValueRow(
                        label = "Resampling / Latency",
                        value = "${snapshot.resamplingNote} · ~${formatFixed(snapshot.estimatedLatencyMs, 1)} ms" +
                            if (snapshot.underrunCount > 0) " · ${snapshot.underrunCount} underruns" else ""
                    )
                }
            }

            // Enabled Effects Section
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (snapshot.activeEffects.isEmpty()) Icons.Default.CheckCircle else Icons.Default.Tune,
                        contentDescription = null,
                        tint = if (snapshot.activeEffects.isEmpty()) colors.primary else WarningAmber,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (snapshot.activeEffects.isEmpty()) {
                            "Enabled Effects: None (Clean Standard Playback)"
                        } else {
                            "Enabled Effects & Modifiers (${snapshot.activeEffects.size})"
                        },
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (snapshot.activeEffects.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        snapshot.activeEffects.forEach { effect ->
                            Surface(
                                shape = TroubleshootChipShape10,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            ) {
                                Text(
                                    text = "${effect.name}: ${effect.detail}",
                                    color = colors.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Quick Switch Back to Standard Playback Button
            Button(
                onClick = onResetToStandardPlayback,
                enabled = !snapshot.isStandardPlayback,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    disabledContentColor = colors.textSecondary
                ),
                shape = TroubleshootBoxShape12,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("audio_troubleshoot_reset_standard_btn")
            ) {
                Icon(
                    imageVector = if (snapshot.isStandardPlayback) Icons.Default.CheckCircle else Icons.Default.RestartAlt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (snapshot.isStandardPlayback) {
                        "Standard Playback Active"
                    } else {
                        "Switch Back to Standard Playback"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun TroubleshootKeyValueRow(
    label: String,
    value: String,
    highlightColor: Color? = null
) {
    val colors = ObsidianTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.5.sp,
            modifier = Modifier.padding(end = 10.dp)
        )
        Text(
            text = value,
            color = highlightColor ?: colors.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
