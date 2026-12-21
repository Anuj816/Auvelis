package com.anuj.obsidian.ui.player.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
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
import kotlin.math.roundToInt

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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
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
                    Surface(
                        shape = ObsidianShapes.Dp8,
                        color = appColors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f))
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
                border = BorderStroke(0.75.dp, if (sleepTimerMinutes == -1) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = if (sleepTimerMinutes == -1) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp12)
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
                        OutlinedButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                val nextVal = (sleepTimerMinutes + addMins).coerceAtMost(180)
                                customTimerMinutes = nextVal
                                onSetSleepTimer(nextVal)
                            },
                            shape = ObsidianShapes.Dp10,
                            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = appColors.primary.copy(alpha = 0.16f),
                                contentColor = appColors.primary
                            ),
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
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                shape = ObsidianShapes.Dp14,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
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
                    Slider(
                        value = customTimerMinutes.toFloat().coerceIn(1f, 180f),
                        onValueChange = { customTimerMinutes = it.roundToInt().coerceIn(1, 180) },
                        valueRange = 1f..180f,
                        colors = SliderDefaults.colors(
                            thumbColor = appColors.primary,
                            activeTrackColor = appColors.primary,
                            inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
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
                    FilterChip(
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
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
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
                    OutlinedButton(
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
                        border = BorderStroke(0.75.dp, Color(0xFFFF5252).copy(alpha = 0.30f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0xFFFF5252).copy(alpha = 0.16f),
                            contentColor = Color(0xFFFF5252)
                        )
                    ) {
                        Text("Stop Timer", fontWeight = FontWeight.Bold)
                    }
                }

                Button(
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
