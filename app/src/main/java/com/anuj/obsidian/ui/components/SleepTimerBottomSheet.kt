package com.anuj.obsidian.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlin.math.roundToInt
import com.anuj.obsidian.ui.components.mornye.MornyeSlider
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val SleepExtendMinutes = listOf(5, 10, 15)
private val SleepPresetRows = listOf(listOf(15, 30, 45), listOf(60, 90, 120))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerBottomSheet(
    currentTimerMinutes: Int?,
    onSetTimer: (Int) -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val is24HourClock = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }
    var customTimerMinutes by remember(currentTimerMinutes) {
        mutableIntStateOf(if (currentTimerMinutes != null && currentTimerMinutes > 0) currentTimerMinutes else 30)
    }
    val isTimerActive = currentTimerMinutes != null && (currentTimerMinutes > 0 || currentTimerMinutes == -1)
    val estimatedStopLabel = remember(customTimerMinutes, is24HourClock) {
        SleepTimerClockHelper.formatEstimatedStopTime(
            minutes = customTimerMinutes,
            is24Hour = is24HourClock
        )
    }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            
        onDismissRequest = onDismiss,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        dragHandle = {
            androidx.compose.material3.BottomSheetDefaults.DragHandle(
                color = appColors.surfaceBorder
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Bedtime,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "SLEEP TIMER",
                        color = appColors.primary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }
                AnimatedVisibility(
                    visible = isTimerActive,
                    enter = fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                        scaleIn(initialScale = 0.80f, animationSpec = MotionSpec.SpringPop),
                    exit = fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                        scaleOut(targetScale = 0.80f, animationSpec = MotionSpec.SpringMicro)
                ) {
                    MornyeSurface(
                        shape = ObsidianShapes.Dp8,
                        color = appColors.primary.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, appColors.primary)
                    ) {
                        Text(
                            text = if (currentTimerMinutes == -1) "ACTIVE: TRACK END" else "ACTIVE: ${currentTimerMinutes}m",
                            color = appColors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            Text(
                text = "Smoothly fades out audio and pauses playback upon expiry",
                color = appColors.textMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            // End of Current Track Quick Toggle
            Surface(
                shape = ObsidianShapes.Dp10,
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp10)
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp10,
                        containerColor = appColors.surfaceCard,
                        borderColor = if (currentTimerMinutes == -1) appColors.primary else appColors.surfaceBorder,
                        elevated = currentTimerMinutes == -1,
                        accentTint = if (currentTimerMinutes == -1) appColors.primary else null,
                        accentBlend = 0.12f
                    )
                    .clickable {
                        onSetTimer(-1)
                        onDismiss()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "End of Current Track",
                        color = if (currentTimerMinutes == -1) appColors.primary else appColors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (currentTimerMinutes == -1) "ON" else "STOP AFTER SONG",
                        color = if (currentTimerMinutes == -1) appColors.primary else appColors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (currentTimerMinutes != null && currentTimerMinutes > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SleepExtendMinutes.forEach { addMins ->
                        MornyeOutlinedButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val nextVal = (currentTimerMinutes + addMins).coerceAtMost(180)
                                customTimerMinutes = nextVal
                                onSetTimer(nextVal)
                            },
                            shape = ObsidianShapes.Dp10,
                            border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.primary),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10)
                        ) {
                            Text("+${addMins} Min", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Lightweight static 2x3 Quick Preset Grid (avoids nested LazyVerticalGrid measurement overhead)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SleepPresetRows.forEach { rowMins ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        rowMins.forEach { mins ->
                            val isSelected = (currentTimerMinutes == mins) || (customTimerMinutes == mins)
                            Surface(
                                shape = ObsidianShapes.Dp10,
                                color = Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp10)
                                    .obsidianMaterialSurface(
                                        shape = ObsidianShapes.Dp10,
                                        containerColor = appColors.surfaceCard,
                                        borderColor = if (isSelected) appColors.primary else appColors.surfaceBorder,
                                        elevated = isSelected,
                                        accentTint = if (isSelected) appColors.primary else null,
                                        accentBlend = 0.14f
                                    )
                                    .clickable {
                                        customTimerMinutes = mins
                                        onSetTimer(mins)
                                        onDismiss()
                                    }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                ) {
                                    Text(
                                        text = "${mins} Min",
                                        color = if (isSelected) appColors.primary else appColors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Custom Slider
            Surface(
                color = Color.Transparent,
                shape = ObsidianShapes.Dp14,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp14,
                        containerColor = appColors.surfaceCard,
                        borderColor = appColors.surfaceBorder
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Custom: $customTimerMinutes Minutes",
                        color = appColors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (estimatedStopLabel.isNotBlank()) {
                        Text(
                            text = estimatedStopLabel,
                            color = appColors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    MornyeSlider(
                        value = customTimerMinutes.toFloat(),
                        onValueChange = { customTimerMinutes = it.roundToInt().coerceIn(1, 180) },
                        valueRange = 1f..180f,
                        colors = SliderDefaults.colors(
                            thumbColor = appColors.primary,
                            activeTrackColor = appColors.primary,
                            inactiveTrackColor = appColors.surfaceBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("1m", color = appColors.textMuted, fontSize = 11.sp)
                        Text("60m", color = appColors.textMuted, fontSize = 11.sp)
                        Text("120m", color = appColors.textMuted, fontSize = 11.sp)
                        Text("180m", color = appColors.textMuted, fontSize = 11.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isTimerActive) {
                    MornyeButton(
                        onClick = {
                            onCancelTimer()
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF5252).copy(alpha = 0.15f),
                            contentColor = Color(0xFFFF5252)
                        ),
                        border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.5f)),
                        shape = ObsidianShapes.Dp10,
                        modifier = Modifier
                            .weight(1f)
                            .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Turn Off", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                MornyeButton(
                    onClick = {
                        onSetTimer(customTimerMinutes)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = Color.Black
                    ),
                    shape = ObsidianShapes.Dp10,
                    modifier = Modifier
                        .weight(1f)
                        .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10)
                ) {
                    Icon(Icons.Default.Timer, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Start (${customTimerMinutes}m)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
