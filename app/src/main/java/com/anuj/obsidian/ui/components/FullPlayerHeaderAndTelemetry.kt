package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.audio.usb.UsbDacHardwareStatus
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.sharedTrackArtist
import com.anuj.obsidian.ui.animation.sharedTrackTitle
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.AudioOutputQualityEvaluator
import com.anuj.obsidian.util.BluetoothAudioInfo
import com.anuj.obsidian.util.TrackQualityClassifier

private val GoldAccent = Color(0xFFFFD700)
private val GoldAccent50 = Color(0xFFFFD700).copy(alpha = 0.50f)
private val GoldContainer = Color(0xFF2B240F)
private val White66 = Color.White.copy(alpha = 0.66f)
private val HeaderGlassFill = Color.White.copy(alpha = 0.10f)
private val HeaderGlassActive = Color.White.copy(alpha = 0.20f)
private val HeaderGlassBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
private val HeaderGlassActiveBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f))
private val GoldBadgeBorder = BorderStroke(1.dp, GoldAccent50)

@Composable
internal fun FullPlayerTopHeaderBar(
    track: DownloadedTrack,
    isSheet: Boolean,
    isLandscape: Boolean,
    showInlineQueue: Boolean,
    isUsbBitPerfect: Boolean,
    dynamicPrimaryColor: Color,
    onDismiss: () -> Unit,
    onToggleInlineQueue: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    modifier: Modifier = Modifier
) {
    val headerBadgeLabel = remember(
        isUsbBitPerfect,
        isLandscape,
        track.format,
        track.sampleRate
    ) {
        if (isUsbBitPerfect) {
            "BIT-PERFECT DAC"
        } else if (isLandscape) {
            val verifiedSpec = AudioOutputQualityEvaluator.buildVerifiedAudioSpecLine(
                sampleRate = track.sampleRate,
                bitrateKbps = 0,
                fileSizeMb = 0f,
                durationSeconds = 0,
                format = track.format
            )
            verifiedSpec.ifBlank { "NOW PLAYING" }
        } else {
            "NOW PLAYING"
        }
    }

    val handleColor = Color.White.copy(alpha = 0.30f)
    val handleQueueClick = remember(isLandscape, onOpenQueue, onToggleInlineQueue) {
        { if (isLandscape) onOpenQueue() else onToggleInlineQueue() }
    }
    val handleTagInspectorClick = remember(track, onOpenTagInspector) {
        { onOpenTagInspector(track) }
    }

    if (!isLandscape) {
        // Sleek portrait chrome: only the centered grab handle is visible. The dismiss/queue,
        // output-status and tag-inspector targets stay as transparent 48dp hit areas so they
        // remain reachable (and testable) without cluttering the Now Playing surface.
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(48.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = when {
                            isSheet -> "Collapse full player"
                            showInlineQueue -> "Close queue"
                            else -> "Open queue"
                        }
                    }
                    .circularBounceClickable(onClick = if (isSheet) onDismiss else handleQueueClick)
                    .testTag(if (isSheet) "full_player_dismiss" else "full_player_queue_btn")
            ) { }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Audio output status: $headerBadgeLabel. Tap for USB DAC inspector."
                    }
                    .clickable(onClick = onOpenUsbDacDialog)
                    .testTag("full_player_made_by_anuj_logo")
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(3.5.dp)
                        .background(handleColor, CircleShape)
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(48.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Open track tag inspector"
                    }
                    .circularBounceClickable(onClick = handleTagInspectorClick)
                    .testTag("full_player_tag_inspector")
            ) { }
        }
        return
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        // Left action: Dismiss (when sheet) or Queue toggle (when Player tab)
        Box(modifier = Modifier.align(Alignment.CenterStart)) {
            if (isSheet) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Collapse full player"
                        }
                        .circularBounceClickable(onClick = onDismiss)
                        .testTag("full_player_dismiss")
                ) {
                    Surface(
                        shape = CircleShape,
                        color = HeaderGlassFill,
                        border = HeaderGlassBorder,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = if (showInlineQueue) "Close queue" else "Open queue"
                        }
                        .circularBounceClickable(onClick = handleQueueClick)
                        .testTag("full_player_queue_btn")
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (showInlineQueue) HeaderGlassActive else HeaderGlassFill,
                        border = if (showInlineQueue) HeaderGlassActiveBorder else HeaderGlassBorder,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Center Status Pill / Handle -> Opens Audio Output / USB DAC Inspector
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .defaultMinSize(minHeight = 48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Audio output status: $headerBadgeLabel. Tap for USB DAC inspector."
                }
                .clickable(onClick = onOpenUsbDacDialog)
                .testTag(if (isLandscape) "full_player_made_by_anuj_logo_land" else "full_player_made_by_anuj_logo"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (isSheet && !isLandscape) {
                Box(
                    modifier = Modifier
                        .padding(bottom = 5.dp)
                        .width(38.dp)
                        .height(3.5.dp)
                        .background(handleColor, CircleShape)
                )
            }
            Surface(
                shape = CircleShape,
                color = if (isUsbBitPerfect) GoldContainer else HeaderGlassFill,
                border = if (isUsbBitPerfect) GoldBadgeBorder else HeaderGlassBorder
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (isUsbBitPerfect) GoldAccent else Color.White,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = headerBadgeLabel,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        fontFamily = ObsidianTheme.monoFont,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isUsbBitPerfect) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .background(GoldAccent, CircleShape)
                        )
                    }
                }
            }
        }

        // Right action: Tag Inspector
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(48.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Open track tag inspector"
                }
                .circularBounceClickable(onClick = handleTagInspectorClick)
                .testTag("full_player_tag_inspector")
        ) {
            Surface(
                shape = CircleShape,
                color = HeaderGlassFill,
                border = HeaderGlassBorder,
                modifier = Modifier.size(40.dp)
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun FullPlayerTrackMetadataText(
    track: DownloadedTrack,
    isPlaying: Boolean,
    isReducedMotion: Boolean,
    titleFontSize: TextUnit,
    subtitleFontSize: TextUnit,
    centered: Boolean,
    modifier: Modifier = Modifier
) {
    val isSharedTransitionActive = LocalSharedTransitionScope.current?.isTransitionActive == true
    val sharedAlignment = if (centered) Alignment.Center else Alignment.CenterStart

    AnimatedContent(
        targetState = track,
        contentKey = { it.id },
        modifier = modifier,
        transitionSpec = {
            if (isReducedMotion) {
                (fadeIn(animationSpec = MotionSpec.TweenQuick) togetherWith
                    fadeOut(animationSpec = MotionSpec.TweenQuick))
                    .using(SizeTransform(clip = false) { _, _ -> snap() })
            } else {
                (slideInVertically(
                    animationSpec = MotionSpec.SpringSmoothIntOffset,
                    initialOffsetY = { it / 4 }
                ) + fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) togetherWith
                    slideOutVertically(
                        animationSpec = MotionSpec.SpringSmoothIntOffset,
                        targetOffsetY = { -it / 5 }
                    ) + fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring))
                    .using(SizeTransform(clip = false) { _, _ -> snap() })
            }
        },
        label = if (centered) "land_track_transition" else "port_track_transition"
    ) { currentTrack ->
        val subtitleText = remember(currentTrack.artist, currentTrack.album) {
            val cleanArtist = currentTrack.artist.trim()
            val cleanAlbum = currentTrack.album.trim()
            when {
                cleanArtist.isNotEmpty() -> cleanArtist
                cleanAlbum.isNotEmpty() -> cleanAlbum
                else -> "Unknown Artist"
            }
        }
        val marqueeEnabled = isPlaying && !isReducedMotion && !isSharedTransitionActive

        Column(
            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
        ) {
            Text(
                text = currentTrack.title.ifBlank { "Untitled Track" },
                color = Color.White,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = titleFontSize,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.45).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .sharedTrackTitle(currentTrack.id, alignment = sharedAlignment)
                    .then(if (!centered) Modifier.padding(end = 8.dp) else Modifier)
                    .then(
                        if (marqueeEnabled) Modifier.basicMarquee(initialDelayMillis = 1500, repeatDelayMillis = 3000)
                        else Modifier
                    )
                    .testTag("full_player_track_title")
            )
            Spacer(modifier = Modifier.height(if (centered) 2.dp else 3.dp))
            Text(
                text = subtitleText,
                color = White66,
                fontWeight = FontWeight.Normal,
                fontSize = subtitleFontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .sharedTrackArtist(currentTrack.id, alignment = sharedAlignment)
                    .then(if (!centered) Modifier.padding(end = 8.dp) else Modifier)
                    .then(
                        if (marqueeEnabled) Modifier.basicMarquee(initialDelayMillis = 1700, repeatDelayMillis = 3200)
                        else Modifier
                    )
                    .testTag("full_player_track_artist")
            )
        }
    }
}

@Composable
internal fun FullPlayerAudioSpecPill(
    track: DownloadedTrack,
    usbHardwareStatus: UsbDacHardwareStatus,
    btAudioInfo: BluetoothAudioInfo,
    dynamicPrimaryColor: Color,
    onOpenTagInspector: (DownloadedTrack) -> Unit,
    onOpenUsbDacDialog: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val outputState = remember(
        track.sampleRate,
        usbHardwareStatus.isBitPerfect,
        usbHardwareStatus.isUsbDacConnected,
        btAudioInfo.isConnected,
        btAudioInfo.displayCodec
    ) {
        AudioOutputQualityEvaluator.evaluate(
            context = context,
            sourceSampleRateText = track.sampleRate,
            dacStatus = usbHardwareStatus
        )
    }
    val verifiedSpecLine = remember(
        track.id,
        track.sampleRate,
        track.bitrateKbps,
        track.fileSizeMb,
        track.durationSeconds,
        track.format,
        track.loudnessLufs,
        track.bpm,
        track.musicalKey
    ) {
        AudioOutputQualityEvaluator.buildVerifiedAudioSpecLine(
            sampleRate = track.sampleRate,
            bitrateKbps = track.bitrateKbps,
            fileSizeMb = track.fileSizeMb,
            durationSeconds = track.durationSeconds,
            format = track.format,
            loudnessLufs = track.loudnessLufs,
            bpm = track.bpm,
            musicalKey = track.musicalKey
        )
    }

    val isDirectBitPerfect = usbHardwareStatus.isBitPerfect
    val isNativeMatch = !isDirectBitPerfect && outputState.outputStatusLabel == "NATIVE RATE"
    val outputBadgeLabel = when {
        btAudioInfo.isConnected -> btAudioInfo.displayCodec ?: "BT AUDIO"
        isDirectBitPerfect -> "DIRECT BIT-PERFECT"
        outputState.isUsbDac -> "USB AUDIO"
        isNativeMatch -> "NATIVE"
        outputState.outputStatusLabel == "SRC RESAMPLED" -> "SRC"
        else -> outputState.outputStatusLabel
    }
    val showUsbChip = isDirectBitPerfect || outputState.isUsbDac || usbHardwareStatus.isUsbDacConnected
    val qualityTier = remember(track.format, track.sampleRate, track.bitDepth, track.bitrateKbps) {
        TrackQualityClassifier.classify(track)
    }
    // Tracks without stored format metadata fall back to the live output route label.
    val qualityLabel = if (track.format.isNotBlank()) qualityTier.label else outputBadgeLabel
    val displaySpecLine = remember(verifiedSpecLine, qualityTier) {
        when {
            verifiedSpecLine.isEmpty() -> if (qualityTier.isLossless) qualityTier.label.uppercase() else ""
            qualityTier.isLossless -> "${qualityTier.label.uppercase()} • $verifiedSpecLine"
            else -> verifiedSpecLine
        }
    }
    val accessibilitySummary = remember(outputBadgeLabel, displaySpecLine) {
        if (displaySpecLine.isNotEmpty()) {
            "Audio output $outputBadgeLabel, $displaySpecLine. Tap to open track info."
        } else {
            "Audio output $outputBadgeLabel. Tap to open track info."
        }
    }
    val handleOpenTagInspector = remember(track, onOpenTagInspector) {
        { onOpenTagInspector(track) }
    }

    val isReducedMotion = isObsidianReducedMotion()

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(if (compact) Modifier else Modifier.defaultMinSize(minHeight = 48.dp))
            .semantics(mergeDescendants = false) {
                role = Role.Button
                contentDescription = accessibilitySummary
            }
            .bounceClickable(shape = CircleShape, onClick = handleOpenTagInspector)
            .testTag("full_player_audio_spec_toggle")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showUsbChip && !compact) {
                Surface(
                    shape = CircleShape,
                    color = if (isDirectBitPerfect) {
                        GoldAccent.copy(alpha = 0.18f)
                    } else {
                        Color.White.copy(alpha = 0.12f)
                    },
                    border = if (isDirectBitPerfect) GoldBadgeBorder else null,
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Audio route $outputBadgeLabel. Tap to open audio hardware and troubleshooting."
                        }
                        .clickable(role = Role.Button, onClick = onOpenUsbDacDialog)
                        .testTag("full_player_usb_dac_pill")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = if (isDirectBitPerfect) Icons.Default.AutoAwesome else Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = if (isDirectBitPerfect) GoldAccent else Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = outputBadgeLabel,
                            color = if (isDirectBitPerfect) GoldAccent else Color.White.copy(alpha = 0.82f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .background(Color.White.copy(alpha = 0.11f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(12.dp)
                )
                AnimatedContent(
                    targetState = qualityLabel,
                    transitionSpec = {
                        if (isReducedMotion) {
                            fadeIn(animationSpec = MotionSpec.TweenQuick) togetherWith
                                fadeOut(animationSpec = MotionSpec.TweenQuick)
                        } else {
                            (fadeIn(animationSpec = MotionSpec.TweenQuick) +
                                slideInVertically(
                                    animationSpec = MotionSpec.SpringSmoothIntOffset,
                                    initialOffsetY = { it / 2 }
                                )) togetherWith
                                (fadeOut(animationSpec = MotionSpec.TweenQuick) +
                                    slideOutVertically(
                                        animationSpec = MotionSpec.SpringSmoothIntOffset,
                                        targetOffsetY = { -it / 2 }
                                    ))
                        }
                    },
                    label = "audio_spec_label"
                ) { label ->
                    Text(
                        text = label,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("full_player_audio_spec_text")
                    )
                }
            }
        }
    }
}
