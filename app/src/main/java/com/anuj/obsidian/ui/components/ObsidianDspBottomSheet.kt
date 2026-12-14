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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.dsp.DspDeviceProfileManager
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.theme.AudioPaletteHelper
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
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
    onDismiss: () -> Unit,
    primaryColor: Color? = null,
    secondaryColor: Color? = null,
    surfaceColor: Color? = null
) {
    val dspState by ObsidianDspEngine.dspState.collectAsStateWithLifecycle()
    val baseColors = ObsidianTheme.colors
    val appColors = remember(baseColors, primaryColor, secondaryColor, surfaceColor) {
        if (primaryColor == null && secondaryColor == null && surfaceColor == null) {
            baseColors
        } else {
            AudioPaletteHelper.createHarmonizedThemePalette(
                primary = primaryColor ?: baseColors.primary,
                secondary = secondaryColor ?: baseColors.secondary,
                bg = surfaceColor ?: baseColors.background
            )
        }
    }

    val context = LocalContext.current
    val activeRoute by DspDeviceProfileManager.currentRoute.collectAsStateWithLifecycle()
    LaunchedEffect(dspState) {
        kotlinx.coroutines.delay(350L)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            DspDeviceProfileManager.saveCurrentProfileForActiveRoute(context, dspState)
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) } // 0: Equalizer & Presets, 1: Bass & Spatial, 2: Tube & Convolver
    val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = appColors.surfaceElevated,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = appColors.surfaceBorder)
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
                            .background(if (dspState.isMasterEnabled) appColors.primary.copy(alpha = 0.2f) else appColors.surfaceCard),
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
                        uncheckedTrackColor = appColors.surfaceCard,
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

            // Segmented glass pill switcher (Multi-Band EQ, Bass & Spatial, Tube & Convolver)
            val mornyeTokens = LocalMornyeTokens.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp12,
                        containerColor = mornyeTokens.glassSurfaceMedium,
                        borderColor = mornyeTokens.glassHairlineTop,
                        borderWidth = 0.5.dp
                    )
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val dspTabs = listOf("Multi-Band EQ" to "dsp_tab_eq", "Bass & Spatial" to "dsp_tab_bass_spatial", "Tube & Convolver" to "dsp_tab_tube_convolver")
                dspTabs.forEachIndexed { index, (label, tag) ->
                    val isSelected = selectedTab == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) mornyeTokens.glassSurfaceHigh else Color.Transparent)
                            .clickable { selectedTab = index }
                            .padding(vertical = 9.dp)
                            .testTag(tag),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (isSelected) appColors.primary else mornyeTokens.textSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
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
                        else -> TubeAndReverbTab(dspState = dspState, appColors = appColors)
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}
