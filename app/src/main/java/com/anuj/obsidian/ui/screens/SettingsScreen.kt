package com.anuj.obsidian.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.screens.settings.SettingsGroupLabel
import com.anuj.obsidian.ui.screens.settings.SettingsQuickTile
import com.anuj.obsidian.ui.screens.settings.settingsDacEngineSection
import com.anuj.obsidian.ui.screens.settings.settingsDiagnosticsSection
import com.anuj.obsidian.ui.screens.settings.settingsDownloadsStorageSection
import com.anuj.obsidian.ui.screens.settings.settingsGitHubUpdatesSection
import com.anuj.obsidian.ui.screens.settings.settingsNetworkNasSection
import com.anuj.obsidian.ui.screens.settings.settingsPlaybackQueueSection
import com.anuj.obsidian.ui.screens.settings.settingsPresetsEqSection
import com.anuj.obsidian.ui.screens.settings.settingsThemeVisualizerSection
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.getActiveThemePalette
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class SettingsCategoryTab(
    val title: String,
    val chipLabel: String,
    val shortSubtitle: String,
    val icon: ImageVector,
    val testTag: String
) {
    PLAYBACK_QUEUE(
        title = "Playback, Shuffle & Queue",
        chipLabel = "Playback",
        shortSubtitle = "Offline Engine, Smart Shuffle, Queue Return, Sleep & Headset",
        icon = Icons.Default.Shuffle,
        testTag = "settings_tab_playback_queue"
    ),
    AUDIO_ENGINE(
        title = "Audio Engine & DAC",
        chipLabel = "Audio & DAC",
        shortSubtitle = "Dual-Deck AutoMix, Bit-Perfect USB DAC, R128 & Scrobbling",
        icon = Icons.Default.GraphicEq,
        testTag = "settings_tab_audio"
    ),
    EQUALIZER(
        title = "Equalizer & Acoustics",
        chipLabel = "Equalizer",
        shortSubtitle = "10-Band & Parametric EQ, AutoEQ, Convolver IR & Presets",
        icon = Icons.Default.Tune,
        testTag = "settings_tab_eq"
    ),
    APPEARANCE(
        title = "Look, Feel & Visualizer",
        chipLabel = "Look & Feel",
        shortSubtitle = "Material 3, Themes, OLED Black, Motion Canvas & OpenGL",
        icon = Icons.Default.Palette,
        testTag = "settings_tab_appearance"
    ),
    STORAGE(
        title = "Library, Folders & Downloads",
        chipLabel = "Library",
        shortSubtitle = "Offline SAF Folders, Lossless Format, Tags & JSON Backups",
        icon = Icons.Default.Folder,
        testTag = "settings_tab_storage"
    ),
    NETWORK(
        title = "Network & NAS",
        chipLabel = "Network",
        shortSubtitle = "Subsonic, Navidrome, WebDAV & DLNA LAN Media",
        icon = Icons.Default.CloudQueue,
        testTag = "settings_tab_network"
    ),
    UPDATES_GITHUB(
        title = "App Updates",
        chipLabel = "Updates",
        shortSubtitle = "Check for new Auvelis Audio builds & changelogs",
        icon = Icons.Default.SystemUpdate,
        testTag = "settings_tab_github_updates"
    ),
    DIAGNOSTICS(
        title = "Diagnostics & Telemetry",
        chipLabel = "Diagnostics",
        shortSubtitle = "Hardware Capabilities, Runtime & Crash Logs",
        icon = Icons.Default.BugReport,
        testTag = "settings_tab_diagnostics"
    ),
    DONATE_CREATOR(
        title = "Support Creator",
        chipLabel = "Support",
        shortSubtitle = "Support Anuj directly via UPI (9466142854@fam)",
        icon = Icons.Default.Favorite,
        testTag = "settings_tab_donate"
    )
}

private val SettingsHeaderShape = ObsidianShapes.Bottom24
private val SettingsHeroCardShape = ObsidianShapes.Dp24

@Composable
fun SettingsScreen(
    viewModel: ObsidianViewModel,
    onManageFolders: () -> Unit = {},
    onOpenLibraryHealth: () -> Unit = { viewModel.setTab(AppTab.LIBRARY_HEALTH) },
    onBack: () -> Unit = { viewModel.setTab(AppTab.HOME) }
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val clipboardManager = LocalClipboardManager.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val dspState by viewModel.dspState.collectAsStateWithLifecycle()
    val sleepTimerMinutes by viewModel.sleepTimerMinutes.collectAsStateWithLifecycle()
    val isUsbDacConnected by remember {
        com.anuj.obsidian.audio.dac.UsbDacManager.dacStatus
            .map { it.isUsbDacConnected }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = com.anuj.obsidian.audio.dac.UsbDacManager.dacStatus.value.isUsbDacConnected)
    val dualDeckBannerLabels by remember(viewModel) {
        viewModel.dualDeckEngineTelemetry
            .map { it.outputPipelineLabel to it.activeDeck.label }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.dualDeckEngineTelemetry.value.let { it.outputPipelineLabel to it.activeDeck.label }
    )
    val (outputPipelineLabel, activeDeckLabel) = dualDeckBannerLabels
    val queueCount by remember(viewModel) {
        viewModel.playerState.map { it.queueEntries.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.queueEntries.size)
    val activePalette = remember(settings) { getActiveThemePalette(settings) }

    var openedSection by remember { mutableStateOf<SettingsCategoryTab?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showColorWheelPicker by remember { mutableStateOf(false) }
    var activeColorTarget by remember { mutableStateOf(com.anuj.obsidian.ui.components.ColorTarget.PRIMARY) }

    val predictiveBackProgress = remember { androidx.compose.animation.core.Animatable(0f) }

    androidx.activity.compose.PredictiveBackHandler { progressFlow ->
        try {
            progressFlow.collect { backEvent ->
                predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            if (openedSection != null) {
                openedSection = null
                predictiveBackProgress.snapTo(0f)
            } else {
                onBack()
            }
        } catch (_: kotlinx.coroutines.CancellationException) {
            predictiveBackProgress.animateTo(
                targetValue = 0f,
                animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerScaleSpring
            )
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats(context)
        viewModel.refreshCrashLogs()
    }

    val downloadFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val display = uri.lastPathSegment ?: uri.toString()
            viewModel.setCustomDownloadFolder(uri.toString(), display)
            Toast.makeText(context, "Download folder updated", Toast.LENGTH_SHORT).show()
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(context, uri) { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupFromUri(context, uri) { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val matchingSearchResults = remember(searchQuery) {
        val q = searchQuery.trim()
        if (q.isBlank()) emptyList()
        else SETTINGS_SEARCH_INDEX.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.subtitle.contains(q, ignoreCase = true) ||
                it.keywords.contains(q, ignoreCase = true)
        }
    }

    val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current ||
        DevicePerformanceManager.currentBudget.isReducedMotion

    Column(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = predictiveBackProgress.value.coerceIn(0f, 1f)
                if (p > 0.001f && !isReducedMotion) {
                    val s = 1f - 0.04f * p
                    scaleX = s
                    scaleY = s
                    translationX = p * 24.dp.toPx()
                }
            }
    ) {
        // Unified Obsidian Material 3 Studio Header
        Surface(
            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(
                0.75.dp,
                androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            shape = SettingsHeaderShape,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp15,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        border = BorderStroke(
                            0.75.dp,
                            androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .pressSpring(scaleDown = 0.90f, shape = ObsidianShapes.Dp15)
                    ) {
                        IconButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                if (openedSection != null) {
                                    openedSection = null
                                } else {
                                    onBack()
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("settings_back_btn")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = if (openedSection != null) "Back to Settings" else "Back",
                                tint = appColors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = openedSection,
                        transitionSpec = {
                            if (isReducedMotion) {
                                fadeIn(tween(100)).togetherWith(fadeOut(tween(80)))
                            } else {
                                val dir = if (targetState != null) 1 else -1
                                (fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                                    slideInVertically(MotionSpec.SpringSmoothIntOffset) { dir * it / 4 })
                                    .togetherWith(
                                        fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                                            slideOutVertically(MotionSpec.SpringSmoothIntOffset) { -dir * it / 4 }
                                    )
                            }
                        },
                        label = "SettingsHeaderTitleMorph",
                        modifier = Modifier.weight(1f)
                    ) { headerSection ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = headerSection?.title ?: "Settings",
                                    color = appColors.textPrimary,
                                    fontFamily = ObsidianTheme.displayFont,
                                    fontSize = DesignTokens.Type.display,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.35).sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    shape = ObsidianShapes.Dp8,
                                    color = appColors.primary.copy(alpha = 0.16f),
                                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(appColors.primary)
                                        )
                                        Text(
                                            text = when {
                                                headerSection == null && settings.offlineMode -> "OFFLINE"
                                                headerSection == null -> "STUDIO"
                                                dspState.isBitPerfectDac -> "BIT-PERFECT"
                                                else -> "32-BIT"
                                            },
                                            color = appColors.primary,
                                            fontFamily = ObsidianTheme.bodyFont,
                                            fontSize = DesignTokens.Type.micro,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                    }
                                }
                            }
                            Text(
                                text = headerSection?.shortSubtitle ?: "Playback · Shuffle · Queue · DAC · Look & Feel · Library",
                                color = appColors.textSecondary,
                                fontFamily = ObsidianTheme.bodyFont,
                                fontSize = DesignTokens.Type.caption,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (headerSection == null) {
                                Spacer(modifier = Modifier.height(4.dp))
                                com.anuj.obsidian.ui.components.MadeByAnujPill(
                                    compact = true,
                                    accentColor = appColors.primary
                                )
                            }
                        }
                    }
                }

                // Hub Instant Search Pill
                AnimatedVisibility(
                    visible = openedSection == null,
                    enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else MotionSpec.ExpandPanelEnter,
                    exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else MotionSpec.ExpandPanelExit
                ) {
                    Column(modifier = Modifier.padding(bottom = 10.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(
                                    text = "Search settings (Offline, Shuffle, Queue, EQ, Theme, DAC...)",
                                    color = appColors.textMuted,
                                    fontFamily = ObsidianTheme.bodyFont,
                                    fontSize = DesignTokens.Type.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = appColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear search",
                                            tint = appColors.textSecondary
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = ObsidianShapes.Dp18,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = appColors.primary,
                                unfocusedBorderColor = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                                focusedTextColor = appColors.textPrimary,
                                unfocusedTextColor = appColors.textPrimary,
                                focusedContainerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
                                unfocusedContainerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.38f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.xxs)
                                .testTag("settings_search_input")
                        )

                        AnimatedVisibility(
                            visible = searchQuery.isNotBlank(),
                            enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else MotionSpec.ExpandPanelEnter,
                            exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else MotionSpec.ExpandPanelExit
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)
                            ) {
                                if (matchingSearchResults.isEmpty()) {
                                    Text(
                                        text = "No settings found for \"$searchQuery\"",
                                        color = appColors.textMuted,
                                        fontSize = DesignTokens.Type.caption,
                                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
                                    )
                                } else {
                                    matchingSearchResults.take(5).forEach { entry ->
                                        Surface(
                                            shape = ObsidianShapes.Dp14,
                                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                            border = BorderStroke(
                                                0.75.dp,
                                                androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 52.dp)
                                                .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp14)
                                                .clickable {
                                                    openedSection = entry.category
                                                    searchQuery = ""
                                                }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = entry.title,
                                                        color = appColors.textPrimary,
                                                        fontSize = DesignTokens.Type.body,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        text = entry.subtitle,
                                                        color = appColors.textSecondary,
                                                        fontSize = DesignTokens.Type.caption,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Surface(
                                                    shape = ObsidianShapes.Dp8,
                                                    color = appColors.primary.copy(alpha = 0.14f)
                                                ) {
                                                    Text(
                                                        text = entry.category.chipLabel,
                                                        color = appColors.primary,
                                                        fontSize = DesignTokens.Type.micro,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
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

                // Sub-Page Quick Category Switcher Rail
                AnimatedVisibility(
                    visible = openedSection != null,
                    enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else MotionSpec.ExpandPanelEnter,
                    exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else MotionSpec.ExpandPanelExit
                ) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        items(
                            items = SettingsCategoryTab.entries,
                            key = { "rail_${it.name}" },
                            contentType = { "settings_rail_tab" }
                        ) { railTab ->
                            val isSelected = openedSection == railTab
                            val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                            val railContainerColor by animateColorAsState(
                                targetValue = if (isSelected) appColors.primary.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                animationSpec = colorSpec,
                                label = "settings_rail_bg_${railTab.name}"
                            )
                            val railBorderColor by animateColorAsState(
                                targetValue = if (isSelected) appColors.primary.copy(alpha = 0.30f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                animationSpec = colorSpec,
                                label = "settings_rail_border_${railTab.name}"
                            )
                            val railTextColor by animateColorAsState(
                                targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                                animationSpec = colorSpec,
                                label = "settings_rail_text_${railTab.name}"
                            )
                            Surface(
                                shape = ObsidianShapes.Dp14,
                                color = railContainerColor,
                                border = BorderStroke(0.75.dp, railBorderColor),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp14)
                                    .semantics(mergeDescendants = true) {
                                        selected = isSelected
                                        contentDescription = railTab.title
                                    }
                                    .clickable(role = androidx.compose.ui.semantics.Role.Tab) {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        openedSection = railTab
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = railTab.icon,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = railTab.chipLabel,
                                        color = railTextColor,
                                        fontFamily = ObsidianTheme.bodyFont,
                                        fontSize = DesignTokens.Type.body,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Hub <-> Category Sub-Page Transition
        AnimatedContent(
            targetState = openedSection,
            transitionSpec = {
                val transform = if (isReducedMotion) {
                    fadeIn(tween(120)).togetherWith(fadeOut(tween(100)))
                } else {
                    val slideSpring = MotionSpec.SpringSmoothIntOffset
                    val scaleSpring = MotionSpec.SpringSmooth
                    val fadeEnter = ObsidianMotion.PlayerFadeEnterSpring
                    val fadeExit = ObsidianMotion.PlayerFadeExitSpring
                    if (targetState != null) {
                        (slideInHorizontally(slideSpring) { it / 4 } + fadeIn(fadeEnter) + scaleIn(scaleSpring, initialScale = 0.965f))
                            .togetherWith(slideOutHorizontally(slideSpring) { -it / 7 } + fadeOut(fadeExit) + scaleOut(scaleSpring, targetScale = 0.96f))
                    } else {
                        (slideInHorizontally(slideSpring) { -it / 4 } + fadeIn(fadeEnter) + scaleIn(scaleSpring, initialScale = 0.965f))
                            .togetherWith(slideOutHorizontally(slideSpring) { it / 6 } + fadeOut(fadeExit) + scaleOut(scaleSpring, targetScale = 0.96f))
                    }
                }
                transform.using(androidx.compose.animation.SizeTransform(clip = false) { _, _ -> androidx.compose.animation.core.snap() })
            },
            label = "SettingsPageNavigation",
            modifier = Modifier.fillMaxSize()
        ) { currentSection ->
            if (currentSection == null) {
                val settingsHubListState = rememberLazyListState()
                LaunchedEffect(settingsHubListState) {
                    snapshotFlow { settingsHubListState.isScrollInProgress }
                        .distinctUntilChanged()
                        .collect { scrolling ->
                            DevicePerformanceManager.setListScrolling(settingsHubListState, scrolling)
                        }
                }
                DisposableEffect(Unit) {
                    onDispose {
                        DevicePerformanceManager.setListScrolling(settingsHubListState, false)
                    }
                }

                val shuffleLabel = remember(settings.advancedShuffleMode, settings.smartShuffleMode) {
                    val adv = runCatching { AdvancedShuffleMode.valueOf(settings.advancedShuffleMode) }
                        .getOrDefault(AdvancedShuffleMode.SHUFFLE_OFF)
                    when {
                        settings.smartShuffleMode == "SMART_SHUFFLE" -> "Smart Shuffle"
                        settings.smartShuffleMode != "OFF" -> settings.smartShuffleMode.split('_').joinToString(" ") { word ->
                            word.lowercase().replaceFirstChar { it.uppercase() }
                        }
                        adv != AdvancedShuffleMode.SHUFFLE_OFF -> adv.shortName
                        else -> "Sequential"
                    }
                }

                fun liveBadgeFor(tab: SettingsCategoryTab): String = when (tab) {
                    SettingsCategoryTab.PLAYBACK_QUEUE -> if (settings.offlineMode) "Offline · $shuffleLabel" else "$shuffleLabel · $queueCount Q"
                    SettingsCategoryTab.AUDIO_ENGINE -> if (settings.dualDeckAutoMixEnabled) "AutoMix ${settings.dualDeckAutoMixDurationSec.toInt()}s" else "Float32 DAC"
                    SettingsCategoryTab.EQUALIZER -> if (dspState.isDspEnabled) {
                        dspState.activePresetId.removePrefix("preset_").replace("_", " ").replaceFirstChar { it.uppercase() }
                    } else "Bypass"
                    SettingsCategoryTab.APPEARANCE -> when {
                        !settings.visualizerMasterEnabled && settings.playerControlsFadeEnabled -> "Vis Off · Fade"
                        !settings.visualizerMasterEnabled -> "Visualizer Off"
                        settings.dynamicMaterialYouEnabled -> "Material You"
                        else -> activePalette.name
                    }
                    SettingsCategoryTab.STORAGE -> "${settings.downloadFormat} · ${settings.linkedMusicFolders.size} folders"
                    SettingsCategoryTab.NETWORK -> "Subsonic · WebDAV"
                    SettingsCategoryTab.UPDATES_GITHUB -> "v${com.anuj.obsidian.BuildConfig.VERSION_NAME}"
                    SettingsCategoryTab.DIAGNOSTICS -> "System Health"
                    SettingsCategoryTab.DONATE_CREATOR -> "9466142854@fam"
                }

                LazyColumn(
                    state = settingsHubListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("settings_category_hub"),
                    contentPadding = PaddingValues(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg)
                ) {
                    // 1. Live Audiophile Signal Path Hero Console
                    item(key = "settings_hero_console") {
                        Surface(
                            shape = SettingsHeroCardShape,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            border = BorderStroke(
                                0.75.dp,
                                androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressSpring(scaleDown = 0.98f, shape = SettingsHeroCardShape)
                                .clip(SettingsHeroCardShape)
                                .clickable {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    openedSection = SettingsCategoryTab.AUDIO_ENGINE
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Surface(
                                            shape = ObsidianShapes.Dp13,
                                            color = appColors.primary.copy(alpha = 0.14f),
                                            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                                            modifier = Modifier.size(42.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Default.GraphicEq,
                                                    contentDescription = "Audio Signal Pipeline",
                                                    tint = appColors.primary,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = outputPipelineLabel,
                                                color = appColors.textPrimary,
                                                fontFamily = ObsidianTheme.displayFont,
                                                fontSize = DesignTokens.Type.headline,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (isUsbDacConnected) {
                                                    "USB-C DAC Active · ${dspState.resamplingRate}"
                                                } else {
                                                    "$activeDeckLabel Ready · ${activePalette.name}"
                                                },
                                                color = appColors.textSecondary,
                                                fontSize = DesignTokens.Type.caption,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "Open Audio Engine",
                                        tint = appColors.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SettingsTelemetryChip(
                                        label = if (dspState.isBitPerfectDac) "BIT-PERFECT" else "32-BIT FLOAT",
                                        accent = appColors.primary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    SettingsTelemetryChip(
                                        label = if (settings.offlineMode) "OFFLINE ONLY" else "HYBRID MODE",
                                        accent = if (settings.offlineMode) appColors.goldAccent else appColors.secondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    SettingsTelemetryChip(
                                        label = if (dspState.isDspEnabled) "DSP ACTIVE" else "DSP BYPASS",
                                        accent = if (dspState.isDspEnabled) appColors.primary else appColors.textSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    // 2. Studio Quick Controls (2x2 Bento Glass Grid)
                    item(key = "settings_quick_bento") {
                        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)) {
                            SettingsGroupLabel("Quick Studio Controls", appColors.primary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
                            ) {
                                SettingsQuickTile(
                                    title = "Offline Mode",
                                    statusText = if (settings.offlineMode) "Local Only" else "Hybrid Ready",
                                    icon = Icons.Default.OfflinePin,
                                    active = settings.offlineMode,
                                    accentColor = appColors.goldAccent,
                                    onClick = {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        viewModel.setOfflineMode(!settings.offlineMode)
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "settings_quick_offline"
                                )
                                SettingsQuickTile(
                                    title = "Material You",
                                    statusText = if (settings.dynamicMaterialYouEnabled) "Dynamic Palette" else "Studio Palette",
                                    icon = Icons.Default.Palette,
                                    active = settings.dynamicMaterialYouEnabled,
                                    accentColor = appColors.primary,
                                    onClick = {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        viewModel.setDynamicMaterialYouEnabled(!settings.dynamicMaterialYouEnabled)
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "settings_quick_material_you"
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
                            ) {
                                SettingsQuickTile(
                                    title = "AutoMix Deck",
                                    statusText = if (settings.dualDeckAutoMixEnabled) "${settings.dualDeckAutoMixDurationSec.toInt()}s Beat Blend" else "Gapless Cut",
                                    icon = Icons.Default.AutoAwesome,
                                    active = settings.dualDeckAutoMixEnabled,
                                    accentColor = appColors.secondary,
                                    onClick = {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        viewModel.setDualDeckAutoMixConfig(
                                            !settings.dualDeckAutoMixEnabled,
                                            settings.dualDeckAutoMixDurationSec
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "settings_quick_automix"
                                )
                                SettingsQuickTile(
                                    title = "AMOLED Black",
                                    statusText = if (settings.themeMode == "pitch_black") "True OLED #000" else activePalette.name,
                                    icon = Icons.Default.DarkMode,
                                    active = settings.themeMode == "pitch_black",
                                    accentColor = appColors.primary,
                                    onClick = {
                                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                        val nextMode = if (settings.themeMode == "pitch_black") "tinted" else "pitch_black"
                                        viewModel.setThemeMode(nextMode)
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "settings_quick_amoled"
                                )
                            }
                        }
                    }

                    // 3. Structured Audiophile Category Clusters
                    item(key = "group_playback_audio") {
                        SettingsCategoryGroupCard(
                            groupTitle = "Playback, Shuffle & Audio",
                            groupAccent = appColors.primary,
                            tabs = listOf(
                                SettingsCategoryTab.PLAYBACK_QUEUE,
                                SettingsCategoryTab.AUDIO_ENGINE,
                                SettingsCategoryTab.EQUALIZER
                            ),
                            badgeFor = ::liveBadgeFor,
                            onOpenTab = { tab ->
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                openedSection = tab
                            }
                        )
                    }

                    item(key = "group_look_feel") {
                        SettingsCategoryGroupCard(
                            groupTitle = "Look, Feel & Visualizers",
                            groupAccent = appColors.secondary,
                            tabs = listOf(SettingsCategoryTab.APPEARANCE),
                            badgeFor = ::liveBadgeFor,
                            onOpenTab = { tab ->
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                openedSection = tab
                            }
                        )
                    }

                    item(key = "group_library_network") {
                        SettingsCategoryGroupCard(
                            groupTitle = "Library, Storage & Connectivity",
                            groupAccent = appColors.primary,
                            tabs = listOf(
                                SettingsCategoryTab.STORAGE,
                                SettingsCategoryTab.NETWORK
                            ),
                            badgeFor = ::liveBadgeFor,
                            onOpenTab = { tab ->
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                openedSection = tab
                            }
                        )
                    }

                    item(key = "group_system_creator") {
                        SettingsCategoryGroupCard(
                            groupTitle = "System & Creator Support",
                            groupAccent = appColors.goldAccent,
                            tabs = listOf(
                                SettingsCategoryTab.UPDATES_GITHUB,
                                SettingsCategoryTab.DIAGNOSTICS,
                                SettingsCategoryTab.DONATE_CREATOR
                            ),
                            badgeFor = ::liveBadgeFor,
                            onOpenTab = { tab ->
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                openedSection = tab
                            }
                        )
                    }

                    item(key = "settings_footer_signature") {
                        com.anuj.obsidian.ui.components.MadeByAnujFooter(
                            title = "AUVELIS AUDIO",
                            subtitle = androidx.compose.ui.res.stringResource(com.anuj.obsidian.R.string.obsidian_studio_tagline),
                            accentColor = appColors.primary,
                            modifier = Modifier.padding(top = 6.dp, bottom = 152.dp)
                        )
                    }
                }
            } else {
                // Dedicated Opened Category Sub-Page
                val diagCrashLogs by remember(currentSection, viewModel) {
                    if (currentSection == SettingsCategoryTab.DIAGNOSTICS) viewModel.crashLogs
                    else kotlinx.coroutines.flow.flowOf(emptyList())
                }.collectAsStateWithLifecycle(initialValue = viewModel.crashLogs.value)
                val diagRecurringCrashGroups by remember(currentSection, viewModel) {
                    if (currentSection == SettingsCategoryTab.DIAGNOSTICS) viewModel.recurringCrashGroups
                    else kotlinx.coroutines.flow.flowOf(emptyList())
                }.collectAsStateWithLifecycle(initialValue = viewModel.recurringCrashGroups.value)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("settings_opened_page_${currentSection.name.lowercase()}"),
                    contentPadding = PaddingValues(horizontal = DesignTokens.Spacing.lg, vertical = DesignTokens.Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.lg)
                ) {
                    when (currentSection) {
                        SettingsCategoryTab.PLAYBACK_QUEUE -> {
                            settingsPlaybackQueueSection(
                                settings = settings,
                                sleepTimerMinutes = sleepTimerMinutes.takeIf { it > 0 },
                                viewModel = viewModel
                            )
                        }
                        SettingsCategoryTab.AUDIO_ENGINE -> {
                            settingsDacEngineSection(
                                dspState = dspState,
                                settings = settings,
                                sleepTimerMinutes = sleepTimerMinutes.takeIf { it > 0 },
                                viewModel = viewModel,
                                onManageFolders = onManageFolders
                            )
                        }
                        SettingsCategoryTab.EQUALIZER -> {
                            settingsPresetsEqSection(
                                dspState = dspState,
                                viewModel = viewModel
                            )
                        }
                        SettingsCategoryTab.APPEARANCE -> {
                            settingsThemeVisualizerSection(
                                settings = settings,
                                viewModel = viewModel,
                                onOpenColorWheel = { target ->
                                    activeColorTarget = target
                                    showColorWheelPicker = true
                                }
                            )
                        }
                        SettingsCategoryTab.STORAGE -> {
                            settingsDownloadsStorageSection(
                                settings = settings,
                                viewModel = viewModel,
                                context = context,
                                onManageFolders = onManageFolders,
                                onOpenLibraryHealth = onOpenLibraryHealth,
                                downloadFolderPickerLauncher = downloadFolderPickerLauncher,
                                exportBackupLauncher = exportBackupLauncher,
                                importBackupLauncher = importBackupLauncher
                            )
                        }
                        SettingsCategoryTab.NETWORK -> {
                            settingsNetworkNasSection(viewModel = viewModel)
                        }
                        SettingsCategoryTab.UPDATES_GITHUB -> {
                            settingsGitHubUpdatesSection(
                                settings = settings,
                                context = context
                            )
                        }
                        SettingsCategoryTab.DIAGNOSTICS -> {
                            settingsDiagnosticsSection(
                                settings = settings,
                                viewModel = viewModel,
                                context = context,
                                clipboardManager = clipboardManager,
                                crashLogs = diagCrashLogs,
                                recurringCrashGroups = diagRecurringCrashGroups
                            )
                        }
                        SettingsCategoryTab.DONATE_CREATOR -> {
                            item {
                                DonateToCreatorSectionCard(
                                    context = context,
                                    clipboardManager = clipboardManager
                                )
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(156.dp))
                    }
                }
            }
        }

        if (showColorWheelPicker) {
            val currentTrack by remember(viewModel) {
                viewModel.playerState.map { it.currentTrack }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack)
            com.anuj.obsidian.ui.components.ColorWheelPickerSheet(
                initialPrimary = settings.customPrimaryColor,
                initialSecondary = settings.customSecondaryColor,
                initialBackground = settings.customBackgroundColor,
                initialTarget = activeColorTarget,
                currentTrack = currentTrack,
                onDismiss = { showColorWheelPicker = false },
                onApplyColors = { pLong, sLong, bgLong ->
                    viewModel.setCustomColors(pLong, sLong, bgLong)
                    showColorWheelPicker = false
                }
            )
        }
    }
}
