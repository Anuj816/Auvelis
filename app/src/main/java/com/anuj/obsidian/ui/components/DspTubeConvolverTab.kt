package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.SpatialAudioOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.OBSIDIAN_DDC_PROFILES
import com.anuj.obsidian.data.model.OBSIDIAN_IMPULSE_RESPONSES
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val SAFE_IR_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")
private val TUBE_MODEL_OPTIONS = listOf("6SN7 Triode Master", "12AX7 Vintage Warmth", "300B Audiophile Pure")
private val DspTubeCardShape = ObsidianShapes.Dp14
private val DspTubeItemShape = ObsidianShapes.Dp10
private val DspTubeButtonShape = ObsidianShapes.Dp8
private val DspTubeBadgeShape = ObsidianShapes.Dp4

@Composable
internal fun TubeAndReverbTab(
    dspState: ObsidianDspState,
    appColors: AppThemePalette
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLightPrimary = appColors.primary.red * 0.299f + appColors.primary.green * 0.587f + appColors.primary.blue * 0.114f > 0.5f
    val onPrimaryColor = if (isLightPrimary) Color.Black else Color.White
    val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion
    val colorScheme = MaterialTheme.colorScheme
    val idleCardBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val tubeBorderColor by animateColorAsState(
        targetValue = if (dspState.isTubeEnabled) appColors.primary.copy(alpha = 0.30f) else idleCardBorder,
        animationSpec = colorSpec,
        label = "dsp_tube_card_border"
    )
    val convolverBorderColor by animateColorAsState(
        targetValue = if (dspState.isConvolverEnabled) appColors.primary.copy(alpha = 0.30f) else idleCardBorder,
        animationSpec = colorSpec,
        label = "dsp_convolver_card_border"
    )
    val ddcBorderColor by animateColorAsState(
        targetValue = if (dspState.isDdcEnabled) appColors.secondary.copy(alpha = 0.30f) else idleCardBorder,
        animationSpec = colorSpec,
        label = "dsp_ddc_card_border"
    )

    val customIrLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val (success, persistedPath, displayName) = withContext(Dispatchers.IO) {
                    val irDir = File(context.filesDir, "impulse_responses").apply { mkdirs() }
                    val resolvedName = runCatching {
                        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "custom_impulse.wav"
                    val destFile = File(irDir, resolvedName.replace(SAFE_IR_FILENAME_REGEX, "_"))
                    val copied = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        destFile.exists() && destFile.length() > 44L
                    }.getOrDefault(false)
                    val loaded = if (copied) {
                        ObsidianDspEngine.pcmDspProcessor.convolverEngine.loadImpulseFromFile(destFile.absolutePath)
                    } else {
                        ObsidianDspEngine.pcmDspProcessor.convolverEngine.loadImpulseFromUri(context, uri)
                    }
                    Triple(loaded, if (copied) destFile.absolutePath else uri.toString(), resolvedName)
                }
                if (success) {
                    ObsidianDspEngine.updateState {
                        it.copy(
                            isConvolverEnabled = true,
                            customImpulseFilePath = persistedPath,
                            customImpulseFileName = displayName,
                            selectedImpulseId = "custom_file"
                        )
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Tube Saturation & Analog Warmth Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
            ),
            border = BorderStroke(0.75.dp, tubeBorderColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            shape = DspTubeCardShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "TUBE SATURATION & ANALOG WARMTH",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ObsidianSwitch(
                        checked = dspState.isTubeEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isTubeEnabled = isEnabled) }
                        },
                        activeColor = appColors.primary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isTubeEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("VACUUM TUBE MODEL", color = appColors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TUBE_MODEL_OPTIONS.forEach { tube ->
                                val isSelected = dspState.tubeType == tube
                                ObsidianChoiceChip(
                                    label = tube,
                                    selected = isSelected,
                                    onClick = {
                                        ObsidianDspEngine.updateState { it.copy(tubeType = tube) }
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("SATURATION DRIVE", color = appColors.textSecondary, fontSize = 11.5.sp)
                            Text("${formatFixed(dspState.tubeDrivePercent, 0)} % Drive", color = appColors.primary, fontFamily = ObsidianTheme.monoFont, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                        }
                        Slider(
                            value = dspState.tubeDrivePercent.let { if (it.isFinite()) it.coerceIn(0f, 100f) else 0f },
                            onValueChange = { drive ->
                                ObsidianDspEngine.updateState { it.copy(tubeDrivePercent = drive) }
                            },
                            valueRange = 0f..100f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.primary,
                                activeTrackColor = appColors.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                        )
                    }
                }
            }
        }

        // Convolver Impulse Response Reverb Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
            ),
            border = BorderStroke(0.75.dp, convolverBorderColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            shape = DspTubeCardShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "CONVOLUTION REVERB (IMPULSE RESPONSE)",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ObsidianSwitch(
                        checked = dspState.isConvolverEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isConvolverEnabled = isEnabled) }
                        },
                        activeColor = appColors.primary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isConvolverEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("IMPULSE RESPONSE PRESETS", color = appColors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            ElevatedButton(
                                onClick = { customIrLauncher.launch(arrayOf("audio/wav", "audio/x-wav", "application/octet-stream", "*/*")) },
                                colors = ButtonDefaults.elevatedButtonColors(
                                    containerColor = appColors.primary,
                                    contentColor = onPrimaryColor
                                ),
                                shape = DspTubeButtonShape
                            ) {
                                Text("Load Custom .WAV/.IRS", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))

                        if (dspState.customImpulseFileName.isNotBlank()) {
                            Surface(
                                color = appColors.primary.copy(alpha = 0.14f),
                                shape = DspTubeItemShape,
                                border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("CUSTOM USER IMPULSE", color = appColors.primary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        Text(dspState.customImpulseFileName, color = appColors.textPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Text("USER .WAV", color = appColors.secondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        OBSIDIAN_IMPULSE_RESPONSES.forEach { ir ->
                            val isSelected = dspState.selectedImpulseId == ir.id && dspState.customImpulseFileName.isBlank()
                            Surface(
                                color = if (isSelected) appColors.primary.copy(alpha = 0.14f) else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = if (isSelected) BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)) else BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                shape = DspTubeItemShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clickable {
                                        ObsidianDspEngine.updateState {
                                            it.copy(
                                                selectedImpulseId = ir.id,
                                                customImpulseFileName = ""
                                            )
                                        }
                                        ObsidianDspEngine.pcmDspProcessor.convolverEngine.generateSyntheticImpulse(ir.roomDecayMs)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(ir.name, color = if (isSelected) appColors.primary else appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        Text(ir.description, color = appColors.textMuted, fontSize = 11.sp, lineHeight = 15.sp)
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("${ir.roomDecayMs} ms", color = appColors.secondary, fontSize = 11.sp, fontFamily = ObsidianTheme.monoFont, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("WET / DRY REVERB MIX", color = appColors.textSecondary, fontSize = 11.5.sp)
                            Text("${formatFixed(dspState.convolverWetPercent, 0)} % Wet", color = appColors.primary, fontFamily = ObsidianTheme.monoFont, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                        }
                        Slider(
                            value = dspState.convolverWetPercent.let { if (it.isFinite()) it.coerceIn(0f, 100f) else 0f },
                            onValueChange = { wet ->
                                ObsidianDspEngine.updateState { it.copy(convolverWetPercent = wet) }
                            },
                            valueRange = 0f..100f,
                            colors = SliderDefaults.colors(
                                thumbColor = appColors.primary,
                                activeTrackColor = appColors.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                        )
                    }
                }
            }
        }

        // OEM / System Audio Effect Panel Launcher
        OemAudioEffectLauncherCard(appColors = appColors)

        // Obsidian-DDC Headphone Acoustic Correction Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
            ),
            border = BorderStroke(0.75.dp, ddcBorderColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            shape = DspTubeCardShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Headphones,
                            contentDescription = null,
                            tint = appColors.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "AUVELIS-DDC HEADPHONE PROFILES",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ObsidianSwitch(
                        checked = dspState.isDdcEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isDdcEnabled = isEnabled) }
                        },
                        activeColor = appColors.secondary
                    )
                }

                AnimatedVisibility(
                    visible = dspState.isDdcEnabled,
                    enter = dspPanelEnter(isReducedMotion),
                    exit = dspPanelExit(isReducedMotion)
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(10.dp))
                        OBSIDIAN_DDC_PROFILES.forEach { ddc ->
                            val isSelected = dspState.selectedDdcId == ddc.id
                            Surface(
                                color = if (isSelected) appColors.secondary.copy(alpha = 0.14f) else androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                                border = if (isSelected) BorderStroke(0.75.dp, appColors.secondary.copy(alpha = 0.30f)) else BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                shape = DspTubeItemShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clickable {
                                        ObsidianDspEngine.updateState { it.copy(selectedDdcId = ddc.id) }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(ddc.name, color = if (isSelected) appColors.secondary else appColors.textPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                        Text(ddc.description, color = appColors.textMuted, fontSize = 10.sp, maxLines = 1)
                                    }
                                    Text(ddc.brand, color = appColors.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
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
private fun OemAudioEffectLauncherCard(appColors: AppThemePalette) {
    val context = LocalContext.current
    val oemPanelInfo = remember(context) {
        val pm = context.packageManager
        val deepFieldCandidates = listOf(
            Intent("vivo.intent.action.AUDIO_EFFECT"),
            Intent("com.vivo.audiotuning.ACTION_AUDIO_EFFECT"),
            Intent().setClassName("com.vivo.audiotuning", "com.vivo.audiotuning.AudioTuningActivity"),
            Intent().setClassName("com.bbk.audiotuning", "com.bbk.audiotuning.AudioTuningActivity")
        )
        val deepField = deepFieldCandidates.firstOrNull { intent ->
            try {
                pm.resolveActivity(intent, 0) != null
            } catch (e: Throwable) {
                Log.d("ObsidianDspSheet", "resolveActivity notice: ${e.message}")
                false
            }
        }
        if (deepField != null) {
            Triple(
                deepField,
                "DEEPFIELD SOUND EFFECTS" to "Audio Effect",
                "Fine-tuned by vivo acoustic teams • 360° Surround, Mega Bass & Clear Voice"
            )
        } else {
            val sysIntent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            }
            val resolved = try {
                if (pm.resolveActivity(sysIntent, 0) != null) sysIntent else null
            } catch (e: Throwable) {
                Log.d("ObsidianDspSheet", "systemAudioFx resolve notice: ${e.message}")
                null
            }
            resolved?.let {
                Triple(
                    it,
                    "SYSTEM AUDIO EFFECTS" to "OEM Engine",
                    "Dolby Atmos / Dirac / System Equalizer Audio Enhancement Panel"
                )
            }
        }
    } ?: return

    val (launchIntent, titleAndBadge, subtitle) = oemPanelInfo
    val (title, badge) = titleAndBadge

    Card(
        colors = CardDefaults.cardColors(containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        shape = DspTubeCardShape,
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                try {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "OemAudioFxLaunch")
                }
            }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.SpatialAudioOff,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                color = appColors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = DspTubeBadgeShape,
                                color = appColors.primary.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = badge,
                                    color = appColors.primary,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = subtitle,
                            color = appColors.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open external audio effect panel",
                    tint = appColors.textMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
