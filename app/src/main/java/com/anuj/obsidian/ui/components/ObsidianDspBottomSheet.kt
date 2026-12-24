package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ObsidianApplication
import kotlinx.coroutines.launch
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.dsp.DspDeviceProfileManager
import com.anuj.obsidian.ui.dsp.DspSection
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager

internal fun dspPanelEnter(isReducedMotion: Boolean): EnterTransition =
    if (isReducedMotion) {
        fadeIn(tween(110))
    } else {
        fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
            expandVertically(animationSpec = MotionSpec.SpringExpandIntSize)
    }

internal fun dspPanelExit(isReducedMotion: Boolean): ExitTransition =
    if (isReducedMotion) {
        fadeOut(tween(90))
    } else {
        fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
            shrinkVertically(animationSpec = MotionSpec.SpringExpandIntSize)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsidianDspBottomSheet(
    onDismiss: () -> Unit
) {
    val dspState by ObsidianDspEngine.dspState.collectAsStateWithLifecycle()
    // DSP controls always follow the app theme, never album-art-derived colors.
    val appColors = ObsidianTheme.colors

    val context = LocalContext.current
    val activeRoute by DspDeviceProfileManager.currentRoute.collectAsStateWithLifecycle()
    LaunchedEffect(dspState) {
        kotlinx.coroutines.delay(350L)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            DspDeviceProfileManager.saveCurrentProfileForActiveRoute(context, dspState)
        }
    }
    val latestDspState by androidx.compose.runtime.rememberUpdatedState(dspState)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            // The debounced save above dies with the sheet; persist the last edit on close.
            val appCtx = context.applicationContext
            ObsidianApplication.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                DspDeviceProfileManager.saveCurrentProfileForActiveRoute(appCtx, latestDspState)
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) } // 0: EQ & Presets, 1: Bass & Spatial, 2: Tube & Convolver, 3: V4A FX
    val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        },
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.92f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            // Header with Master Toggle & Close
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
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (dspState.isMasterEnabled) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = if (dspState.isMasterEnabled) appColors.primary else appColors.textMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PARAMETRIC DSP ENGINE",
                            color = appColors.primary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (dspState.isMasterEnabled) {
                                "${activeRoute.displayName} • 32-Bit ACTIVE"
                            } else {
                                "${activeRoute.displayName} • DSP Bypass"
                            },
                            color = if (dspState.isMasterEnabled) appColors.secondary else appColors.textMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    ObsidianSwitch(
                        checked = dspState.isMasterEnabled,
                        onCheckedChange = { isEnabled ->
                            ObsidianDspEngine.updateState { it.copy(isMasterEnabled = isEnabled) }
                        },
                        activeColor = appColors.primary,
                        uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.testTag("dsp_master_switch")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("dsp_sheet_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close DSP Controls",
                            tint = appColors.textPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Live Studio Chain: lit modules are actually processing; tap jumps to its tab.
            DspChainStrip(
                onSectionClick = { section -> selectedTab = dspTabForSection(section) },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Segmented pill switcher (2x2 so all four DSP pages stay readable on narrow screens)
            Column(
                modifier = Modifier
                    .fillMaxWidth().clip(ObsidianShapes.Dp12)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp12)
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val dspTabs = listOf(
                    "Multi-Band EQ" to "dsp_tab_eq",
                    "Bass & Spatial" to "dsp_tab_bass_spatial",
                    "Tube & Convolver" to "dsp_tab_tube_convolver",
                    "V4A FX" to "dsp_tab_v4a"
                )
                dspTabs.chunked(2).forEachIndexed { rowIndex, rowTabs ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rowTabs.forEachIndexed { columnIndex, (label, tag) ->
                            val index = rowIndex * 2 + columnIndex
                            val isSelected = selectedTab == index
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(ObsidianShapes.Dp8)
                                    .background(if (isSelected) appColors.primary.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable { selectedTab = index }
                                    .padding(vertical = 7.dp)
                                    .testTag(tag),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) appColors.primary else appColors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Main Scrollable Tab Area with Obsidian Spring Crossfade
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    if (isReducedMotion) {
                        ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut
                    } else {
                        fadeIn(ObsidianMotion.PlayerFadeEnterSpring) togetherWith
                            fadeOut(ObsidianMotion.PlayerFadeExitSpring)
                    }
                },
                label = "dsp_sheet_tab_transition",
                modifier = Modifier.weight(1f)
            ) { tab ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    when (tab) {
                        0 -> EqualizerAndPresetsTab(dspState = dspState, appColors = appColors)
                        1 -> BassAndSpatialTab(dspState = dspState, appColors = appColors)
                        2 -> TubeAndReverbTab(dspState = dspState, appColors = appColors)
                        else -> V4aEffectsTab(dspState = dspState, appColors = appColors)
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

private fun dspTabForSection(section: DspSection): Int = when (section) {
    DspSection.PREAMP, DspSection.EQ, DspSection.PARAMETRIC -> 0
    DspSection.BASS, DspSection.CLARITY, DspSection.SURROUND, DspSection.CROSSFEED,
    DspSection.DIFF_SURROUND, DspSection.HS_PLUS -> 1
    DspSection.TUBE, DspSection.ANALOG_X, DspSection.REVERB, DspSection.CONVOLVER -> 2
    else -> 3
}
