package com.anuj.obsidian.ui.screens.settings

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.BuildConfig
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.remote.github.GitHubReleaseInfo
import com.anuj.obsidian.data.remote.github.GitHubUpdateCheckResult
import com.anuj.obsidian.data.remote.github.GitHubUpdateManager
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAutoUpdatePolicy
import com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimePolicy
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdateState
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun LazyListScope.settingsGitHubUpdatesSection(
    settings: AppSettings,
    context: Context
) {
    item(key = "settings_github_updates_panel") {
        SettingsAppUpdatesPanel(
            settings = settings,
            context = context
        )
    }
    item(key = "settings_ytdlp_engine_panel") {
        SettingsYtDlpEngineCard(
            settings = settings,
            context = context
        )
    }
}

private val UPDATE_CHECK_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
}

@Composable
private fun SettingsAppUpdatesPanel(
    settings: AppSettings,
    context: Context
) {
    val appColors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()

    val initialConfig = remember { GitHubUpdateManager.loadConfig(context) }
    var includePreReleases by remember { mutableStateOf(initialConfig.includePreReleases) }
    var lastCheckedMs by remember { mutableStateOf(initialConfig.lastCheckedMs) }
    var isChecking by remember { mutableStateOf(false) }
    var checkResult by remember { mutableStateOf<GitHubUpdateCheckResult?>(null) }

    val primaryAbi = remember { Build.SUPPORTED_ABIS?.firstOrNull() ?: "universal" }
    val lastCheckedLabel = remember(lastCheckedMs) {
        if (lastCheckedMs <= 0L) "Never checked"
        else UPDATE_CHECK_DATE_FORMAT.get()?.format(Date(lastCheckedMs)) ?: "Recently"
    }

    fun triggerUpdateCheck() {
        if (isChecking) return
        if (settings.offlineMode) {
            checkResult = GitHubUpdateCheckResult.Error(
                "Offline Mode is enabled. Disable Offline Mode in Playback settings to check for updates."
            )
            return
        }
        isChecking = true
        scope.launch {
            val result = GitHubUpdateManager.checkForUpdates(
                context = context,
                includePreReleases = includePreReleases
            )
            checkResult = result
            lastCheckedMs = GitHubUpdateManager.loadConfig(context).lastCheckedMs
            isChecking = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("github_updates_section"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Installed Version & One-Tap Update Check Card
        Surface(
            shape = ObsidianShapes.Dp20,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.28f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "INSTALLED AUVELIS VERSION",
                            color = appColors.primary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Surface(
                        shape = ObsidianShapes.Dp10,
                        color = appColors.primary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = primaryAbi,
                            color = appColors.primary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Last Checked: $lastCheckedLabel",
                        color = appColors.textSecondary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 11.sp
                    )
                    Text(
                        text = if (settings.offlineMode) "OFFLINE" else "READY",
                        color = if (settings.offlineMode) appColors.goldAccent else appColors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Early Access Builds",
                            color = appColors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Include beta and release-candidate updates",
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                    Switch(
                        checked = includePreReleases,
                        onCheckedChange = { enabled ->
                            includePreReleases = enabled
                            GitHubUpdateManager.savePreReleasePreference(context, enabled)
                        },
                        modifier = Modifier.testTag("github_prerelease_switch")
                    )
                }

                Button(
                    onClick = ::triggerUpdateCheck,
                    enabled = !isChecking,
                    shape = ObsidianShapes.Dp14,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = computeContrastOnColor(appColors.primary)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("github_check_updates_btn")
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = computeContrastOnColor(appColors.primary),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Checking for Updates...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Check for Updates", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 2. Live Update Check Result
        when (val result = checkResult) {
            is GitHubUpdateCheckResult.UpdateAvailable -> {
                AppUpdateResultCard(
                    release = result.release,
                    isUpdateAvailable = true,
                    currentVersion = result.currentVersion,
                    context = context
                )
            }
            is GitHubUpdateCheckResult.UpToDate -> {
                AppUpdateResultCard(
                    release = result.release,
                    isUpdateAvailable = false,
                    currentVersion = result.currentVersion,
                    context = context
                )
            }
            is GitHubUpdateCheckResult.Error -> {
                Surface(
                    shape = ObsidianShapes.Dp18,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("github_update_error_card")
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Update check status",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = result.message,
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun AppUpdateResultCard(
    release: GitHubReleaseInfo,
    isUpdateAvailable: Boolean,
    currentVersion: String,
    context: Context
) {
    val appColors = ObsidianTheme.colors
    val accent = if (isUpdateAvailable) appColors.goldAccent else appColors.primary

    Surface(
        shape = ObsidianShapes.Dp20,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (isUpdateAvailable) "github_update_available_card" else "github_up_to_date_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (isUpdateAvailable) Icons.Default.CloudDownload else Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isUpdateAvailable) "UPDATE AVAILABLE" else "UP TO DATE",
                        color = accent,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "${release.releaseName} (${release.tagName})",
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (release.isPreRelease) {
                    Surface(
                        shape = ObsidianShapes.Dp8,
                        color = appColors.secondary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "BETA",
                            color = appColors.secondary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Text(
                text = if (isUpdateAvailable) {
                    "Installed v$currentVersion → Latest ${release.tagName}" +
                        if (release.publishedAt.isNotBlank()) " · Released ${release.publishedAt}" else ""
                } else {
                    "You are running the latest version (v$currentVersion)."
                },
                color = appColors.textSecondary,
                fontSize = 12.sp
            )

            if (release.body.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Text(
                    text = "WHAT'S NEW",
                    color = appColors.textMuted,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = release.body.take(900),
                    color = appColors.textPrimary,
                    fontSize = 12.5.sp,
                    maxLines = 12,
                    overflow = TextOverflow.Ellipsis
                )
            }

            release.matchedApkAsset?.let { asset ->
                Surface(
                    shape = ObsidianShapes.Dp12,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = obsidianOutlineBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PACKAGE FOR THIS DEVICE",
                                color = appColors.primary,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = asset.name,
                                color = appColors.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = GitHubUpdateManager.formatFileSize(asset.sizeBytes),
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (isUpdateAvailable) {
                    Button(
                        onClick = {
                            if (!GitHubUpdateManager.openTrustedUrlInBrowser(context, asset.downloadUrl)) {
                                Toast.makeText(context, "Unable to open browser", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = ObsidianShapes.Dp14,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.goldAccent,
                            contentColor = computeContrastOnColor(appColors.goldAccent)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("github_download_apk_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download Update", fontWeight = FontWeight.Bold)
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    if (!GitHubUpdateManager.openTrustedUrlInBrowser(context, release.htmlUrl)) {
                        Toast.makeText(context, "Unable to open browser", Toast.LENGTH_SHORT).show()
                    }
                },
                shape = ObsidianShapes.Dp14,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("github_view_release_btn")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("View Release Notes", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SettingsYtDlpEngineCard(
    settings: AppSettings,
    context: Context
) {
    val appColors = ObsidianTheme.colors
    val scope = rememberCoroutineScope()
    val engine = remember(context) { ChaquopyYtDlpEngine.getInstance(context) }
    val engineStatus by engine.status.collectAsStateWithLifecycle()
    val updateState by YtDlpUpdater.updateState.collectAsStateWithLifecycle()
    var lastCheckedMs by remember { mutableStateOf(YtDlpUpdater.getLastCheckedMs(context)) }
    var autoUpdatePolicy by remember { mutableStateOf(YtDlpRuntimePolicy.getAutoUpdatePolicy(context)) }
    val persistedMeta = remember(engineStatus, lastCheckedMs) {
        YtDlpRuntimePolicy.readInstalledVersionMetadataWithoutPython(
            context = context,
            activeOverrideDir = engine.activeOverrideDirectory(),
            inMemoryStatus = engineStatus.takeIf { engine.isInitializedInMemory() }
        )
    }

    LaunchedEffect(engine) {
        val profile = YtDlpRuntimePolicy.evaluateDeviceProfile(context)
        if (YtDlpRuntimePolicy.shouldEagerlyWarmPythonOnStartup(profile)) {
            engine.ensureInitialized()
        }
    }

    val isBusy = updateState is YtDlpUpdateState.Checking || updateState is YtDlpUpdateState.Downloading
    val lastCheckedLabel = remember(lastCheckedMs) {
        if (lastCheckedMs <= 0L) "Never checked"
        else UPDATE_CHECK_DATE_FORMAT.get()?.format(Date(lastCheckedMs)) ?: "Recently"
    }

    Surface(
        shape = ObsidianShapes.Dp20,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ytdlp_engine_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = "YouTube Extraction Engine status icon",
                    tint = appColors.primary,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "YOUTUBE EXTRACTION ENGINE (YT-DLP)",
                        color = appColors.primary,
                        fontFamily = ObsidianTheme.monoFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = if (engineStatus.ytDlpVersion.isNotBlank()) {
                            "yt-dlp ${engineStatus.ytDlpVersion}"
                        } else if (persistedMeta.ytDlpVersion.isNotBlank()) {
                            "yt-dlp ${persistedMeta.ytDlpVersion}"
                        } else if (engineStatus.isInitialized) {
                            "yt-dlp Engine Ready"
                        } else {
                            "yt-dlp On-Demand Ready"
                        },
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                val isOverrideDisplayed = engineStatus.isOverrideActive || persistedMeta.isOverrideActive
                Surface(
                    shape = ObsidianShapes.Dp10,
                    color = if (engineStatus.isAvailable || !engineStatus.isInitialized) {
                        appColors.primary.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                    }
                ) {
                    Text(
                        text = if (isOverrideDisplayed) "UPDATED" else if (engineStatus.isAvailable) "STANDALONE" else "STANDBY",
                        color = if (engineStatus.isAvailable || !engineStatus.isInitialized) appColors.primary else MaterialTheme.colorScheme.error,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Runs standalone Python yt-dlp + yt-dlp-ejs with zero user credentials or account cookies.",
                color = appColors.textSecondary,
                fontSize = 12.sp
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Python ${engineStatus.pythonVersion.ifBlank { "3.11" }} · yt-dlp-ejs ${engineStatus.ytDlpEjsVersion.ifBlank { persistedMeta.ytDlpEjsVersion }}",
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 11.sp
                )
                Text(
                    text = "JS Solver: ${engineStatus.jsRuntimeLabel} · Last Checked: $lastCheckedLabel",
                    color = appColors.textSecondary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 11.sp
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Background Auto-Update Network",
                    color = appColors.textSecondary,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    YtDlpAutoUpdatePolicy.entries.forEach { option ->
                        val selected = autoUpdatePolicy == option
                        Surface(
                            onClick = {
                                autoUpdatePolicy = option
                                YtDlpRuntimePolicy.setAutoUpdatePolicy(context, option)
                            },
                            shape = ObsidianShapes.Dp12,
                            color = if (selected) {
                                appColors.primary.copy(alpha = 0.18f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLowest
                            },
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) appColors.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("ytdlp_auto_update_policy_${option.prefValue}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = option.displayLabel,
                                    color = if (selected) appColors.primary else appColors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            when (val st = updateState) {
                is YtDlpUpdateState.Downloading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ytdlp_status_banner"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Downloading yt-dlp ${st.latestVersion} (${(st.progress * 100).toInt()}%)...",
                            color = appColors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            progress = { st.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is YtDlpUpdateState.UpdateAvailable -> {
                    Surface(
                        shape = ObsidianShapes.Dp12,
                        color = appColors.goldAccent.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, appColors.goldAccent.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ytdlp_status_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Update available: ${st.currentVersion} -> ${st.latestVersion} (${GitHubUpdateManager.formatFileSize(st.wheelSizeBytes)})",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Button(
                                onClick = {
                                    scope.launch {
                                        YtDlpUpdater.installLatestUpdate(context)
                                        lastCheckedMs = YtDlpUpdater.getLastCheckedMs(context)
                                    }
                                },
                                shape = ObsidianShapes.Dp14,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = appColors.goldAccent,
                                    contentColor = computeContrastOnColor(appColors.goldAccent)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("ytdlp_install_update_btn")
                            ) {
                                Text("Install Pure-Python Update", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                is YtDlpUpdateState.UpToDate -> {
                    Text(
                        text = "yt-dlp is up to date (${st.currentVersion}).",
                        color = appColors.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("ytdlp_status_banner")
                    )
                }
                is YtDlpUpdateState.Updated -> {
                    Text(
                        text = "Updated yt-dlp to ${st.installedVersion} and reloaded engine.",
                        color = appColors.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("ytdlp_status_banner")
                    )
                }
                is YtDlpUpdateState.Error -> {
                    Text(
                        text = st.message,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("ytdlp_status_banner")
                    )
                }
                YtDlpUpdateState.Checking, YtDlpUpdateState.Idle -> {
                    engineStatus.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.5.sp,
                            modifier = Modifier.testTag("ytdlp_status_banner")
                        )
                    }
                }
            }

            Button(
                onClick = {
                    if (isBusy) return@Button
                    if (settings.offlineMode) {
                        Toast.makeText(context, "Disable Offline Mode to check yt-dlp updates", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    scope.launch {
                        YtDlpUpdater.checkForUpdates(context)
                        lastCheckedMs = YtDlpUpdater.getLastCheckedMs(context)
                    }
                },
                enabled = !isBusy,
                shape = ObsidianShapes.Dp14,
                colors = ButtonDefaults.buttonColors(
                    containerColor = appColors.primary,
                    contentColor = computeContrastOnColor(appColors.primary)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("ytdlp_check_update_btn")
            ) {
                if (updateState is YtDlpUpdateState.Checking) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = computeContrastOnColor(appColors.primary),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Checking PyPI...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Check yt-dlp Update", fontWeight = FontWeight.Bold)
                }
            }

            if (engineStatus.isOverrideActive) {
                OutlinedButton(
                    onClick = {
                        if (isBusy) return@OutlinedButton
                        scope.launch { YtDlpUpdater.resetToBundled(context) }
                    },
                    shape = ObsidianShapes.Dp14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("ytdlp_reset_bundled_btn")
                ) {
                    Text("Reset to Bundled yt-dlp", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
