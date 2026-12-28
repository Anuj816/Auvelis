package com.anuj.obsidian.ui.screens.settings

import android.content.Context
import android.os.Build
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.CrashLogEntry
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.RecurringCrashGroup
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.ObsidianJankMonitor
import com.anuj.obsidian.ui.components.AudioLatencyDiagnosticPanel
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.ui.theme.getActiveThemePalette
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.formatFixed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val CRASH_LOG_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM dd HH:mm:ss", Locale.US)
}
private val CRASH_GROUP_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
}

fun LazyListScope.settingsDiagnosticsSection(
    settings: AppSettings,
    viewModel: ObsidianViewModel,
    context: Context,
    clipboardManager: ClipboardManager,
    crashLogs: List<CrashLogEntry> = viewModel.crashLogs.value,
    recurringCrashGroups: List<RecurringCrashGroup> = viewModel.recurringCrashGroups.value
) {
    val activePalette = getActiveThemePalette(settings)

    item(key = "diag_section_header", contentType = "diag_header") {
        SettingsStudioSectionHeader(
            overline = "SYSTEM DIAGNOSTICS & TELEMETRY",
            title = "Crash Logs & Runtime Monitor",
            subtitle = "Live frame pacing, Media3 engine status & recycled stack trace inspector",
            icon = Icons.Default.BugReport,
            badgeText = if (crashLogs.isEmpty()) "HEALTHY" else "${crashLogs.size} LOGS",
            accentColor = activePalette.primary
        )
    }

    item(key = "diag_audio_troubleshooting", contentType = "diag_audio_troubleshooting") {
        com.anuj.obsidian.ui.components.AudioTroubleshootingCard(viewModel = viewModel)
    }

    item(key = "diag_live_jank_profiler", contentType = "diag_jank_profiler") {
        LiveFrameJankProfilerCard(activePalette = activePalette)
    }

    item(key = "diag_hardware_env", contentType = "diag_hardware_card") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Hardware & System Architecture Overview Card
            SettingsStudioCard(
                title = "Hardware & Runtime Environment",
                subtitle = "Active device ABI, Android SDK level & audio engine status",
                icon = Icons.Default.BugReport,
                accentColor = activePalette.primary
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Device Hardware:", color = activePalette.textSecondary, fontSize = 13.sp)
                    Text(
                        "${Build.MANUFACTURER} ${Build.MODEL}",
                        color = activePalette.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Android System Release:", color = activePalette.textSecondary, fontSize = 13.sp)
                    Text(
                        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                        color = activePalette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Playback Engine:", color = activePalette.textSecondary, fontSize = 13.sp)
                    Text(
                        "MediaSessionService + Media3 ExoPlayer",
                        color = activePalette.secondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Native Visualizer Engine:", color = activePalette.textSecondary, fontSize = 13.sp)
                    val projectMLoaded = com.anuj.obsidian.ui.visualizer.ProjectMNative.isLoaded
                    Text(
                        if (projectMLoaded) "projectM v4.1.7 C++ (-O3 Hardware Scaled)" else "projectM unavailable (native lib not loaded)",
                        color = if (projectMLoaded) activePalette.goldAccent else activePalette.textSecondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
                val isBatteryUnrestricted = remember(context, lifecycleState) {
                    com.anuj.obsidian.util.OemBatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Background Audio Power:", color = activePalette.textSecondary, fontSize = 13.sp)
                    Text(
                        text = if (isBatteryUnrestricted) "Unrestricted (Doze Exempt)" else "Optimized (May Throttle)",
                        color = if (isBatteryUnrestricted) activePalette.primary else WarningAmber,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                if (!isBatteryUnrestricted) {
                    Text(
                        text = com.anuj.obsidian.util.OemBatteryOptimizationHelper.getOemBackgroundGuidance(),
                        color = activePalette.textSecondary,
                        fontSize = 11.5.sp
                    )
                    OutlinedButton(
                        onClick = {
                            com.anuj.obsidian.util.OemBatteryOptimizationHelper.openBatteryOptimizationSettings(context)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        shape = ObsidianShapes.Dp10,
                        border = BorderStroke(0.75.dp, WarningAmber.copy(alpha = 0.30f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = WarningAmber.copy(alpha = 0.16f),
                            contentColor = WarningAmber
                        )
                    ) {
                        Text(
                            text = "Set Battery to Unrestricted (Anti-Crackle)",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                var showLicensesDialog by remember { mutableStateOf(false) }
                var licenseText by remember { mutableStateOf("") }
                LaunchedEffect(showLicensesDialog) {
                    if (!showLicensesDialog) return@LaunchedEffect
                    licenseText = withContext(Dispatchers.IO) {
                        runCatching {
                            context.resources.openRawResource(com.anuj.obsidian.R.raw.open_source_licenses)
                                .bufferedReader()
                                .use { it.readText() }
                        }.getOrDefault("projectM v4.1.7 (LGPL-2.1), JAudioTagger (LGPL-2.1), AndroidX / Media3 / Compose / Room / Coil / OkHttp (Apache-2.0).")
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { showLicensesDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = activePalette.textPrimary)
                ) {
                    Icon(
                        Icons.Default.Description,
                        contentDescription = "View open source licenses",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Source Licenses & LGPL Notice", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                if (showLicensesDialog) {
                    AlertDialog(
                        onDismissRequest = { showLicensesDialog = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                        title = {
                            Text(
                                text = "Open Source Licenses",
                                color = activePalette.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        text = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = licenseText,
                                    color = activePalette.textSecondary,
                                    fontSize = 11.5.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showLicensesDialog = false }) {
                                Text("Close", color = activePalette.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                    )
                }
                // Upgrade-only database policy & optional OEM background battery optimization guidance
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Database & Background Playback Policy",
                            color = activePalette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = com.anuj.obsidian.data.local.AppDatabase.UPGRADE_ONLY_POLICY_NOTICE,
                            color = activePalette.textSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        )
                        Text(
                            text = "If your phone stops music when the screen turns off, allow unrestricted background battery usage for Auvelis in system settings.",
                            color = activePalette.textSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        )
                        OutlinedButton(
                            onClick = {
                                val opened = runCatching {
                                    val batteryIntent = android.content.Intent(
                                        android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                                    )
                                    context.startActivity(batteryIntent)
                                    true
                                }.getOrElse {
                                    runCatching {
                                        val appSettingsIntent = android.content.Intent(
                                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.fromParts("package", context.packageName, null)
                                        )
                                        context.startActivity(appSettingsIntent)
                                        true
                                    }.getOrDefault(false)
                                }
                                if (!opened) {
                                    Toast.makeText(context, "Open system Battery settings to allow background playback", Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            shape = ObsidianShapes.Dp10,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = activePalette.primary)
                        ) {
                            Text(
                                text = "Open Battery Optimization Settings",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    item(key = "diag_audio_latency", contentType = "diag_latency_card") {
        // Native Audio Output Latency & High-Resolution Buffer Profiler Card
        SettingsStudioCard(
            title = "Audio Output Latency & Buffer Profiler",
            subtitle = "Measures live AudioTrack latency across 48/96/192 kHz hi-res buffer sizes to detect HAL bottlenecks",
            icon = Icons.Default.Speed,
            accentColor = activePalette.secondary
        ) {
            AudioLatencyDiagnosticPanel(
                context = context,
                clipboardManager = clipboardManager,
                lowLatencyPipelineEnabled = settings.dualDeckAAudioLowLatency
            )
        }
    }

    item(key = "diag_actions_row", contentType = "diag_actions") {
        // Actions Row 1: Refresh, Share .txt, Copy Full Report, Clear (all >= 48dp touch height)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.refreshCrashLogs() },
                    modifier = Modifier
                        .weight(0.95f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = activePalette.primary),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh logs", modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Refresh", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        runCatching {
                            val file = ObsidianCrashLogger.exportCrashReportFile(context)
                            val uri = androidx.core.content.FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                putExtra(android.content.Intent.EXTRA_SUBJECT, "Auvelis Diagnostic Crash Report")
                                clipData = android.content.ClipData.newUri(
                                    context.contentResolver,
                                    "Auvelis Diagnostic Crash Report",
                                    uri
                                )
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                android.content.Intent.createChooser(shareIntent, "Share Crash Log File").apply {
                                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            )
                        }.onFailure { err ->
                            ObsidianCrashLogger.logException(err, "SettingsDiagnosticsSection.shareReport")
                            Toast.makeText(context, "Unable to export crash report", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier
                        .weight(1.1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = activePalette.secondary),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Description, contentDescription = "Export crash log file", modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Share .txt", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        val report = ObsidianCrashLogger.generateFullDiagnosticReport(context)
                        clipboardManager.setText(AnnotatedString(report))
                        Toast.makeText(context, "Full system report copied to clipboard", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .weight(1.05f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = activePalette.textPrimary),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy full report", modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Copy All", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        viewModel.clearCrashLogs()
                        Toast.makeText(context, "Crash logs cleared", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .weight(0.9f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ErrorRed),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Clear crash logs", modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Clear", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
    }

    if (recurringCrashGroups.isNotEmpty()) {
        item(key = "diag_recurring_header", contentType = "diag_section_label") {
            Text(
                text = "RECURRING CRASH SIGNATURES (${recurringCrashGroups.size})",
                color = activePalette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
        }

        itemsIndexed(
            items = recurringCrashGroups,
            key = { index, group -> "rec_${group.exceptionType}_${group.topStackFrame.hashCode()}_$index" },
            contentType = { _, _ -> "diag_recurring_card" }
        ) { _, group ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
                shape = ObsidianShapes.Dp14,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .background(ErrorRed.copy(alpha = 0.2f), ObsidianShapes.Dp4)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${group.count}x Occurrences",
                                color = ErrorRed,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = group.exceptionType,
                            color = activePalette.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "Top frame: ${group.topStackFrame}",
                        color = activePalette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = group.sampleMessage,
                        color = WarningAmber,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    item(key = "diag_logs_header", contentType = "diag_section_label") {
        Text(
            text = "RECORDED EXCEPTION & PLAYBACK LOGS (${crashLogs.size})",
            color = activePalette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
    }

    if (crashLogs.isEmpty()) {
        item(key = "diag_logs_empty", contentType = "diag_empty_state") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
                shape = ObsidianShapes.Dp16,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "System healthy",
                        tint = activePalette.primary,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = "No System Crashes or Playback Exceptions",
                        color = activePalette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "The Media3 ExoPlayer engine & MediaSessionService are operating cleanly. Errors captured during playback or prior native exits will appear here automatically.",
                        color = activePalette.textSecondary,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    } else {
        itemsIndexed(
            items = crashLogs,
            key = { index, logItem -> "crash_${logItem.timestamp}_${logItem.tag.hashCode()}_$index" },
            contentType = { _, _ -> "diag_crash_card" }
        ) { _, logItem ->
            var isExpanded by remember(logItem.timestamp, logItem.tag, logItem.message) { mutableStateOf(false) }
            val dateStr = remember(logItem.timestamp) {
                (CRASH_LOG_DATE_FORMAT.get()
                    ?: java.text.SimpleDateFormat("MMM dd HH:mm:ss", java.util.Locale.US))
                    .format(Date(logItem.timestamp))
            }
                        val levelColor = when (logItem.level) {
                            "FATAL", "NATIVE_CRASH", "PLAYBACK_ERROR" -> ErrorRed
                            "ERROR", "PROCESS_EXIT" -> WarningAmber
                            else -> activePalette.primary
                        }

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
                            shape = ObsidianShapes.Dp14,
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isExpanded = !isExpanded }
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        shape = ObsidianShapes.Dp6,
                                        color = levelColor.copy(alpha = 0.2f)
                                    ) {
                                        Text(
                                            text = "[${logItem.level}] ${logItem.tag}",
                                            color = levelColor,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }

                                    Text(
                                        text = dateStr,
                                        color = activePalette.textMuted,
                                        fontSize = 11.sp
                                    )
                                }

                                Text(
                                    text = logItem.message,
                                    color = activePalette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )

                                if (!logItem.rootCause.isNullOrBlank()) {
                                    Text(
                                        text = "Cause Chain: ${logItem.rootCause}",
                                        color = ErrorRed,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        lineHeight = 15.sp
                                    )
                                }

                                if (!logItem.failingFrame.isNullOrBlank()) {
                                    Text(
                                        text = "At: ${logItem.failingFrame}",
                                        color = activePalette.primary,
                                        fontSize = 11.sp,
                                        fontFamily = ObsidianTheme.monoFont
                                    )
                                }

                                if (!logItem.diagnosticAdvice.isNullOrBlank()) {
                                    Surface(
                                        shape = ObsidianShapes.Dp8,
                                        color = activePalette.secondary.copy(alpha = 0.1f),
                                        border = BorderStroke(0.75.dp, activePalette.secondary.copy(alpha = 0.30f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(8.dp),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                tint = activePalette.secondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = logItem.diagnosticAdvice,
                                                color = activePalette.textPrimary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }

                                if (!logItem.deviceState.isNullOrBlank()) {
                                    Text(
                                        text = "Telemetry: ${logItem.deviceState}",
                                        color = activePalette.textMuted,
                                        fontSize = 10.sp,
                                        fontFamily = ObsidianTheme.monoFont
                                    )
                                }

                                if (!logItem.stackTrace.isNullOrBlank()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (isExpanded) "Tap to hide stack trace" else "Tap to view stack trace",
                                            color = activePalette.primary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )

                                        IconButton(
                                            onClick = {
                                                clipboardManager.setText(AnnotatedString(
                                                    buildString {
                                                        append("[${logItem.level}] ${logItem.tag}: ${logItem.message}\n")
                                                        logItem.rootCause?.let { append("Cause: $it\n") }
                                                        logItem.failingFrame?.let { append("Frame: $it\n") }
                                                        logItem.diagnosticAdvice?.let { append("Diagnosis: $it\n") }
                                                        logItem.deviceState?.let { append("Telemetry: $it\n") }
                                                        append(logItem.stackTrace)
                                                    }
                                                ))
                                                Toast.makeText(context, "Full crash trace copied", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = "Copy Stack Trace",
                                                tint = activePalette.textSecondary,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }

                                    if (isExpanded) {
                                        Surface(
                                            shape = ObsidianShapes.Dp8,
                                            color = activePalette.background,
                                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = logItem.stackTrace,
                                                color = WarningAmber,
                                                fontSize = 10.sp,
                                                fontFamily = ObsidianTheme.monoFont,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
        }
    }
}

@Composable
private fun LiveFrameJankProfilerCard(
    activePalette: AppThemePalette
) {
    val report by ObsidianJankMonitor.latestReport.collectAsStateWithLifecycle()
    val budget by DevicePerformanceManager.budgetFlow.collectAsStateWithLifecycle()
    val throttleLevel = DevicePerformanceManager.runtimeThrottleLevel

    val statusText: String
    val statusColor: Color
    when {
        report.sampledFrames <= 0 -> {
            statusText = "SAMPLING (90 FRAMES)"
            statusColor = activePalette.textSecondary
        }
        report.jankPercent < 5f -> {
            statusText = "FLUID (${report.refreshRateHz.roundToInt()} HZ)"
            statusColor = activePalette.primary
        }
        report.jankPercent < 15f -> {
            statusText = "MILD JANK (${formatFixed(report.jankPercent, 1)}%)"
            statusColor = WarningAmber
        }
        else -> {
            statusText = "HEAVY JANK (${formatFixed(report.jankPercent, 1)}%)"
            statusColor = ErrorRed
        }
    }

    SettingsStudioCard(
        title = "Live Frame & Jank Profiler",
        subtitle = "Passive JankStats 90-frame sliding window & adaptive hardware tier telemetry",
        icon = Icons.Default.Speed,
        accentColor = statusColor,
        trailingHeaderContent = {
            Surface(
                shape = ObsidianShapes.Dp8,
                color = statusColor.copy(alpha = 0.16f),
                border = BorderStroke(0.75.dp, statusColor.copy(alpha = 0.4f))
            ) {
                Text(
                    text = statusText,
                    color = statusColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Display Target:", color = activePalette.textSecondary, fontSize = 13.sp)
            Text(
                text = "${report.refreshRateHz.roundToInt()} Hz (Budget ${formatFixed(report.frameBudgetMs, 1)} ms)",
                color = activePalette.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        if (report.sampledFrames > 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FramePercentilePill("P50", report.p50FrameMs, activePalette.primary, activePalette, Modifier.weight(1f))
                FramePercentilePill("P90", report.p90FrameMs, activePalette.secondary, activePalette, Modifier.weight(1f))
                FramePercentilePill("P95", report.p95FrameMs, WarningAmber, activePalette, Modifier.weight(1f))
                FramePercentilePill(
                    "P99",
                    report.p99FrameMs,
                    if (report.p99FrameMs > report.frameBudgetMs * 1.5f) ErrorRed else activePalette.primary,
                    activePalette,
                    Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Last Window (${report.sampledFrames} frames):", color = activePalette.textSecondary, fontSize = 11.5.sp)
                Text(
                    text = "${report.jankyFrames} janky (${formatFixed(report.jankPercent, 1)}%) · Avg ${formatFixed(report.avgFrameMs, 1)} ms",
                    color = statusColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp
                )
            }
        } else {
            Text(
                text = "Scroll lists or scrub playback to capture a 90-frame JankStats sample window.",
                color = activePalette.textSecondary,
                fontSize = 11.5.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Render Budget:", color = activePalette.textSecondary, fontSize = 11.5.sp)
            Text(
                text = "${budget.tier.name} · ${if (budget.targetFps == 0) "Native VSYNC" else "${budget.targetFps} FPS"} · GL ${budget.glMaxEdgePx.toInt()}px",
                color = activePalette.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.5.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Adaptive Throttle:", color = activePalette.textSecondary, fontSize = 11.5.sp)
            Text(
                text = when (throttleLevel) {
                    0 -> "Level 0 (Nominal)"
                    1 -> "Level 1 (Balanced Cap)"
                    else -> "Level 2 (Thermal/RAM Saver)"
                },
                color = if (throttleLevel == 0) activePalette.primary else WarningAmber,
                fontWeight = FontWeight.Bold,
                fontSize = 11.5.sp
            )
        }

        if (throttleLevel > 0) {
            OutlinedButton(
                onClick = { DevicePerformanceManager.resetRuntimeThrottle() },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                shape = ObsidianShapes.Dp10,
                border = BorderStroke(0.75.dp, activePalette.primary.copy(alpha = 0.30f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = activePalette.primary.copy(alpha = 0.16f),
                    contentColor = activePalette.primary
                )
            ) {
                Text("Reset Adaptive Throttle", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FramePercentilePill(
    label: String,
    valueMs: Float,
    accentColor: Color,
    activePalette: AppThemePalette,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = ObsidianShapes.Dp10,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.30f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                color = activePalette.textMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "${formatFixed(valueMs, 1)}ms",
                color = accentColor,
                fontSize = 11.5.sp,
                fontFamily = ObsidianTheme.monoFont,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun RecurringCrashGroupsSection(
    recurringCrashGroups: List<RecurringCrashGroup>,
    activePalette: AppThemePalette
) {
    if (recurringCrashGroups.isNotEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
            shape = ObsidianShapes.Dp16,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Recurring Crash Groups", color = ErrorRed, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                recurringCrashGroups.forEach { group ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f), ObsidianShapes.Dp8)
                            .padding(12.dp)
                    ) {
                        Text(
                            "${group.exceptionType}: ${group.topStackFrame}",
                            color = activePalette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Occurrences: ${group.count}", color = activePalette.primary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            val lastSeenStr = remember(group.lastTimestamp) {
                                (CRASH_GROUP_DATE_FORMAT.get()
                                    ?: java.text.SimpleDateFormat("MMM dd, HH:mm", java.util.Locale.getDefault()))
                                    .format(Date(group.lastTimestamp))
                            }
                            Text("Last seen: $lastSeenStr", color = activePalette.textSecondary, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }
}
