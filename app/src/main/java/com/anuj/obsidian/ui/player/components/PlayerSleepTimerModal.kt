package com.anuj.obsidian.ui.player.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.SleepTimerClockHelper
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlin.math.roundToInt
import com.anuj.obsidian.ui.components.mornye.MornyeSlider
import com.anuj.obsidian.ui.components.mornye.MornyeOutlinedButton
import com.anuj.obsidian.ui.components.mornye.MornyeGlassFilterChip
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeSurface
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private val PlayerSleepExtendMinutes = listOf(5, 10, 15)
private val PlayerSleepTimerOptions = listOf(5, 10, 15, 30, 45, 60, 90, 120)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSleepTimerModal(
    sleepTimerMinutes: Int?,
    onSetSleepTimer: (Int) -> Unit,
    onCancelSleepTimer: () -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val is24HourClock = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }
    var customTimerMinutes by remember(sleepTimerMinutes) {
        mutableIntStateOf(if (sleepTimerMinutes != null && sleepTimerMinutes > 0) sleepTimerMinutes else 30)
    }
    val isTimerActive = sleepTimerMinutes != null && (sleepTimerMinutes > 0 || sleepTimerMinutes == -1)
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
            BottomSheetDefaults.DragHandle(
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
                Text(
                    text = "SLEEP TIMER",
                    color = appColors.primary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                if (isTimerActive) {
                    MornyeSurface(
                        shape = ObsidianShapes.Dp8,
                        color = appColors.primary.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, appColors.primary)
                    ) {
                        Text(
                            text = if (sleepTimerMinutes == -1) "ACTIVE: TRACK END" else "ACTIVE: ${sleepTimerMinutes}m",
                            color = appColors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            Text(
                text = "Smoothly fades out audio and stops playback upon expiry",
                color = appColors.textMuted,
                fontSize = 11.5.sp
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Obsidian End-of-Track Quick Toggle
            Surface(
                onClick = {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    onSetSleepTimer(-1)
                    onDismiss()
                },
                shape = ObsidianShapes.Dp12,
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp12)
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp12,
                        containerColor = appColors.surfaceCard,
                        elevated = sleepTimerMinutes == -1,
                        accentTint = if (sleepTimerMinutes == -1) appColors.primary else null,
                        accentBlend = if (sleepTimerMinutes == -1) 0.16f else 0f,
                        borderColor = if (sleepTimerMinutes == -1) appColors.primary.copy(alpha = 0.52f) else null
                    )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "End of Current Track",
                            color = if (sleepTimerMinutes == -1) appColors.primary else appColors.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Stop gracefully when the playing track finishes",
                            color = appColors.textMuted,
                            fontSize = 11.sp
                        )
                    }
                    if (sleepTimerMinutes == -1) {
                        Text(
                            text = "ON",
                            color = appColors.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            // Quick +5m / +10m Extend Bar when a countdown timer is already running
            if (sleepTimerMinutes != null && sleepTimerMinutes > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlayerSleepExtendMinutes.forEach { addMins ->
                        MornyeOutlinedButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                val nextVal = (sleepTimerMinutes + addMins).coerceAtMost(180)
                                customTimerMinutes = nextVal
                                onSetSleepTimer(nextVal)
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

            Spacer(modifier = Modifier.height(14.dp))

            // Interactive Scroller / Slider
            Surface(
                color = Color.Transparent,
                shape = ObsidianShapes.Dp14,
                modifier = Modifier
                    .fillMaxWidth()
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp14,
                        containerColor = appColors.surfaceCard
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "${customTimerMinutes} Minutes",
                        color = appColors.textPrimary,
                        fontSize = 24.sp,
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
                        value = customTimerMinutes.toFloat().coerceIn(1f, 180f),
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

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Quick Presets",
                color = appColors.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = PlayerSleepTimerOptions,
                    key = { it },
                    contentType = { "sleep_timer_chip" }
                ) { min ->
                    MornyeGlassFilterChip(
                        selected = sleepTimerMinutes != -1 && customTimerMinutes == min,
                        onClick = {
                            customTimerMinutes = min
                            onSetSleepTimer(min)
                            onDismiss()
                        },
                        label = { Text("${min}m", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = appColors.primary,
                            selectedLabelColor = Color.Black,
                            containerColor = appColors.surfaceCard,
                            labelColor = appColors.textSecondary
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Start & Cancel Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isTimerActive) {
                    MornyeOutlinedButton(
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.LongPress)
                            onCancelSleepTimer()
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10),
                        shape = ObsidianShapes.Dp10,
                        border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFFF5252)
                        )
                    ) {
                        Text("Stop Timer", fontWeight = FontWeight.Bold)
                    }
                }

                MornyeButton(
                    onClick = {
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                        onSetSleepTimer(customTimerMinutes)
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .pressSpring(scaleDown = 0.95f, shape = ObsidianShapes.Dp10),
                    shape = ObsidianShapes.Dp10,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = Color.Black
                    )
                ) {
                    Text("Start (${customTimerMinutes}m)", fontWeight = FontWeight.Bold)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
