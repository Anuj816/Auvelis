package com.anuj.obsidian.ui.screens.settings

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeHorizontalDivider
import com.anuj.obsidian.ui.components.ObsidianSwitch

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
        MornyeSurface(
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

                MornyeHorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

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
                    ObsidianSwitch(
                        checked = includePreReleases,
                        onCheckedChange = { enabled ->
                            includePreReleases = enabled
                            GitHubUpdateManager.savePreReleasePreference(context, enabled)
                        },
                        modifier = Modifier.testTag("github_prerelease_switch")
                    )
                }

                MornyeButton(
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
                        MornyeCircularProgress(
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
                MornyeSurface(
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

    MornyeSurface(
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
                MornyeHorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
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
                MornyeSurface(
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
                    MornyeButton(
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

            MornyeOutlinedButton(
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
