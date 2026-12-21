package com.anuj.obsidian.ui.components

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.circularBounceCombinedClickable
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import kotlinx.coroutines.launch

private val CutterAccent = Color(0xFFFF8800)
private val White74 = Color.White.copy(alpha = 0.74f)
private val SkipNudgeSpring = spring<Float>(dampingRatio = 0.34f, stiffness = 320f)

@Composable
internal fun FullPlayerTransportBar(
    isPlaying: Boolean,
    loadingType: PlaybackLoadingType,
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: com.anuj.obsidian.ui.player.ShuffleMode,
    autoplayMode: AutoplayMode,
    playBtnSize: Dp,
    playIconSize: Dp,
    sideBtnSize: Dp,
    sideIconSize: Dp,
    dynamicPrimaryColor: Color,
    isLandscape: Boolean,
    onTogglePlayPause: () -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrevious: (Boolean) -> Unit,
    onSkipToPreviousCategory: () -> Unit,
    onSkipToNextCategory: () -> Unit,
    onToggleShuffle: () -> Unit,
    onOpenShuffleSheet: () -> Unit,
    onToggleRepeat: () -> Unit,
    showShuffle: Boolean = true,
    showRepeat: Boolean = true,
    skipController: ArtworkSkipController? = null,
    currentPositionSecondsProvider: (() -> Float)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val isReducedMotion = isObsidianReducedMotion()
    val resolvedSideBtn = sideBtnSize.coerceAtLeast(48.dp)
    val resolvedSideIcon = (sideIconSize + 4.dp).coerceAtLeast(30.dp)
    val latestAutoplayMode by rememberUpdatedState(autoplayMode)
    val handleToggleShuffle = remember(haptic, onToggleShuffle) {
        {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
            onToggleShuffle()
        }
    }
    val handleOpenShuffleSheet = remember(haptic, onOpenShuffleSheet) {
        {
            haptic.safePerform(HapticFeedbackType.LongPress)
            onOpenShuffleSheet()
        }
    }
    val nudgeScope = rememberCoroutineScope()
    val prevNudge = remember { Animatable(0f) }
    val nextNudge = remember { Animatable(0f) }
    // Mirrors the transport coordinator's 2s restart window so a restart tap skips the
    // artwork slide animation (the track doesn't change on restart).
    val lastRestartToStartMs = remember { longArrayOf(0L) }
    val handlePrevLongClick = remember(view, context, onSkipToPreviousCategory) {
        {
            ObsidianHapticService.onTrackTransition(isManual = true, view = view)
            onSkipToPreviousCategory()
            Toast.makeText(context, "Previous Category", Toast.LENGTH_SHORT).show()
        }
    }
    val handlePrevClick = remember(
        view,
        onPlayPrevious,
        prevNudge,
        nudgeScope,
        isReducedMotion,
        skipController,
        currentPositionSecondsProvider
    ) {
        {
            if (!isReducedMotion) {
                nudgeScope.launch {
                    prevNudge.snapTo(1f)
                    prevNudge.animateTo(0f, SkipNudgeSpring)
                }
            }
            val now = System.currentTimeMillis()
            val posMs = (currentPositionSecondsProvider?.invoke() ?: 0f) * 1000f
            val willRestart = currentPositionSecondsProvider != null &&
                posMs > 3000f &&
                now - lastRestartToStartMs[0] >= 2000L
            if (willRestart) {
                lastRestartToStartMs[0] = now
            }
            val animatedSkip = !willRestart && skipController?.skip(
                towardNext = false,
                velocityX = -2000f,
                invokeOwner = { onPlayPrevious(false) }
            ) == true
            if (!animatedSkip) {
                // The carousel plays the transition haptic when it commits an animated skip.
                ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                onPlayPrevious(false)
            }
        }
    }
    val handleNextLongClick = remember(view, context, onSkipToNextCategory) {
        {
            ObsidianHapticService.onTrackTransition(isManual = true, view = view)
            onSkipToNextCategory()
            Toast.makeText(context, "Next Category", Toast.LENGTH_SHORT).show()
        }
    }
    val handleNextClick = remember(
        view,
        onPlayNext,
        nextNudge,
        nudgeScope,
        isReducedMotion,
        skipController
    ) {
        {
            if (!isReducedMotion) {
                nudgeScope.launch {
                    nextNudge.snapTo(1f)
                    nextNudge.animateTo(0f, SkipNudgeSpring)
                }
            }
            val animatedSkip = skipController?.skip(
                towardNext = true,
                velocityX = 2000f,
                invokeOwner = { onPlayNext() }
            ) == true
            if (!animatedSkip) {
                // The carousel plays the transition haptic when it commits an animated skip.
                ObsidianHapticService.onTrackTransition(isManual = true, view = view)
                onPlayNext()
            }
        }
    }
    val handleToggleRepeat = remember(haptic, onToggleRepeat) {
        {
            haptic.safePerform(HapticFeedbackType.TextHandleMove)
            onToggleRepeat()
        }
    }
    val handleRepeatLongClick = remember(haptic, context) {
        {
            haptic.safePerform(HapticFeedbackType.LongPress)
            Toast.makeText(context, "Repeat Mode: ${latestAutoplayMode.title}", Toast.LENGTH_SHORT).show()
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (isLandscape) 8.dp else 6.dp),
        horizontalArrangement = if (isLandscape) {
            Arrangement.SpaceEvenly
        } else {
            // Apple-style tight cluster: prev / play / next grouped around the center.
            Arrangement.spacedBy(30.dp, Alignment.CenterHorizontally)
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showShuffle) {
            FullPlayerShuffleButton(
                isShuffle = isShuffle,
                shuffleMode = shuffleMode,
                smartShuffleMode = smartShuffleMode,
                dynamicPrimaryColor = dynamicPrimaryColor,
                testTag = if (isLandscape) "land_player_shuffle" else "full_player_shuffle",
                onToggleShuffle = handleToggleShuffle,
                onOpenShuffleSheet = handleOpenShuffleSheet
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(resolvedSideBtn)
                .graphicsLayer {
                    val nudge = prevNudge.value
                    if (nudge > 0.001f) {
                        val s = 1f + 0.18f * nudge
                        scaleX = s
                        scaleY = s
                        translationX = -9.dp.toPx() * nudge
                    }
                }
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Previous track"
                }
                .circularBounceCombinedClickable(
                    hapticEnabled = false,
                    onLongClick = handlePrevLongClick,
                    onClick = handlePrevClick
                )
                .testTag("full_player_previous")
        ) {
            Icon(
                imageVector = Icons.Default.SkipPrevious,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(resolvedSideIcon)
            )
        }

        FullPlayerDominantPlayButton(
            isPlaying = isPlaying,
            loadingType = loadingType,
            playBtnSize = playBtnSize,
            playIconSize = playIconSize,
            onTogglePlayPause = onTogglePlayPause
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(resolvedSideBtn)
                .graphicsLayer {
                    val nudge = nextNudge.value
                    if (nudge > 0.001f) {
                        val s = 1f + 0.18f * nudge
                        scaleX = s
                        scaleY = s
                        translationX = 9.dp.toPx() * nudge
                    }
                }
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Next track"
                }
                .circularBounceCombinedClickable(
                    hapticEnabled = false,
                    onLongClick = handleNextLongClick,
                    onClick = handleNextClick
                )
                .testTag("full_player_next")
        ) {
            Icon(
                imageVector = Icons.Default.SkipNext,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(resolvedSideIcon)
            )
        }

        if (showRepeat) {
            FullPlayerRepeatButton(
                autoplayMode = autoplayMode,
                dynamicPrimaryColor = dynamicPrimaryColor,
                testTag = if (isLandscape) "land_player_repeat" else "full_player_repeat",
                onToggleRepeat = handleToggleRepeat,
                onLongClick = handleRepeatLongClick
            )
        }
    }
}

@Composable
internal fun FullPlayerActionCapsule(
    isSheet: Boolean,
    showInlineQueue: Boolean,
    showInlineLyrics: Boolean,
    compactWidth: Boolean,
    onOpenLyrics: () -> Unit,
    onOpenDsp: () -> Unit,
    onToggleInlineQueue: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Borderless Apple-style action row: three evenly spaced icon targets, no container chrome.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (compactWidth) 4.dp else 10.dp)
            .testTag("full_player_action_capsule"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FullPlayerCapsuleIconButton(
            icon = Icons.Default.FormatQuote,
            contentDescription = if (showInlineLyrics) "Close Lyrics" else "Open Lyrics",
            testTag = "full_player_lyrics_button",
            isActive = showInlineLyrics,
            onClick = onOpenLyrics,
            modifier = Modifier.weight(1f)
        )

        FullPlayerCapsuleIconButton(
            icon = Icons.Default.Tune,
            contentDescription = "DSP / Equalizer",
            testTag = "full_player_dsp_capsule_button",
            isActive = false,
            onClick = onOpenDsp,
            modifier = Modifier.weight(1f)
        )

        FullPlayerCapsuleIconButton(
            icon = Icons.AutoMirrored.Filled.QueueMusic,
            contentDescription = if (showInlineQueue) "Close queue" else "Open playback queue",
            testTag = if (isSheet && !showInlineQueue) {
                "full_player_queue_btn"
            } else {
                "full_player_portrait_queue_btn"
            },
            isActive = showInlineQueue,
            onClick = onToggleInlineQueue,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun FullPlayerCapsuleIconButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isReducedMotion = isObsidianReducedMotion()
    val activeOrbProgress by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringSmooth,
        label = "capsule_active_orb"
    )
    val iconPopProgress by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringPop,
        label = "capsule_icon_pop"
    )
    val orbColor by animateColorAsState(
        targetValue = if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.08f),
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "capsule_orb_color"
    )
    val orbBorder by animateColorAsState(
        targetValue = if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.58f) else Color.White.copy(alpha = 0.12f),
        animationSpec = if (isReducedMotion) snap() else MotionSpec.SpringColor,
        label = "capsule_orb_border"
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = isActive
                this.contentDescription = contentDescription
            }
            .circularBounceClickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .graphicsLayer {
                    val progress = activeOrbProgress
                    // Keep the action row chrome-free at rest; the orb only fades in when active.
                    alpha = progress
                    val orbScale = 0.76f + 0.24f * progress
                    scaleX = orbScale
                    scaleY = orbScale
                }
                .clip(CircleShape)
                .background(orbColor)
                .border(BorderStroke(1.dp, orbBorder), CircleShape)
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer {
                    val iconScale = 1f + 0.08f * iconPopProgress
                    scaleX = iconScale
                    scaleY = iconScale
                }
        )
    }
}

@Composable
internal fun FullPlayerToolsStrip(
    track: DownloadedTrack,
    isLandscape: Boolean,
    showDspSheet: Boolean,
    showVisualizerSheet: Boolean,
    backgroundVisualizer: Boolean,
    visualizerMasterEnabled: Boolean,
    isVisualizerVisibleActive: Boolean,
    showCanvasSheet: Boolean,
    isCanvasEnabled: Boolean,
    showTrimmerSheet: Boolean,
    speed: Float,
    pitch: Float,
    sleepTimerMinutes: Int?,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    bookmarksCount: Int,
    dynamicPrimaryColor: Color,
    onOpenDsp: () -> Unit,
    onToggleBackgroundVisualizer: () -> Unit,
    onOpenVisualizerSheet: () -> Unit,
    onOpenImmersiveVisualizer: () -> Unit,
    onOpenCanvasSheet: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onOpenTrimmerSheet: () -> Unit,
    onCycleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenDlnaCast: () -> Unit,
    onOpenSonicDossier: () -> Unit,
    onOpenPartyLink: () -> Unit,
    onOpenMasteringStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val visSwitchOn = backgroundVisualizer && visualizerMasterEnabled && isVisualizerVisibleActive
    val isTimerActive = sleepTimerMinutes != null && (sleepTimerMinutes > 0 || sleepTimerMinutes == -1)
    val timerLabel = when {
        sleepTimerMinutes == -1 -> "END"
        sleepTimerMinutes != null && sleepTimerMinutes > 0 -> "${sleepTimerMinutes}m"
        else -> "TIMER"
    }
    val speedLabel = remember(speed, pitch) {
        if (pitch != 1.0f) "${speed}x • ${pitch}p" else "${speed}x"
    }
    val abActive = abLoopStartMs != null || abLoopEndMs != null
    val abLabel = when {
        abLoopStartMs != null && abLoopEndMs != null -> "A⇄B ON"
        abLoopStartMs != null -> "SET B"
        else -> "A-B LOOP"
    }

    val scrollState = rememberScrollState()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(modifier = Modifier.width(if (isLandscape) 2.dp else 4.dp))

        if (isLandscape) {
            FullPlayerToolPill(
                icon = Icons.Default.Tune,
                contentDescription = "DSP Equalizer",
                label = "DSP",
                accentColor = dynamicPrimaryColor,
                testTag = "full_player_dsp_button",
                isActive = showDspSheet,
                compact = true,
                onClick = onOpenDsp
            )
        }

        FullPlayerToolPill(
            icon = Icons.Default.Waves,
            contentDescription = "Toggle Visualization On or Off",
            label = if (visSwitchOn) "VIS ON" else "VIS OFF",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_vis_switch_pill",
            isActive = visSwitchOn,
            compact = isLandscape,
            onClick = onToggleBackgroundVisualizer
        )

        if (isLandscape) {
            FullPlayerToolPill(
                icon = Icons.Default.Tune,
                contentDescription = "Visualizer Presets",
                label = "VIS PRESETS",
                accentColor = dynamicPrimaryColor,
                testTag = "full_player_visualizer_button",
                isActive = showVisualizerSheet || visSwitchOn,
                compact = true,
                onClick = onOpenVisualizerSheet,
                onLongClick = onToggleBackgroundVisualizer
            )
        } else {
            FullPlayerToolPill(
                icon = Icons.Default.Tune,
                contentDescription = "Select Visualization Preset",
                label = "VIS PRESETS",
                accentColor = dynamicPrimaryColor,
                testTag = "full_player_header_visualizer_select",
                isActive = showVisualizerSheet,
                compact = false,
                onClick = onOpenVisualizerSheet
            )
        }

        FullPlayerToolPill(
            icon = Icons.Default.Fullscreen,
            contentDescription = "Open Full-Screen Visualizer",
            label = "FULL VIS",
            accentColor = dynamicPrimaryColor,
            testTag = if (isLandscape) "full_player_open_visualizer_pill" else "full_player_immersive_visualizer_btn",
            iconTint = dynamicPrimaryColor,
            compact = isLandscape,
            onClick = onOpenImmersiveVisualizer
        )

        if (isLandscape) {
            FullPlayerToolPill(
                icon = Icons.Default.FormatQuote,
                contentDescription = "Lyrics",
                label = "LYRICS",
                accentColor = dynamicPrimaryColor,
                testTag = "full_player_lyrics_button",
                compact = true,
                onClick = onOpenLyrics
            )
        }

        FullPlayerToolPill(
            icon = Icons.Default.Speed,
            contentDescription = "Playback Speed and Pitch",
            label = speedLabel,
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_speed_button",
            isActive = speed != 1.0f || pitch != 1.0f,
            compact = isLandscape,
            onClick = onOpenSpeedSheet
        )

        FullPlayerToolPill(
            icon = Icons.Default.Bedtime,
            contentDescription = "Sleep Timer",
            label = timerLabel,
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_timer_button",
            isActive = isTimerActive,
            compact = isLandscape,
            onClick = onOpenSleepTimerSheet
        )

        FullPlayerToolPill(
            icon = Icons.Default.AutoAwesome,
            contentDescription = "Dynamic Canvas",
            label = "CANVAS",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_canvas_button",
            isActive = showCanvasSheet || isCanvasEnabled,
            compact = isLandscape,
            onClick = onOpenCanvasSheet
        )

        FullPlayerToolPill(
            icon = Icons.Default.ContentCut,
            contentDescription = "Ringtone Cutter",
            label = "CUTTER",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_cutter_button",
            isActive = showTrimmerSheet,
            iconTint = CutterAccent,
            compact = isLandscape,
            onClick = onOpenTrimmerSheet
        )

        FullPlayerToolPill(
            icon = Icons.Default.RepeatOne,
            contentDescription = "A-B Section Loop",
            label = abLabel,
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_ab_loop_button",
            isActive = abActive,
            compact = isLandscape,
            onClick = onCycleAbLoop,
            onLongClick = onClearAbLoop
        )

        FullPlayerToolPill(
            icon = Icons.Default.LibraryMusic,
            contentDescription = "Track Timestamp Checkpoints",
            label = if (bookmarksCount > 0) "MARKS ($bookmarksCount)" else "MARKS",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_bookmarks_button",
            isActive = bookmarksCount > 0,
            compact = isLandscape,
            onClick = onOpenBookmarks
        )

        FullPlayerToolPill(
            icon = Icons.Default.BluetoothAudio,
            contentDescription = "DLNA / UPnP Network Cast",
            label = "DLNA CAST",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_dlna_cast_button",
            iconTint = dynamicPrimaryColor,
            compact = isLandscape,
            onClick = onOpenDlnaCast
        )

        FullPlayerToolPill(
            icon = Icons.Default.AutoAwesome,
            contentDescription = "Sonic Radio and Artist Dossier",
            label = "SONIC RADIO",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_sonic_radio_button",
            iconTint = dynamicPrimaryColor,
            compact = isLandscape,
            onClick = onOpenSonicDossier
        )

        FullPlayerToolPill(
            icon = Icons.Default.Waves,
            contentDescription = "Auvelis Party Link Wi-Fi Sync",
            label = "PARTY LINK",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_party_link_button",
            iconTint = dynamicPrimaryColor,
            compact = isLandscape,
            onClick = onOpenPartyLink
        )

        FullPlayerToolPill(
            icon = Icons.Default.GraphicEq,
            contentDescription = "True-Lossless Mastering and Neural Focus Lab",
            label = "MASTER LAB",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_mastering_lab_button",
            iconTint = dynamicPrimaryColor,
            compact = isLandscape,
            onClick = onOpenMasteringStudio
        )

        val onShareClick = remember(context, track) {
            { launchShareTrackIntent(context, track) }
        }
        FullPlayerToolPill(
            icon = Icons.Default.Share,
            contentDescription = "Share Track",
            label = "SHARE",
            accentColor = dynamicPrimaryColor,
            testTag = "full_player_share_button",
            compact = isLandscape,
            onClick = onShareClick
        )

        Spacer(modifier = Modifier.width(12.dp))
    }
}

@Composable
internal fun FullPlayerShuffleButton(
    isShuffle: Boolean,
    shuffleMode: AdvancedShuffleMode,
    smartShuffleMode: com.anuj.obsidian.ui.player.ShuffleMode,
    dynamicPrimaryColor: Color,
    testTag: String,
    onToggleShuffle: () -> Unit,
    onOpenShuffleSheet: () -> Unit
) {
    val isReducedMotion = isObsidianReducedMotion()
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val activeBgColor = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.20f) }
    val shuffleBgState = animateColorAsState(
        targetValue = if (isShuffle) activeBgColor else Color.Transparent,
        animationSpec = colorSpec,
        label = "shuffle_bg"
    )
    val shuffleTintState = animateColorAsState(
        targetValue = if (isShuffle) dynamicPrimaryColor else White74,
        animationSpec = colorSpec,
        label = "shuffle_tint"
    )
    val hasAdvancedBadge = isShuffle && (
        (shuffleMode != AdvancedShuffleMode.SHUFFLE_OFF && shuffleMode != AdvancedShuffleMode.SHUFFLE_ALL) ||
            smartShuffleMode != com.anuj.obsidian.ui.player.ShuffleMode.OFF
        )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .drawBehind { drawCircle(color = shuffleBgState.value) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = isShuffle
                contentDescription = "Shuffle: ${shuffleMode.title}"
            }
            .circularBounceCombinedClickable(
                onLongClick = onOpenShuffleSheet,
                onClick = onToggleShuffle
            )
            .testTag(testTag)
    ) {
        FullPlayerTintedIconLeaf(
            imageVector = shuffleMode.icon(),
            contentDescription = null,
            tintState = shuffleTintState
        )
        if (hasAdvancedBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 7.dp)
                    .size(4.5.dp)
                    .background(dynamicPrimaryColor, CircleShape)
            )
        }
    }
}

@Composable
internal fun FullPlayerRepeatButton(
    autoplayMode: AutoplayMode,
    dynamicPrimaryColor: Color,
    testTag: String,
    onToggleRepeat: () -> Unit,
    onLongClick: () -> Unit
) {
    val isReducedMotion = isObsidianReducedMotion()
    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
    val isRepeatActive = autoplayMode == AutoplayMode.REPEAT_ONE || autoplayMode == AutoplayMode.REPEAT_ALL
    val repeatIcon = if (autoplayMode == AutoplayMode.REPEAT_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat
    val activeBgColor = remember(dynamicPrimaryColor) { dynamicPrimaryColor.copy(alpha = 0.20f) }
    val repeatBgState = animateColorAsState(
        targetValue = if (isRepeatActive) activeBgColor else Color.Transparent,
        animationSpec = colorSpec,
        label = "repeat_bg"
    )
    val repeatTintState = animateColorAsState(
        targetValue = if (isRepeatActive) dynamicPrimaryColor else White74,
        animationSpec = colorSpec,
        label = "repeat_tint"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .drawBehind { drawCircle(color = repeatBgState.value) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = isRepeatActive
                contentDescription = "Repeat: ${autoplayMode.title}"
            }
            .circularBounceCombinedClickable(
                onLongClick = onLongClick,
                onClick = onToggleRepeat
            )
            .testTag(testTag)
    ) {
        FullPlayerTintedIconLeaf(
            imageVector = repeatIcon,
            contentDescription = null,
            tintState = repeatTintState
        )
    }
}

@Composable
private fun FullPlayerTintedIconLeaf(
    imageVector: ImageVector,
    contentDescription: String?,
    tintState: State<Color>
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tintState.value,
        modifier = Modifier.size(21.dp)
    )
}
