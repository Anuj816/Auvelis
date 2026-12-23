package com.anuj.obsidian.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.safePerform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Audiophile Rotary Volume Controller with real-time Android System AudioManager binding.
 * Ideal for devices with broken/worn hardware volume buttons.
 */
@Composable
fun AndroidSystemVolumeController(
    appColors: AppThemePalette,
    modifier: Modifier = Modifier,
    showRotaryDial: Boolean = true
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    val rawMaxVolume = remember {
        runCatching { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()?.toFloat() ?: 15f
    }
    val rawMinVolume = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && audioManager != null) {
            runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC).toFloat() }.getOrDefault(0f)
        } else {
            0f
        }
    }
    val minSystemVolume = remember(rawMinVolume, rawMaxVolume) {
        val safeRawMin = if (rawMinVolume.isFinite()) rawMinVolume.coerceAtLeast(0f) else 0f
        val safeRawMax = if (rawMaxVolume.isFinite()) rawMaxVolume.coerceAtLeast(1f) else 15f
        safeRawMin.coerceAtMost((safeRawMax - 1f).coerceAtLeast(0f))
    }
    val maxSystemVolume = remember(minSystemVolume, rawMaxVolume) {
        val safeRawMax = if (rawMaxVolume.isFinite()) rawMaxVolume else 15f
        safeRawMax.coerceAtLeast(minSystemVolume + 1f)
    }

    var currentVolumeLevel by remember {
        val initial = runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)?.toFloat() }.getOrNull() ?: 8f
        mutableFloatStateOf(initial.coerceIn(minSystemVolume, maxSystemVolume))
    }

    // Register receiver to track volume key events and bluetooth volume changes in real-time
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == "android.media.VOLUME_CHANGED_ACTION" || intent?.action == "android.media.RINGER_MODE_CHANGED") {
                    try {
                        audioManager?.let {
                            currentVolumeLevel = it.getStreamVolume(AudioManager.STREAM_MUSIC)
                                .toFloat()
                                .coerceIn(minSystemVolume, maxSystemVolume)
                        }
                    } catch (e: Exception) {
                        com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AndroidSystemVolumeController.onReceive - attempt")
                    }
                }
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION").apply {
            addAction("android.media.RINGER_MODE_CHANGED")
        }
        var isRegistered = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            isRegistered = true
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AndroidSystemVolumeController.onReceive - attempt")
        }
        onDispose {
            if (isRegistered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (e: Exception) {
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AndroidSystemVolumeController.onReceive - attempt")
                }
            }
        }
    }

    fun applySystemVolume(newVol: Float) {
        if (!newVol.isFinite()) return
        val clamped = newVol.coerceIn(minSystemVolume, maxSystemVolume)
        currentVolumeLevel = clamped
        val mgr = audioManager ?: return
        try {
            mgr.setStreamVolume(AudioManager.STREAM_MUSIC, clamped.roundToInt(), AudioManager.FLAG_SHOW_UI)
        } catch (_: Exception) {
            try {
                mgr.setStreamVolume(AudioManager.STREAM_MUSIC, clamped.roundToInt(), 0)
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AndroidSystemVolumeController.applySystemVolume - attempt")
            }
        }
    }

    val volumeFraction = ((currentVolumeLevel - minSystemVolume) / (maxSystemVolume - minSystemVolume).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val percentageInt = (volumeFraction * 100).toInt().coerceIn(0, 100)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ObsidianShapes.Dp16)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when {
                        percentageInt == 0 -> Icons.AutoMirrored.Filled.VolumeMute
                        percentageInt < 50 -> Icons.AutoMirrored.Filled.VolumeDown
                        else -> Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = "Volume Icon",
                    tint = appColors.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "ANDROID MEDIA VOLUME",
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }

            Text(
                text = "$percentageInt%",
                color = appColors.primary,
                fontSize = 16.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (showRotaryDial) {
            // Circular Rotary Dial Knob
            RotaryVolumeDial(
                percentage = volumeFraction,
                onPercentageChange = { fraction ->
                    val target = minSystemVolume + fraction * (maxSystemVolume - minSystemVolume)
                    applySystemVolume(target)
                },
                appColors = appColors,
                modifier = Modifier.size(170.dp)
            )

            Spacer(modifier = Modifier.height(14.dp))
        }

        // Linear Slider
        Slider(
            value = currentVolumeLevel.coerceIn(minSystemVolume, maxSystemVolume),
            onValueChange = { vol ->
                applySystemVolume(vol)
            },
            valueRange = minSystemVolume..maxSystemVolume,
            colors = SliderDefaults.colors(
                thumbColor = appColors.primary,
                activeTrackColor = appColors.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            modifier = Modifier.fillMaxWidth().testTag("android_volume_slider")
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Quick Preset Steps Buttons (-1 Step, +1 Step, Mute, Max)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickVolumeButton(
                label = "MUTE",
                isSelected = percentageInt == 0,
                onClick = {
                    haptic.safePerform(HapticFeedbackType.LongPress)
                    applySystemVolume(minSystemVolume)
                },
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
            QuickVolumeButton(
                label = "- 1",
                isSelected = false,
                onClick = {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    applySystemVolume(currentVolumeLevel - 1f)
                },
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
            QuickVolumeButton(
                label = "+ 1",
                isSelected = false,
                onClick = {
                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    applySystemVolume(currentVolumeLevel + 1f)
                },
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
            QuickVolumeButton(
                label = "MAX",
                isSelected = percentageInt >= 98,
                onClick = {
                    haptic.safePerform(HapticFeedbackType.LongPress)
                    applySystemVolume(maxSystemVolume)
                },
                appColors = appColors,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * Interactive 270-degree Rotary Dial Knob with smooth touch angle detection
 */
@Composable
fun RotaryVolumeDial(
    percentage: Float,
    onPercentageChange: (Float) -> Unit,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val primaryColor = appColors.primary
    val trackBgColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    val activeTrackBrush = remember(primaryColor, appColors.secondary) {
        Brush.sweepGradient(
            colors = listOf(
                primaryColor.copy(alpha = 0.6f),
                primaryColor,
                appColors.secondary
            )
        )
    }

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val touchPos = change.position
                    val angleRad = atan2(touchPos.y - center.y, touchPos.x - center.x)
                    var angleDeg = Math.toDegrees(angleRad.toDouble()).toFloat()
                    if (angleDeg < 0) angleDeg += 360f

                    // Rotary angle from 135 deg (0%) to 405 deg (100%) - sweep of 270 deg
                    // 135 deg = bottom-left, 270 deg = top, 45 deg / 405 deg = bottom-right
                    val normalizedAngle = if (angleDeg >= 135f) {
                        angleDeg - 135f
                    } else {
                        angleDeg + (360f - 135f)
                    }

                    if (normalizedAngle in 0f..270f) {
                        val fraction = (normalizedAngle / 270f).coerceIn(0f, 1f)
                        onPercentageChange(fraction)
                        haptic.safePerform(HapticFeedbackType.TextHandleMove)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val knobSurfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
        Spacer(
            modifier = Modifier
                .size(150.dp)
                .drawWithCache {
                    val strokeWidth = 14.dp.toPx()
                    val diameter = (size.minDimension - strokeWidth).coerceAtLeast(1f)
                    val arcSize = Size(diameter, diameter)
                    val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                    val arcStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    val innerStroke = Stroke(width = 1.5.dp.toPx())
                    val centerOffset = Offset(size.width / 2f, size.height / 2f)
                    val innerRadius = (diameter / 2f - strokeWidth * 0.8f).coerceAtLeast(1f)
                    val dotRadius = (diameter / 2f).coerceAtLeast(1f)
                    val dotMarkerSize = 6.dp.toPx()

                    onDrawBehind {
                        if (size.minDimension <= 2f) return@onDrawBehind
                        drawArc(
                            color = trackBgColor,
                            startAngle = 135f,
                            sweepAngle = 270f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = arcStroke
                        )

                        val activeSweep = (percentage * 270f).coerceIn(0.1f, 270f)
                        drawArc(
                            brush = activeTrackBrush,
                            startAngle = 135f,
                            sweepAngle = activeSweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = arcStroke
                        )

                        drawCircle(
                            color = knobSurfaceColor,
                            radius = innerRadius,
                            center = centerOffset
                        )
                        drawCircle(
                            color = trackBgColor,
                            radius = innerRadius,
                            center = centerOffset,
                            style = innerStroke
                        )

                        val currentAngleRad = Math.toRadians((135f + activeSweep).toDouble())
                        val dotX = centerOffset.x + (dotRadius * cos(currentAngleRad)).toFloat()
                        val dotY = centerOffset.y + (dotRadius * sin(currentAngleRad)).toFloat()

                        drawCircle(
                            color = primaryColor,
                            radius = dotMarkerSize,
                            center = Offset(dotX, dotY)
                        )
                    }
                }
        )

        // Center Volume Percentage & Label
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${(percentage * 100).toInt()}%",
                color = appColors.textPrimary,
                fontSize = 22.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "VOLUME",
                color = appColors.textSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp
            )
        }
    }
}

@Composable
private fun QuickVolumeButton(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val colorScheme = MaterialTheme.colorScheme
    val idleContainer = remember(colorScheme) { colorScheme.surfaceContainerHigh.copy(alpha = 0.48f) }
    val activeContainer = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
    val idleBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
    val activeBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.30f) }
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) activeContainer else idleContainer,
        animationSpec = colorSpec,
        label = "quick_volume_container"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) activeBorder else idleBorder,
        animationSpec = colorSpec,
        label = "quick_volume_border"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
        animationSpec = colorSpec,
        label = "quick_volume_content"
    )

    Surface(
        onClick = onClick,
        shape = ObsidianShapes.Dp12,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, borderColor),
        tonalElevation = 0.dp,
        modifier = modifier
            .height(48.dp)
            .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp12)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = contentColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Floating Obsidian Volume Dialog overlay.
 */
@Composable
fun AndroidVolumeDialog(
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = ObsidianShapes.Dp24,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .padding(4.dp)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HARDWARE VOLUME OVERRIDE",
                        color = appColors.primary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                AndroidSystemVolumeController(
                    appColors = appColors,
                    showRotaryDial = true
                )
            }
        }
    }
}
