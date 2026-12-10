package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.audio.dj.CrossfaderCurve
import com.anuj.obsidian.audio.dj.DjDeckState
import com.anuj.obsidian.audio.dj.DjMixerState
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.ui.animation.AnimatedVinylRecordPlatter
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.LosslessGreen
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.WarningAmber
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val DjLoopOptions = listOf(0.25f to "1/4", 1.0f to "1B", 4.0f to "4B", 8.0f to "8B")
private val VuMeterBarShape = ObsidianShapes.Dp3
private val DjChipShape6 = ObsidianShapes.Dp6
private val DjButtonShape8 = ObsidianShapes.Dp8
private val DjCardShape10 = ObsidianShapes.Dp10
private val DjPanelShape12 = ObsidianShapes.Dp12

private fun formatOneDecimal(value: Float): String {
    val safe = if (value.isFinite()) value else 0f
    val tenths = (safe * 10f).roundToInt()
    if (tenths == 0) return "0.0"
    val absT = abs(tenths)
    return if (tenths < 0) "-${absT / 10}.${absT % 10}" else "${absT / 10}.${absT % 10}"
}

private fun formatTwoDecimals(value: Float): String {
    val safe = if (value.isFinite()) value else 0f
    val hundredths = (safe * 100f).roundToInt()
    if (hundredths == 0) return "0.00"
    val absH = abs(hundredths)
    val frac = absH % 100
    val tens = frac / 10
    val ones = frac % 10
    return if (hundredths < 0) "-${absH / 100}.$tens$ones" else "${absH / 100}.$tens$ones"
}

@Composable
internal fun MixerConsoleCard(
    mixerState: DjMixerState,
    deckAColor: Color,
    deckBColor: Color
) {
    val colors = ObsidianTheme.colors
    Surface(
        shape = ObsidianShapes.Dp20,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        border = obsidianOutlineBorder(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Master Volume Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "MASTER OUTPUT",
                        color = colors.textSecondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 0.9.sp
                    )
                }
                Text(
                    text = "${(mixerState.masterVolume * 100).toInt()}%",
                    color = colors.primary,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            Slider(
                value = mixerState.masterVolume,
                onValueChange = { ObsidianDjDeckEngine.setMasterVolume(it) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = colors.primary,
                    activeTrackColor = colors.primary,
                    inactiveTrackColor = colors.surfaceElevated
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dj_master_volume_slider")
            )

            HorizontalDivider(color = colors.surfaceBorder.copy(alpha = 0.6f))

            // Crossfader
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "DECK A", color = deckAColor, fontWeight = FontWeight.Black, fontSize = 11.sp)
                Text(text = "CROSSFADER", color = colors.textSecondary, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.sp)
                Text(text = "DECK B", color = deckBColor, fontWeight = FontWeight.Black, fontSize = 11.sp)
            }

            Slider(
                value = mixerState.crossfaderPosition,
                onValueChange = { ObsidianDjDeckEngine.setCrossfader(it) },
                colors = SliderDefaults.colors(
                    thumbColor = colors.textPrimary,
                    activeTrackColor = deckAColor,
                    inactiveTrackColor = deckBColor
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dj_crossfader_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrossfaderCurve.entries.forEach { curve ->
                    val selected = mixerState.crossfaderCurve == curve
                    Surface(
                        onClick = { ObsidianDjDeckEngine.setCrossfaderCurve(curve) },
                        shape = ObsidianShapes.Dp10,
                        color = if (selected) colors.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = if (selected) null else obsidianOutlineBorder(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("dj_curve_${curve.name.lowercase(Locale.US)}")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text(
                                text = curve.label,
                                color = if (selected) contrastOn(colors.primary) else colors.textSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DjDeckCard(
    deck: DjDeckState,
    deckColor: Color,
    onSelectTrack: () -> Unit,
    onTogglePlay: () -> Unit,
    onCue: () -> Unit,
    onRetry: () -> Unit,
    onScratchDelta: (Long) -> Unit,
    onSeekFraction: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onResetPitch: () -> Unit,
    onTogglePitchRange: () -> Unit,
    onToggleKeyLock: () -> Unit,
    onTriggerCue: (Int) -> Unit,
    onClearCue: (Int) -> Unit,
    onToggleLoop: (Float) -> Unit,
    onToggleKill: (String) -> Unit,
    onBandGainChange: (String, Float) -> Unit,
    onResetEq: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onTrimChange: (Float) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val colors = ObsidianTheme.colors
    var scratchVisualOffsetDeg by remember { mutableFloatStateOf(0f) }

    Surface(
        shape = ObsidianShapes.Dp20,
        color = if (deck.isPlaying) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = if (deck.isPlaying) 2.dp else 0.dp,
        border = BorderStroke(
            1.dp,
            if (deck.isPlaying) deckColor.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Deck ID & Live Tempo BPM + Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = DjChipShape6,
                        color = deckColor.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = deck.deckId.replace("_", " "),
                            color = deckColor,
                            fontWeight = FontWeight.Black,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (deck.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = deckColor
                        )
                    }
                }

                Text(
                    text = "${formatOneDecimal(deck.bpm * deck.effectiveSpeed)} BPM",
                    color = colors.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            }

            // Error banner if track preparation failed
            deck.errorMessage?.let { err ->
                Surface(
                    shape = DjCardShape10,
                    color = ErrorRed.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = err,
                            color = ErrorRed,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onRetry,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Retry deck track", tint = ErrorRed)
                        }
                    }
                }
            }

            // Real-Time VU Meter Bar (isolated leaf composable — zero full-deck recompositions)
            DjDeckVuMeterBar(
                deckId = deck.deckId,
                deckColor = deckColor,
                surfaceElevated = colors.surfaceElevated
            )

            // Header Row: Jog Wheel Platter + Track Info & Transport
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(104.dp)
                        .graphicsLayer {
                            rotationZ = scratchVisualOffsetDeg
                            shape = CircleShape
                            clip = true
                        }
                        .pointerInput(deck.deckId) {
                            detectHorizontalDragGestures(
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    if (!dragAmount.isFinite()) return@detectHorizontalDragGestures
                                    scratchVisualOffsetDeg = (scratchVisualOffsetDeg + dragAmount * 1.4f) % 360f
                                    val deltaMs = (dragAmount * 14f).roundToLong()
                                    onScratchDelta(deltaMs)
                                }
                            )
                        }
                        .clickable { onTogglePlay() }
                        .testTag("dj_jog_${deck.deckId.lowercase(Locale.US)}")
                ) {
                    AnimatedVinylRecordPlatter(
                        isPlaying = deck.isPlaying,
                        coverUrl = deck.track?.albumArtUrl,
                        rpm = 33.3f * (1.0f + (deck.pitchPercent / 100f)),
                        glowColor = deckColor,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = onSelectTrack,
                        shape = DjCardShape10,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = obsidianOutlineBorder(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("dj_select_track_${deck.deckId.lowercase(Locale.US)}")
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(
                                text = deck.track?.title ?: "Select Track...",
                                color = colors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = deck.track?.artist ?: "Tap to load from library",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Primary Transport: CUE & PLAY/PAUSE
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onCue,
                            shape = DjPanelShape12,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.surfaceElevated,
                                contentColor = colors.textPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("dj_cue_${deck.deckId.lowercase(Locale.US)}")
                        ) {
                            Text("CUE", color = colors.textPrimary, fontWeight = FontWeight.Black, fontSize = 11.sp)
                        }

                        Button(
                            onClick = onTogglePlay,
                            shape = DjPanelShape12,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (deck.isPlaying) deckColor else colors.surfaceElevated
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .weight(1.4f)
                                .height(48.dp)
                                .circularBounceClickable { onTogglePlay() }
                                .testTag("dj_play_${deck.deckId.lowercase(Locale.US)}")
                        ) {
                            val fg = if (deck.isPlaying) contrastOn(deckColor) else colors.textPrimary
                            Icon(
                                imageVector = if (deck.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Play/Pause ${deck.deckId}",
                                tint = fg,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (deck.isPlaying) "PAUSE" else "PLAY",
                                color = fg,
                                fontWeight = FontWeight.Black,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            // Seekable Track Progress Bar (isolated leaf composable — zero full-deck recompositions)
            DjDeckTimelineSection(
                deckId = deck.deckId,
                durationMs = deck.durationMs,
                deckColor = deckColor,
                mutedColor = colors.textMuted,
                surfaceElevated = colors.surfaceElevated,
                onSeekFraction = onSeekFraction
            )

            // Hot Cue Pads C1..C4
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                deck.hotCues.forEach { cue ->
                    Surface(
                        shape = DjButtonShape8,
                        color = if (cue.isActive) deckColor else colors.surfaceElevated,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .combinedClickable(
                                onClick = { onTriggerCue(cue.id) },
                                onLongClick = {
                                    if (cue.isActive) {
                                        haptic.safePerform(HapticFeedbackType.LongPress)
                                        onClearCue(cue.id)
                                    }
                                }
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "C${cue.id}",
                                color = if (cue.isActive) contrastOn(deckColor) else colors.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                }
            }

            // Auto-Loop Beat Selector (1/4, 1, 4, 8)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DjLoopOptions.forEach { (beats, label) ->
                    val isThisLoopActive = deck.isLoopActive && deck.loopBeats == beats
                    Surface(
                        onClick = { onToggleLoop(beats) },
                        shape = DjButtonShape8,
                        color = if (isThisLoopActive) deckColor else colors.surfaceElevated,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = label,
                                color = if (isThisLoopActive) contrastOn(deckColor) else colors.textPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // 3-Band EQ Section (Gain sliders + Kill switches + Reset)
            Surface(
                shape = DjPanelShape12,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = obsidianOutlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "3-BAND ISOLATOR EQ",
                            color = colors.textSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                        TextButton(
                            onClick = onResetEq,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, tint = deckColor, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("FLAT", color = deckColor, fontSize = 10.sp, fontWeight = FontWeight.Black)
                        }
                    }

                    DjEqBandRow("HIGH", deck.highGain, deck.highKill, deckColor, { onBandGainChange("high", it) }, { onToggleKill("high") })
                    DjEqBandRow("MID", deck.midGain, deck.midKill, deckColor, { onBandGainChange("mid", it) }, { onToggleKill("mid") })
                    DjEqBandRow("LOW", deck.lowGain, deck.lowKill, deckColor, { onBandGainChange("low", it) }, { onToggleKill("low") })
                }
            }

            // Pitch Controls + Range + Key Lock + Reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = onTogglePitchRange,
                        shape = DjChipShape6,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = obsidianOutlineBorder(),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = "±${deck.pitchRangePercent.toInt()}%",
                                color = deckColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Surface(
                        onClick = onToggleKeyLock,
                        shape = DjChipShape6,
                        color = if (deck.keyLockEnabled) deckColor else MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = if (deck.keyLockEnabled) null else obsidianOutlineBorder(),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = "KEY",
                                color = if (deck.keyLockEnabled) contrastOn(deckColor) else colors.textSecondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                    Surface(
                        onClick = onResetPitch,
                        shape = DjChipShape6,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = obsidianOutlineBorder(),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = "0%",
                                color = colors.textPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Text(
                    text = "${if (deck.pitchPercent >= 0f) "+" else ""}${formatOneDecimal(abs(deck.pitchPercent))}%".let {
                        if (deck.pitchPercent < 0f && !it.startsWith("-")) "-$it" else it
                    },
                    color = deckColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Slider(
                value = deck.pitchPercent.coerceIn(-deck.pitchRangePercent, deck.pitchRangePercent),
                onValueChange = { onPitchChange(it) },
                valueRange = -deck.pitchRangePercent..deck.pitchRangePercent,
                colors = SliderDefaults.colors(
                    thumbColor = deckColor,
                    activeTrackColor = deckColor,
                    inactiveTrackColor = colors.surfaceElevated
                ),
                modifier = Modifier.fillMaxWidth()
            )

            // Channel Volume & Trim Sliders
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("CH VOL", color = colors.textSecondary, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                        Text("${(deck.volume * 100).toInt()}%", color = colors.textPrimary, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
                    }
                    Slider(
                        value = deck.volume.coerceIn(0f, 1f),
                        onValueChange = onVolumeChange,
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = deckColor,
                            activeTrackColor = deckColor,
                            inactiveTrackColor = colors.surfaceElevated
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("TRIM", color = colors.textSecondary, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                        Text("${formatTwoDecimals(deck.trimGain)}x", color = colors.textPrimary, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
                    }
                    Slider(
                        value = deck.trimGain.coerceIn(0.25f, 1.5f),
                        onValueChange = onTrimChange,
                        valueRange = 0.25f..1.5f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.textPrimary,
                            activeTrackColor = deckColor.copy(alpha = 0.8f),
                            inactiveTrackColor = colors.surfaceElevated
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
internal fun DjEqBandRow(
    label: String,
    gain: Float,
    killed: Boolean,
    deckColor: Color,
    onGainChange: (Float) -> Unit,
    onToggleKill: () -> Unit
) {
    val colors = ObsidianTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            onClick = onToggleKill,
            shape = DjButtonShape8,
            color = if (killed) ErrorRed else colors.surfaceCard,
            modifier = Modifier
                .width(56.dp)
                .height(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = if (killed) "X $label" else label,
                    color = if (killed) Color.White else colors.textPrimary,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }

        Slider(
            value = gain.coerceIn(0f, 2f),
            onValueChange = onGainChange,
            valueRange = 0f..2f,
            colors = SliderDefaults.colors(
                thumbColor = if (killed) ErrorRed else deckColor,
                activeTrackColor = if (killed) ErrorRed.copy(alpha = 0.4f) else deckColor,
                inactiveTrackColor = colors.surfaceElevated
            ),
            modifier = Modifier.weight(1f)
        )

        Text(
            text = "${formatOneDecimal(gain)}x",
            color = colors.textSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(34.dp)
        )
    }
}

@Composable
internal fun DjDeckVuMeterBar(
    deckId: String,
    deckColor: Color,
    surfaceElevated: Color
) {
    val telemetryState = ObsidianDjDeckEngine.liveTelemetry.collectAsStateWithLifecycle()
    val meterBrush = remember(deckColor) {
        Brush.horizontalGradient(listOf(deckColor, LosslessGreen, WarningAmber, ErrorRed))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .graphicsLayer {
                shape = VuMeterBarShape
                clip = true
            }
            .background(surfaceElevated)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = telemetryState.value
                    val vu = if (deckId == "DECK_A") t.deckAVu else t.deckBVu
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    scaleX = vu.coerceIn(0f, 1f)
                }
                .background(meterBrush)
        )
    }
}

@Composable
internal fun DjDeckTimelineSection(
    deckId: String,
    durationMs: Long,
    deckColor: Color,
    mutedColor: Color,
    surfaceElevated: Color,
    onSeekFraction: (Float) -> Unit
) {
    val posMs by remember(deckId) {
        ObsidianDjDeckEngine.liveTelemetry
            .map { t ->
                val raw = if (deckId == "DECK_A") t.deckAPosMs else t.deckBPosMs
                (raw / 200L) * 200L
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = ObsidianDjDeckEngine.liveTelemetry.value.let { t ->
            if (deckId == "DECK_A") t.deckAPosMs else t.deckBPosMs
        }
    )
    val durationSafe = durationMs.coerceAtLeast(1L).toFloat()
    val progressFrac = (posMs / durationSafe).coerceIn(0f, 1f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDeckTime(posMs),
                color = deckColor,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "-${formatDeckTime((durationMs - posMs).coerceAtLeast(0L))}",
                color = mutedColor,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        Slider(
            value = progressFrac.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f },
            onValueChange = onSeekFraction,
            colors = SliderDefaults.colors(
                thumbColor = deckColor,
                activeTrackColor = deckColor,
                inactiveTrackColor = surfaceElevated
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

internal fun contrastOn(bg: Color): Color =
    if (bg.luminance() > 0.42f) Color.Black else Color.White

internal fun formatDeckTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return buildString(6) {
        append(mins)
        append(':')
        if (secs < 10L) append('0')
        append(secs)
    }
}
