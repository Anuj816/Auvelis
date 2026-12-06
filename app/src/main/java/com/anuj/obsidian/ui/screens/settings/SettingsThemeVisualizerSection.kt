package com.anuj.obsidian.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.pressScale
import com.anuj.obsidian.ui.components.ColorTarget
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.PRESET_THEMES
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.theme.getActiveThemePalette
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.VisualizerFadeControls

private val ThemePresetCardShape = RoundedCornerShape(14.dp)

fun LazyListScope.settingsThemeVisualizerSection(
    settings: AppSettings,
    viewModel: ObsidianViewModel,
    onOpenColorWheel: (ColorTarget) -> Unit
) {
    item {
        val activePalette = getActiveThemePalette(settings)
        val colors = ObsidianTheme.colors
        val isPitchBlack = settings.themeMode == "pitch_black"
        val fadeOpacity by viewModel.visualizerFadeOpacity.collectAsStateWithLifecycle()
        val fadeMode by viewModel.visualizerFadeMode.collectAsStateWithLifecycle()

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsStudioSectionHeader(
                overline = "VISUAL IDENTITY, OPENGL & SURFACE STUDIO",
                title = "Themes & Visualization Studio",
                subtitle = "OpenGL MilkDrop engine, Dynamic Motion Canvas, OLED Pitch Black & custom RGB accents",
                icon = Icons.Default.Palette,
                badgeText = activePalette.name.uppercase(),
                accentColor = activePalette.primary
            )

            // 0. Visualizer & OpenGL Engine Master Controls
            SettingsStudioCard(
                title = "Visualizer & OpenGL Engine",
                subtitle = if (settings.visualizerMasterEnabled && settings.visualizerPerformanceMode != "disabled") {
                    "Active • ${settings.visualizerPerformanceMode.replace('_', ' ').uppercase()} • ${settings.visualizerFpsLimit} FPS"
                } else {
                    "Disabled • Tap switch below to enable OpenGL & MilkDrop visualizations"
                },
                icon = Icons.Default.Speed,
                accentColor = activePalette.primary
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = { viewModel.showVisualizerSelector(true) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_select_visualizer_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Select Preset",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    androidx.compose.material3.Button(
                        onClick = { viewModel.showImmersiveVisualizer(true) },
                        shape = RoundedCornerShape(12.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = activePalette.primary,
                            contentColor = computeContrastOnColor(activePalette.primary)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_open_visualizer_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fullscreen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Open Visualizer",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }

                SettingsStudioToggleRow(
                    title = "Force Enable Visualizer & OpenGL",
                    description = "Bypasses system power-saving restrictions and force-enables OpenGL visualizers on any mobile hardware",
                    checked = settings.visualizerMasterEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setVisualizerMasterEnabled(enabled)
                        if (enabled) {
                            viewModel.setBackgroundVisualizerEnabled(true)
                            if (settings.visualizerPerformanceMode.equals("disabled", ignoreCase = true)) {
                                viewModel.setVisualizerPerformanceMode("smooth_60")
                            }
                        }
                    }
                )

                SettingsStudioToggleRow(
                    title = "Master Visualizer Engine",
                    description = "Enables or turns off real-time OpenGL ES 2.0/3.0 MilkDrop & spectrum visualizations",
                    checked = settings.visualizerMasterEnabled && settings.visualizerPerformanceMode != "disabled",
                    onCheckedChange = { enabled ->
                        viewModel.setVisualizerMasterEnabled(enabled)
                        if (enabled) {
                            viewModel.setBackgroundVisualizerEnabled(true)
                            if (settings.visualizerPerformanceMode.equals("disabled", ignoreCase = true)) {
                                viewModel.setVisualizerPerformanceMode("smooth_60")
                            }
                        } else {
                            viewModel.setVisualizerFadeOpacity(0f)
                        }
                    },
                    switchTestTag = "switch_visualizer_master"
                )

                val isVisualizationFadeOn = fadeMode != com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED
                SettingsStudioToggleRow(
                    title = "Visualization Fade",
                    description = "Modulates visualizer opacity with audio beats, breathing cycles, or silence (Off by default)",
                    checked = isVisualizationFadeOn,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            viewModel.setVisualizerFadeMode(com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.LIGHT_FADE)
                            if (fadeOpacity <= 0.05f) {
                                viewModel.setVisualizerFadeOpacity(1.0f)
                            }
                        } else {
                            viewModel.setVisualizerFadeMode(com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED)
                        }
                    },
                    switchTestTag = "switch_visualizer_fade"
                )

                val isVisOffAndFadeControls = !settings.visualizerMasterEnabled && settings.playerControlsFadeEnabled
                SettingsStudioToggleRow(
                    title = "Turn Off Visualizations & Fade Controls",
                    description = "Disables visualizers and gently dims full-player controls when idle for distraction-free artwork listening",
                    checked = isVisOffAndFadeControls,
                    onCheckedChange = { enabled ->
                        viewModel.setVisualizationsOffAndFadeControls(enabled)
                    },
                    switchTestTag = "switch_vis_off_fade_controls"
                )

                SettingsStudioToggleRow(
                    title = "Player Background Visualizer",
                    description = "Renders hardware-accelerated OpenGL visualizer behind the Full Player sheet",
                    checked = settings.backgroundVisualizerEnabled,
                    onCheckedChange = { viewModel.setBackgroundVisualizerEnabled(it) }
                )

                SettingsStudioToggleRow(
                    title = "Show Visualizer Everywhere",
                    description = "Extends ambient visualizer across Home, Library & Queue tabs",
                    checked = settings.visualizerShowEverywhere,
                    onCheckedChange = { viewModel.setVisualizerShowEverywhere(it) }
                )

                SettingsStudioToggleRow(
                    title = "Render Above Player Chrome",
                    description = "Draws translucent visualizer layer over player artwork & controls",
                    checked = settings.visualizerAboveChrome,
                    onCheckedChange = { viewModel.setVisualizerAboveChrome(it) }
                )

                SettingsStudioToggleRow(
                    title = "Dynamic Artwork Backdrop",
                    description = "Extracts reactive ambient gradients from the playing song's cover art",
                    checked = settings.visualizerBackgroundMode != "fixed",
                    onCheckedChange = { isDynamic ->
                        viewModel.setVisualizerBackgroundMode(if (isDynamic) "dynamic" else "fixed")
                    }
                )

                SettingsStudioToggleRow(
                    title = "Dynamic Motion Canvas",
                    description = "Animated 60fps cosmic nebula, vinyl turntable & aurora motion backdrops",
                    checked = settings.dynamicCanvasEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setDynamicCanvasSettings(enabled, settings.dynamicCanvasPreset)
                    }
                )

                SettingsStudioToggleRow(
                    title = "Material You Dynamic Wallpaper Colors (Android 12+)",
                    description = "Synchronizes app accent & surface tones with your system wallpaper palette",
                    checked = settings.dynamicMaterialYouEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setDynamicMaterialYouEnabled(enabled)
                    },
                    switchTestTag = "switch_material_you_dynamic"
                )

                SettingsStudioToggleRow(
                    title = "Live Synced Lyrics in Notification & Quick Tile",
                    description = "Displays the active synchronized lyric line in the system media notification & Quick Settings tile, falling back to track tag metadata when unavailable",
                    checked = settings.liveLyricsInNotificationEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setLiveLyricsInNotificationEnabled(enabled)
                    },
                    switchTestTag = "switch_live_notification_lyrics"
                )

                // OpenGL Performance Mode Selector
                Text(
                    text = "OpenGL & GPU Performance Mode",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val perfModes = listOf(
                    "smooth_60" to "Smooth 60 FPS (Full OpenGL)",
                    "balanced" to "Balanced (Adaptive GPU)",
                    "ultra_low_power" to "Battery Saver (Low Power)",
                    "minimalist" to "Minimalist (Lightweight)",
                    "disabled" to "Off (Disabled)"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    perfModes.forEach { (modeKey, modeLabel) ->
                        val isCurrent = if (modeKey == "disabled") {
                            !settings.visualizerMasterEnabled || settings.visualizerPerformanceMode.equals("disabled", ignoreCase = true)
                        } else {
                            settings.visualizerMasterEnabled && settings.visualizerPerformanceMode.equals(modeKey, ignoreCase = true)
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) activePalette.primary.copy(alpha = 0.16f) else colors.surfaceElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (modeKey == "disabled") {
                                        viewModel.setVisualizerMasterEnabled(false)
                                        viewModel.setVisualizerPerformanceMode("disabled")
                                    } else {
                                        viewModel.setVisualizerMasterEnabled(true)
                                        viewModel.setBackgroundVisualizerEnabled(true)
                                        viewModel.setVisualizerPerformanceMode(modeKey)
                                    }
                                }
                                .testTag("vis_perf_mode_$modeKey")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = modeLabel,
                                    color = if (isCurrent) activePalette.primary else colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = activePalette.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Target Frame Rate Selector (30 FPS vs 60 FPS)
                Text(
                    text = "Target Frame Rate Cap",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(30 to "30 FPS (Cool)", 60 to "60 FPS (Ultra Smooth)").forEach { (fps, label) ->
                        val isSel = settings.visualizerFpsLimit == fps || (fps == 60 && settings.visualizerFpsLimit > 30)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSel) activePalette.primary else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { viewModel.setVisualizerFpsLimit(fps) }
                                .testTag("vis_fps_$fps")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text(
                                    text = label,
                                    color = if (isSel) activePalette.onPrimary else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Visualizer Opacity / Intensity Selector
                Text(
                    text = "Visualizer Brightness / Opacity (${(settings.visualizerAlpha * 100).toInt()}%)",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0.35f to "35%", 0.60f to "60%", 0.85f to "85%", 1.0f to "100%").forEach { (alphaVal, label) ->
                        val isSel = kotlin.math.abs(settings.visualizerAlpha - alphaVal) < 0.08f
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) activePalette.primary else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    viewModel.saveVisualizerSettings(
                                        presetId = settings.lastVisualizerPresetId,
                                        bgEnabled = true,
                                        alpha = alphaVal
                                    )
                                }
                                .testTag("vis_alpha_${(alphaVal * 100).toInt()}")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = label,
                                    color = if (isSel) activePalette.onPrimary else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Color Palette Mode & Auto-Cycle Presets
                Text(
                    text = "Visualizer Color Palette Mode",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "ORIGINAL" to "Preset Colors",
                        "APP_THEME" to "Match Theme",
                        "CUSTOM" to "Custom RGB"
                    ).forEach { (cKey, cLabel) ->
                        val isSel = settings.visualizerColorMode.equals(cKey, ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) activePalette.primary else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.setVisualizerColorMode(cKey) }
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                Text(
                                    text = cLabel,
                                    color = if (isSel) activePalette.onPrimary else colors.textPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "Auto-Cycle Visualizer Presets",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "off" to "Manual",
                        "15s" to "15s",
                        "30s" to "30s",
                        "60s" to "60s",
                        "on_track_change" to "Per Song"
                    ).forEach { (cycleKey, cycleLabel) ->
                        val isSel = settings.visualizerCycleMode == cycleKey
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) activePalette.primary else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.setVisualizerCycleMode(cycleKey) }
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 2.dp)) {
                                Text(
                                    text = cycleLabel,
                                    color = if (isSel) activePalette.onPrimary else colors.textPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // 1. Live Surface & Accent Preview Card + Surface Mode Toggle (Full Tinted vs OLED Pitch Black)
            SettingsStudioCard(
                title = "Full-App Theme & Surface Mode",
                subtitle = "${activePalette.name} • ${if (isPitchBlack) "True OLED Pitch Black" else "Rich Tinted Studio Surfaces"}",
                icon = Icons.Default.Palette,
                accentColor = activePalette.primary
            ) {
                // Interactive Mini Preview Surface showing Background + Card + Elevated + Primary/Secondary
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = activePalette.background,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = activePalette.name,
                                    color = activePalette.textPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Full-app surface hierarchy preview",
                                    color = activePalette.textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                                listOf(
                                    activePalette.background,
                                    activePalette.surfaceCard,
                                    activePalette.secondary,
                                    activePalette.primary
                                ).forEach { swatch ->
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(swatch)
                                            .border(1.5.dp, activePalette.surfaceBorder, CircleShape)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onOpenColorWheel(ColorTarget.PRIMARY) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = activePalette.primary,
                                    contentColor = activePalette.onPrimary
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("theme_preview_primary_btn")
                            ) {
                                Text("Primary Accent", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = { onOpenColorWheel(ColorTarget.SECONDARY) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = activePalette.surfaceElevated,
                                    contentColor = activePalette.secondary
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("theme_preview_secondary_btn")
                            ) {
                                Text("Elevated Card", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Tinted Studio Surfaces vs OLED Pitch Black Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "tinted" to "Full Theme Surface",
                        "pitch_black" to "OLED Pitch Black"
                    ).forEach { (modeKey, modeLabel) ->
                        val isSel = settings.themeMode == modeKey || (modeKey == "tinted" && !isPitchBlack)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSel) activePalette.primary else colors.surfaceElevated,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { viewModel.setThemeMode(modeKey) }
                                .testTag("theme_mode_$modeKey")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text(
                                    text = modeLabel,
                                    color = if (isSel) activePalette.onPrimary else colors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // 2. Preset Themes Catalog
            SettingsStudioCard(
                title = "Studio Theme Presets (${PRESET_THEMES.size})",
                subtitle = "Styles backgrounds, cards, borders & accents across the entire app",
                icon = Icons.Default.Palette
            ) {
                val isReducedMotion = DevicePerformanceManager.currentBudget.isReducedMotion
                val presetColorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PRESET_THEMES.forEach { preset ->
                        val isSelected = settings.themePreset == preset.id
                        val cardContainerColor by animateColorAsState(
                            targetValue = if (isSelected) preset.primary.copy(alpha = 0.15f) else colors.surfaceElevated,
                            animationSpec = presetColorSpec,
                            label = "preset_card_bg_${preset.id}"
                        )
                        val cardBorderColor by animateColorAsState(
                            targetValue = if (isSelected) preset.primary.copy(alpha = 0.55f) else colors.surfaceBorder.copy(alpha = 0.45f),
                            animationSpec = presetColorSpec,
                            label = "preset_card_border_${preset.id}"
                        )
                        val titleColor by animateColorAsState(
                            targetValue = if (isSelected) preset.primary else colors.textPrimary,
                            animationSpec = presetColorSpec,
                            label = "preset_card_title_${preset.id}"
                        )
                        val presetCardShape = ThemePresetCardShape
                        Surface(
                            color = cardContainerColor,
                            tonalElevation = if (isSelected) 2.dp else 0.dp,
                            shape = presetCardShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 60.dp)
                                .border(
                                    width = if (isSelected) 1.25.dp else 0.75.dp,
                                    color = cardBorderColor,
                                    shape = presetCardShape
                                )
                                .pressScale(
                                    scaleDown = 0.985f,
                                    shape = presetCardShape,
                                    onClick = { viewModel.selectThemePreset(preset.id) }
                                )
                                .testTag("theme_preset_${preset.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(preset.primary)
                                                .border(1.5.dp, colors.background, CircleShape)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(preset.secondary)
                                                .border(1.5.dp, colors.background, CircleShape)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(preset.surfaceCard)
                                                .border(1.5.dp, colors.background, CircleShape)
                                        )
                                    }

                                    Column {
                                        Text(
                                            text = preset.name,
                                            color = titleColor,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = preset.description,
                                            color = colors.textSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(preset.primary),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = preset.onPrimary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Custom Color Studio
            SettingsStudioCard(
                title = "Custom Color Studio",
                subtitle = "Craft a bespoke RGB palette for accents & studio backgrounds",
                icon = Icons.Default.Palette,
                accentColor = activePalette.primary,
                trailingHeaderContent = {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (settings.themePreset == "custom") activePalette.primary else activePalette.surfaceElevated,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                viewModel.setCustomColors(
                                    settings.customPrimaryColor,
                                    settings.customSecondaryColor,
                                    settings.customBackgroundColor
                                )
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = if (settings.themePreset == "custom") "ACTIVE" else "ENABLE",
                                color = if (settings.themePreset == "custom") activePalette.onPrimary else activePalette.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            ) {
                // Interactive Color Wheel Hero Launcher Banner
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = activePalette.primary.copy(alpha = 0.14f),
                    tonalElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 64.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenColorWheel(ColorTarget.PRIMARY) }
                        .testTag("open_color_wheel_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val colorWheelSweepBrush = remember {
                            Brush.sweepGradient(
                                listOf(
                                    Color(0xFFFF0000),
                                    Color(0xFFFFFF00),
                                    Color(0xFF00FF00),
                                    Color(0xFF00FFFF),
                                    Color(0xFF0000FF),
                                    Color(0xFFFF00FF),
                                    Color(0xFFFF0000)
                                )
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(colorWheelSweepBrush)
                                .border(2.dp, colors.textPrimary, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Palette,
                                contentDescription = "Open Color Wheel",
                                tint = Color.Black,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Interactive Color Wheel",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "360° Hue wheel, luminance sliders & live theme preview",
                                color = colors.textSecondary,
                                fontSize = 12.sp
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = activePalette.primary
                        ) {
                            Text(
                                text = "OPEN",
                                color = activePalette.onPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                // Primary Accent Swatches
                ColorSwatchHeader(
                    title = "Primary Accent Color",
                    accentColor = activePalette.primary,
                    onPickWheel = { onOpenColorWheel(ColorTarget.PRIMARY) }
                )

                val primarySwatches = remember {
                    listOf(
                        0xFF1DB954L to "Emerald",
                        0xFF00E5FFL to "Neon Cyan",
                        0xFFFF007FL to "Magenta",
                        0xFFFFB300L to "Amber Gold",
                        0xFFB388FFL to "Amethyst",
                        0xFFFF5252L to "Crimson",
                        0xFF2979FFL to "Sapphire",
                        0xFFFFFFFFL to "Mono"
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(
                        items = primarySwatches,
                        key = { it.first },
                        contentType = { "primary_color_swatch" }
                    ) { (colorLong, name) ->
                        val isCurrent = settings.customPrimaryColor == colorLong && settings.themePreset == "custom"
                        val swatchColor = Color(colorLong)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                                .clickable {
                                    viewModel.setCustomColors(
                                        colorLong,
                                        settings.customSecondaryColor,
                                        settings.customBackgroundColor
                                    )
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(
                                        if (isCurrent) 3.dp else 1.dp,
                                        if (isCurrent) colors.textPrimary else colors.surfaceBorder,
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = computeContrastOnColor(swatchColor),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = name,
                                color = if (isCurrent) activePalette.primary else colors.textMuted,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Secondary Accent Swatches
                ColorSwatchHeader(
                    title = "Secondary Accent Color",
                    accentColor = activePalette.secondary,
                    onPickWheel = { onOpenColorWheel(ColorTarget.SECONDARY) }
                )

                val secondarySwatches = remember {
                    listOf(
                        0xFFF5A623L to "Gold",
                        0xFFFF0055L to "Rose",
                        0xFF00E5FFL to "Cyan",
                        0xFF69F0AEL to "Mint",
                        0xFFFF7043L to "Flame",
                        0xFF03DAC6L to "Teal",
                        0xFFD4B0FFL to "Lavender"
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(
                        items = secondarySwatches,
                        key = { it.first },
                        contentType = { "secondary_color_swatch" }
                    ) { (colorLong, name) ->
                        val isCurrent = settings.customSecondaryColor == colorLong && settings.themePreset == "custom"
                        val swatchColor = Color(colorLong)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                                .clickable {
                                    viewModel.setCustomColors(
                                        settings.customPrimaryColor,
                                        colorLong,
                                        settings.customBackgroundColor
                                    )
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(
                                        if (isCurrent) 3.dp else 1.dp,
                                        if (isCurrent) colors.textPrimary else colors.surfaceBorder,
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = computeContrastOnColor(swatchColor),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = name,
                                color = if (isCurrent) activePalette.secondary else colors.textMuted,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Background Tone Swatches
                ColorSwatchHeader(
                    title = "Background Canvas Tone",
                    accentColor = activePalette.primary,
                    onPickWheel = { onOpenColorWheel(ColorTarget.BACKGROUND) }
                )

                val bgSwatches = remember {
                    listOf(
                        0xFF06110DL to "Emerald Abyss",
                        0xFF060E14L to "Studio Slate",
                        0xFF060D1AL to "Ocean Navy",
                        0xFF0C0814L to "Night Violet",
                        0xFF120709L to "Velvet Bordeaux"
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    bgSwatches.forEach { (bgLong, name) ->
                        val isCurrent = settings.customBackgroundColor == bgLong && settings.themePreset == "custom"
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(bgLong),
                            tonalElevation = if (isCurrent) 3.dp else 0.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    viewModel.setCustomColors(
                                        settings.customPrimaryColor,
                                        settings.customSecondaryColor,
                                        bgLong
                                    )
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(name, color = Color(0xFFF5F7FA), fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = activePalette.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4b. Player Control Auto-Fade Aesthetics
            SettingsStudioCard(
                title = "Player Control Auto-Fade",
                subtitle = "Auto-dimming player overlays & distraction-free idle listening",
                icon = Icons.Default.AutoAwesome,
                accentColor = activePalette.primary
            ) {
                SettingsStudioToggleRow(
                    title = "Auto-Fade Player Controls",
                    description = "Smoothly dims buttons & overlays after idle playback; tap anywhere to wake controls immediately",
                    checked = settings.playerControlsFadeEnabled,
                    onCheckedChange = { enabled ->
                        viewModel.setPlayerControlsFade(enabled, settings.playerControlsFadeOpacity)
                    },
                    switchTestTag = "switch_player_controls_fade"
                )

                if (settings.playerControlsFadeEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Dimmed Controls Opacity",
                                color = colors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${(settings.playerControlsFadeOpacity * 100).toInt()}%",
                                color = activePalette.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = settings.playerControlsFadeOpacity.coerceIn(0.10f, 0.70f),
                            onValueChange = { op ->
                                viewModel.setPlayerControlsFade(true, op)
                            },
                            valueRange = 0.10f..0.70f,
                            colors = SliderDefaults.colors(
                                thumbColor = activePalette.primary,
                                activeTrackColor = activePalette.primary,
                                inactiveTrackColor = colors.surfaceElevated
                            ),
                            modifier = Modifier.testTag("player_controls_fade_slider")
                        )
                    }
                }

                VisualizerFadeControls(
                    currentFadeOpacity = fadeOpacity,
                    onFadeOpacityChanged = { viewModel.setVisualizerFadeOpacity(it) },
                    currentFadeMode = fadeMode,
                    onFadeModeChanged = { viewModel.setVisualizerFadeMode(it) }
                )
            }

            // 4. System Standby & Display
            SettingsStudioCard(
                title = "System Standby & Display",
                subtitle = "Power management & layout inspection",
                icon = Icons.Default.Speed,
                accentColor = activePalette.primary
            ) {
                Text(
                    text = "Auto-Standby Graceful Timeout",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val timeoutOptions = listOf(
                    0 to "Never (Always Ready)",
                    30 to "30 Minutes",
                    60 to "1 Hour",
                    120 to "2 Hours",
                    180 to "3 Hours"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    timeoutOptions.forEach { (mins, label) ->
                        val isCurrent = settings.inactivityTimeoutMinutes == mins
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) activePalette.primary.copy(alpha = 0.16f) else colors.surfaceElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.setInactivityTimeoutMinutes(mins) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label,
                                    color = if (isCurrent) activePalette.primary else colors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = activePalette.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                SettingsStudioToggleRow(
                    title = "Developer Layout Boundaries",
                    description = "Draws boundary outlines around all Jetpack Compose primitives",
                    checked = settings.showLayoutBounds,
                    onCheckedChange = { viewModel.updateShowLayoutBounds(it) }
                )
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun ColorSwatchHeader(
    title: String,
    accentColor: Color,
    onPickWheel: () -> Unit
) {
    val colors = ObsidianTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = accentColor.copy(alpha = 0.12f),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onPickWheel() }
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                Text(
                    text = "Pick on Wheel",
                    color = accentColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
