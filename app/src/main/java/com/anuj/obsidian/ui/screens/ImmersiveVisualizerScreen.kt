package com.anuj.obsidian.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.VisualizerLibrary
import com.anuj.obsidian.ui.visualizer.ObsidianGpuVisualizer
import kotlinx.coroutines.delay
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton

@Composable
fun ImmersiveVisualizerScreen(
    presetId: Int,
    isPlaying: Boolean,
    currentTrack: DownloadedTrack? = null,
    onTogglePlayPause: () -> Unit = {},
    onSkipNext: () -> Unit = {},
    onSkipPrevious: () -> Unit = {},
    onOpenSelector: () -> Unit = {},
    onSelectPreset: (com.anuj.obsidian.ui.visualizer.VisualizerPreset) -> Unit = {},
    onExit: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    var controlsVisible by remember { mutableStateOf(true) }
    var showProceduralStudio by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    val currentPreset = remember(presetId) { VisualizerLibrary.getPresetById(presetId) }

    val triggerExit = {
        if (!isExiting) {
            isExiting = true
            onExit()
        }
    }

    DisposableEffect(Unit) {
        isExiting = false
        onDispose {
            isExiting = true
        }
    }

    androidx.activity.compose.BackHandler {
        triggerExit()
    }

    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            delay(4000)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                controlsVisible = !controlsVisible
            }
    ) {
        // Full screen visualizer canvas (pause/release GL immediately when exiting or covered by Studio sheet)
        ObsidianGpuVisualizer(
            modifier = Modifier.fillMaxSize(),
            presetId = presetId,
            isPlaying = isPlaying && !showProceduralStudio && !isExiting,
            transitionAlpha = 1f,
            suspendGlRendering = isExiting || showProceduralStudio
        )

        // Floating Overlay Controls
        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
        AnimatedVisibility(
            visible = controlsVisible,
            enter = if (isReducedMotion) {
                com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
            } else {
                fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.Player.FadeEnterSpring)
            },
            exit = if (isReducedMotion) {
                com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut
            } else {
                fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.Player.FadeExitSpring)
            },
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp20,
                        color = Color.Black.copy(alpha = 0.55f)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = currentPreset.name,
                                color = Color.White,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val parsedPreset = remember(currentPreset.id) { com.anuj.obsidian.ui.visualizer.VisualizerLibrary.getParsedPreset(currentPreset.id) }
                            val hasProjectMSource = parsedPreset?.sourceFile != null || !parsedPreset?.rawMilkContent.isNullOrBlank()
                            val isProjectMLoaded = com.anuj.obsidian.ui.visualizer.ProjectMNative.isLoaded
                            val engineLabel = if (currentPreset.category == com.anuj.obsidian.ui.visualizer.VisualizerCategory.OBSIDIAN_MILKDROP) {
                                if (isProjectMLoaded && hasProjectMSource) {
                                    "MILKDROP • PROJECTM"
                                } else {
                                    "AUVELIS MILKDROP GPU"
                                }
                            } else {
                                "AUVELIS GPU ENGINE"
                            }
                            Text(
                                text = engineLabel,
                                color = appColors.primary,
                                fontFamily = ObsidianTheme.monoFont,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val hudOn by com.anuj.obsidian.ui.visualizer.Milkdrop3Controller.hudVisible.collectAsStateWithLifecycle()
                        MornyeIconButton(
                            onClick = {
                                com.anuj.obsidian.ui.visualizer.Milkdrop3Controller.toggleHud()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.58f))
                                .testTag("immersive_hud_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "Toggle HUD",
                                tint = if (hudOn) appColors.primary else Color.White
                            )
                        }

                        MornyeIconButton(
                            onClick = { showProceduralStudio = true },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.58f))
                                .testTag("immersive_studio_button")
                        ) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Default.AutoAwesome,
                                contentDescription = "Preset Studio",
                                tint = appColors.secondary
                            )
                        }

                        MornyeIconButton(
                            onClick = onOpenSelector,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.58f))
                                .testTag("immersive_selector_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = "Select Visualizer",
                                tint = Color.White
                            )
                        }

                        MornyeButton(
                            onClick = triggerExit,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            shape = ObsidianShapes.Dp24,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("immersive_exit_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Exit Visualizer",
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = " Exit",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                // MilkDrop 3 Diagnostic HUD Overlay
                com.anuj.obsidian.ui.visualizer.Milkdrop3HudOverlay(
                    modifier = Modifier.align(Alignment.TopStart)
                )

                // Bottom Floating Playback Bar
                if (currentTrack != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp, start = 20.dp, end = 20.dp),
                        shape = ObsidianShapes.Dp28,
                        color = Color.Black.copy(alpha = 0.72f)
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f, fill = false),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = currentTrack.title,
                                    color = Color.White,
                                    fontFamily = ObsidianTheme.displayFont,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Text(
                                    text = "${currentTrack.artist} • ${currentTrack.format.ifBlank { "FLAC" }}",
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontFamily = ObsidianTheme.monoFont,
                                    fontSize = 10.5.sp,
                                    maxLines = 1
                                )
                            }
                            MornyeIconButton(onClick = onSkipPrevious, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White)
                            }
                            MornyeIconButton(
                                onClick = onTogglePlayPause,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(appColors.primary)
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color.Black
                                )
                            }
                            MornyeIconButton(onClick = onSkipNext, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }

        if (showProceduralStudio) {
            com.anuj.obsidian.ui.visualizer.VisualizerStudioSheet(
                albumPrimaryColor = appColors.primary,
                albumSecondaryColor = appColors.secondary,
                albumAccentColor = appColors.tertiary,
                isPlaying = isPlaying,
                onPresetSaved = { savedPreset ->
                    onSelectPreset(savedPreset)
                    showProceduralStudio = false
                },
                onDismiss = { showProceduralStudio = false }
            )
        }
    }
}
