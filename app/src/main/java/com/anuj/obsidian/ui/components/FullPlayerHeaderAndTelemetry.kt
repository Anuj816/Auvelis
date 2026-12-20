package com.anuj.obsidian.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SizeTransform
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
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.anuj.obsidian.ui.animation.AnimatedFavoriteIcon
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.circularBounceCombinedClickable
import com.anuj.obsidian.ui.animation.inlineQueueFadeScale
import com.anuj.obsidian.ui.animation.inlineQueueSharedArtist
import com.anuj.obsidian.ui.animation.inlineQueueSharedFavorite
import com.anuj.obsidian.ui.animation.inlineQueueSharedTitle
import com.anuj.obsidian.ui.animation.sharedTrackArtist
import com.anuj.obsidian.ui.animation.sharedTrackTitle
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.AudioOutputQualityEvaluator
import com.anuj.obsidian.util.BluetoothAudioInfo

private val GoldAccent = Color(0xFFFFD700)
private val GoldAccent50 = Color(0xFFFFD700).copy(alpha = 0.50f)
private val GoldContainer = Color(0xFF2B240F)
private val White84 = Color.White.copy(alpha = 0.84f)
private val NativeAudioAccent = Color(0xFF10B981)
private val SrcAudioAccent = Color(0xFF38BDF8)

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
    val colorScheme = MaterialTheme.colorScheme
    val tonalBorder = remember(colorScheme.outlineVariant) {
        BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
    }
    val activeQueueBorder = remember(dynamicPrimaryColor) {
        BorderStroke(1.dp, dynamicPrimaryColor.copy(alpha = 0.50f))
    }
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

    val handleColor = remember(colorScheme.onSurface) { colorScheme.onSurface.copy(alpha = 0.30f) }
    val handleQueueClick = remember(isLandscape, onOpenQueue, onToggleInlineQueue) {
        { if (isLandscape) onOpenQueue() else onToggleInlineQueue() }
    }
    val handleTagInspectorClick = remember(track, onOpenTagInspector) {
        { onOpenTagInspector(track) }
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
                        color = colorScheme.surfaceContainerHigh,
                        border = tonalBorder,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = colorScheme.onSurface,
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
                        color = if (showInlineQueue) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                        border = if (showInlineQueue) activeQueueBorder else tonalBorder,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = if (showInlineQueue) dynamicPrimaryColor else colorScheme.onSurface,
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
            val badgeBorder = remember(isUsbBitPerfect, colorScheme.outlineVariant) {
                BorderStroke(
                    1.dp,
                    if (isUsbBitPerfect) GoldAccent50 else colorScheme.outlineVariant.copy(alpha = 0.55f)
                )
            }
            Surface(
                shape = CircleShape,
                color = if (isUsbBitPerfect) GoldContainer else colorScheme.surfaceContainerHigh,
                border = badgeBorder
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (isUsbBitPerfect) GoldAccent else dynamicPrimaryColor,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = headerBadgeLabel,
                        color = colorScheme.onSurface,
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
                color = colorScheme.surfaceContainerHigh,
                border = tonalBorder,
                modifier = Modifier.size(40.dp)
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = colorScheme.onSurface,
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
                    .using(SizeTransform(clip = false))
            } else {
                (slideInVertically(
                    animationSpec = MotionSpec.SpringSmoothIntOffset,
                    initialOffsetY = { it / 4 }
                ) + fadeIn(animationSpec = ObsidianMotion.PlayerFadeEnterSpring) togetherWith
                    slideOutVertically(
                        animationSpec = MotionSpec.SpringSmoothIntOffset,
                        targetOffsetY = { -it / 5 }
                    ) + fadeOut(animationSpec = ObsidianMotion.PlayerFadeExitSpring))
                    .using(SizeTransform(clip = false))
            }
        },
        label = if (centered) "land_track_transition" else "port_track_transition"
    ) { currentTrack ->
        val subtitleText = remember(currentTrack.artist, currentTrack.album) {
            val cleanArtist = currentTrack.artist.trim()
            val cleanAlbum = currentTrack.album.trim()
            when {
                cleanArtist.isNotEmpty() && cleanAlbum.isNotEmpty() -> "$cleanArtist  •  $cleanAlbum"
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
                fontWeight = FontWeight.ExtraBold,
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
                color = White84,
                fontWeight = FontWeight.Medium,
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
internal fun FullPlayerTrackActionCluster(
    track: DownloadedTrack,
    isSheet: Boolean,
    showVolumeDialog: Boolean,
    dynamicPrimaryColor: Color,
    onToggleFavorite: (DownloadedTrack) -> Unit,
    onOpenVolumeDialog: () -> Unit,
    onOpenInlineQueue: () -> Unit,
    onOpenQueueTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val tonalBorder = remember(colorScheme.outlineVariant) {
        BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
    }
    val favBgColor = remember(track.isFavorite, dynamicPrimaryColor, colorScheme.surfaceContainerHigh) {
        if (track.isFavorite) dynamicPrimaryColor.copy(alpha = 0.22f) else colorScheme.surfaceContainerHigh
    }
    val favBorder = remember(track.isFavorite, dynamicPrimaryColor, tonalBorder) {
        if (track.isFavorite) BorderStroke(1.dp, dynamicPrimaryColor.copy(alpha = 0.50f)) else tonalBorder
    }
    val onSurface88 = remember(colorScheme.onSurface) { colorScheme.onSurface.copy(alpha = 0.88f) }
    val onSurface92 = remember(colorScheme.onSurface) { colorScheme.onSurface.copy(alpha = 0.92f) }
    val dividerColor = remember(colorScheme.outlineVariant) { colorScheme.outlineVariant.copy(alpha = 0.45f) }
    val handleToggleFavorite = remember(track, onToggleFavorite) {
        { onToggleFavorite(track) }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Favorite button (48dp accessible touch target)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .inlineQueueSharedFavorite(track.id)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = if (track.isFavorite) "Remove from favorites" else "Add to favorites"
                }
                .circularBounceClickable(onClick = handleToggleFavorite)
                .testTag("full_player_favorite_button")
        ) {
            Surface(
                shape = CircleShape,
                color = favBgColor,
                border = favBorder,
                modifier = Modifier.size(42.dp)
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AnimatedFavoriteIcon(
                        isFavorite = track.isFavorite,
                        activeTint = dynamicPrimaryColor,
                        inactiveTint = onSurface88,
                        size = 20.dp
                    )
                }
            }
        }

        // Unified Volume + Queue M3 Capsule (each interactive segment >= 48dp height & width)
        Surface(
            shape = ObsidianShapes.Dp24,
            color = colorScheme.surfaceContainerHigh,
            border = tonalBorder,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .inlineQueueFadeScale()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Open volume control"
                        }
                        .clickable(onClick = onOpenVolumeDialog)
                        .testTag("full_player_volume_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = if (showVolumeDialog) dynamicPrimaryColor else onSurface88,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (isSheet) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(18.dp)
                            .background(dividerColor)
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "Open playback queue"
                            }
                            .circularBounceCombinedClickable(
                                onClick = onOpenInlineQueue,
                                onLongClick = onOpenQueueTab
                            )
                            .testTag("full_player_queue_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            tint = onSurface92,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FullPlayerAudioSpecPill(
    track: DownloadedTrack,
    usbHardwareStatus: UsbDacHardwareStatus,
    btAudioInfo: BluetoothAudioInfo,
    dynamicPrimaryColor: Color,
    onToggleTools: () -> Unit,
    onOpenUsbDacDialog: () -> Unit,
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

    val btCodec = btAudioInfo.displayCodec
    val isDirectBitPerfect = usbHardwareStatus.isBitPerfect
    val isNativeMatch = !isDirectBitPerfect && outputState.outputStatusLabel == "NATIVE RATE"
    val badgeLabel = when {
        btAudioInfo.isConnected -> btCodec ?: "BT AUDIO"
        isDirectBitPerfect -> "DIRECT BIT-PERFECT"
        outputState.isUsbDac -> "USB AUDIO"
        isNativeMatch -> "NATIVE"
        outputState.outputStatusLabel == "SRC RESAMPLED" -> "SRC"
        else -> outputState.outputStatusLabel
    }
    val badgeColor = when {
        btAudioInfo.isConnected -> dynamicPrimaryColor
        isDirectBitPerfect -> GoldAccent
        outputState.isUsbDac || isNativeMatch -> NativeAudioAccent
        else -> SrcAudioAccent
    }
    val badgeBgColor = remember(badgeColor) { badgeColor.copy(alpha = 0.18f) }

    val accessibilitySummary = remember(badgeLabel, verifiedSpecLine) {
        if (verifiedSpecLine.isNotEmpty()) {
            "Audio output $badgeLabel, $verifiedSpecLine. Tap to toggle player tools."
        } else {
            "Audio output $badgeLabel. Tap to toggle player tools."
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val tonalBorder = remember(colorScheme.outlineVariant) {
        BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
    }
    val onSurface45 = remember(colorScheme.onSurface) { colorScheme.onSurface.copy(alpha = 0.45f) }
    val onSurface90 = remember(colorScheme.onSurface) { colorScheme.onSurface.copy(alpha = 0.90f) }

    Surface(
        shape = CircleShape,
        color = colorScheme.surfaceContainerHigh,
        border = tonalBorder,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .semantics(mergeDescendants = false) {
                role = Role.Button
                contentDescription = accessibilitySummary
            }
            .bounceClickable(shape = CircleShape, onClick = onToggleTools)
            .testTag("full_player_audio_spec_toggle")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            if (btAudioInfo.isConnected) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.BluetoothAudio,
                        contentDescription = null,
                        tint = dynamicPrimaryColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = badgeLabel,
                        color = dynamicPrimaryColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = ObsidianTheme.monoFont,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else {
                Surface(
                    color = badgeBgColor,
                    shape = CircleShape,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Audio route $badgeLabel. Tap to open audio hardware and troubleshooting."
                        }
                        .clickable(role = Role.Button, onClick = onOpenUsbDacDialog)
                        .testTag("full_player_usb_dac_pill")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = if (isDirectBitPerfect) Icons.Default.AutoAwesome else Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = badgeLabel,
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = ObsidianTheme.monoFont,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (verifiedSpecLine.isNotEmpty()) {
                if (btAudioInfo.isConnected) {
                    Text(text = "•", color = onSurface45, fontSize = 11.sp)
                }
                Text(
                    text = verifiedSpecLine,
                    color = onSurface90,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = ObsidianTheme.monoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("full_player_audio_spec_text")
                )
            }
        }
    }
}
