package com.anuj.obsidian.ui.screens

import com.anuj.obsidian.ui.animation.safePerform
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.AnimatedFavoriteIcon
import com.anuj.obsidian.ui.animation.AnimatedPlayPauseIcon
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.theme.obsidianOutlineBorder
import com.anuj.obsidian.ui.util.ArtworkPaletteCache
import com.anuj.obsidian.ui.util.ExtractedTrackColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Immutable
private data class DriveModePlayerSlice(
    val currentTrack: com.anuj.obsidian.data.model.DownloadedTrack?,
    val isPlaying: Boolean,
    val playbackSpeed: Float,
    val isDriveModeVisible: Boolean
)

@Composable
fun DriveModeScreen(
    viewModel: ObsidianViewModel,
    onExit: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val playerSlice by remember(viewModel) {
        viewModel.playerState
            .map { state ->
                DriveModePlayerSlice(
                    currentTrack = state.currentTrack,
                    isPlaying = state.isPlaying,
                    playbackSpeed = state.speed,
                    isDriveModeVisible = state.isDriveModeVisible
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { state ->
            DriveModePlayerSlice(
                currentTrack = state.currentTrack,
                isPlaying = state.isPlaying,
                playbackSpeed = state.speed,
                isDriveModeVisible = state.isDriveModeVisible
            )
        }
    )
    val track = playerSlice.currentTrack

    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val previousKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = previousKeepScreenOn
        }
    }

    androidx.activity.compose.BackHandler {
        onExit()
    }

    var dynamicColors by remember(appColors.primary, appColors.secondary, appColors.background) {
        mutableStateOf(
            ExtractedTrackColors(
                primary = appColors.primary,
                secondary = appColors.secondary,
                background = appColors.background
            )
        )
    }

    LaunchedEffect(track, appColors.primary, appColors.secondary) {
        if (track != null) {
            val extracted = ArtworkPaletteCache.extractColors(
                context = context,
                track = track,
                fallbackPrimary = appColors.primary,
                fallbackSecondary = appColors.secondary
            )
            dynamicColors = extracted
        }
    }

    val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
    val animatedPrimaryState = if (isReducedMotion) {
        rememberUpdatedState(dynamicColors.primary)
    } else {
        animateColorAsState(
            targetValue = dynamicColors.primary,
            animationSpec = ObsidianMotion.Player.ColorExtractTween,
            label = "primaryColor"
        )
    }
    val animatedPrimary = animatedPrimaryState.value
    val animatedBgState = if (isReducedMotion) {
        rememberUpdatedState(dynamicColors.background.copy(alpha = 0.45f))
    } else {
        animateColorAsState(
            targetValue = dynamicColors.background.copy(alpha = 0.45f),
            animationSpec = ObsidianMotion.Player.ColorExtractTween,
            label = "bgColor"
        )
    }

    val coroutineScope = rememberCoroutineScope()
    val swipeDragAnim = remember { Animatable(0f) }
    var swipeDragJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(appColors.background)
            .drawWithCache {
                var lastColor = Color.Unspecified
                var cachedBrush: Brush? = null
                onDrawBehind {
                    val curBg = animatedBgState.value
                    if (cachedBrush == null || curBg != lastColor) {
                        lastColor = curBg
                        cachedBrush = Brush.radialGradient(
                            colors = listOf(curBg, appColors.background, Color.Black),
                            radius = 1200f
                        )
                    }
                    cachedBrush?.let { drawRect(it) }
                }
            }
            .pointerInput(track?.id) {
                val velocityTracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        velocityTracker.resetTracking()
                        swipeDragJob?.cancel()
                    },
                    onDragEnd = {
                        val delta = swipeDragAnim.value
                        val velX = velocityTracker.calculateVelocity().x.coerceIn(-3000f, 3000f)
                        val skipped = if (delta > 84f || (velX > 620f && delta > 24f)) {
                            viewModel.playPrevious()
                            true
                        } else if (delta < -84f || (velX < -620f && delta < -24f)) {
                            viewModel.playNext(forceLoop = false)
                            true
                        } else false
                        swipeDragJob?.cancel()
                        swipeDragJob = coroutineScope.launch {
                            swipeDragAnim.animateTo(
                                targetValue = 0f,
                                initialVelocity = (velX * 0.25f).coerceIn(-1200f, 1200f),
                                animationSpec = if (skipped) ObsidianMotion.Gesture.CarouselSnapSpring else ObsidianMotion.Gesture.CarouselBounceSpring
                            )
                        }
                    },
                    onDragCancel = {
                        swipeDragJob?.cancel()
                        swipeDragJob = coroutineScope.launch {
                            swipeDragAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = ObsidianMotion.Gesture.CarouselBounceSpring
                            )
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        val next = (swipeDragAnim.value + dragAmount * 0.65f).coerceIn(-220f, 220f)
                        swipeDragJob?.cancel()
                        swipeDragJob = coroutineScope.launch { swipeDragAnim.snapTo(next) }
                    }
                )
            }
    ) {
        LaunchedEffect(playerSlice.isDriveModeVisible) {
            if (!playerSlice.isDriveModeVisible) {
                onExit()
            }
        }

        // Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onExit,
                modifier = Modifier
                    .size(56.dp)
                    .pressSpring(scaleDown = 0.88f, shape = CircleShape)
                    .obsidianMaterialSurface(CircleShape, elevated = true)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Exit Drive Mode",
                    tint = appColors.textPrimary,
                    modifier = Modifier.size(28.dp)
                )
            }

            Surface(
                shape = ObsidianShapes.Dp24,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = obsidianOutlineBorder(),
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = animatedPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "DRIVE MODE",
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.2.sp
                    )
                }
            }

            if (track != null) {
                IconButton(
                    onClick = { viewModel.toggleFavorite(track) },
                    modifier = Modifier
                        .size(56.dp)
                        .pressSpring(scaleDown = 0.88f, shape = CircleShape)
                        .obsidianMaterialSurface(CircleShape, elevated = true)
                ) {
                    AnimatedFavoriteIcon(
                        isFavorite = track.isFavorite,
                        activeTint = animatedPrimary,
                        inactiveTint = appColors.textPrimary,
                        size = 28.dp
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(56.dp))
            }
        }

        if (track != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp)
                    .padding(top = 80.dp, bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Track Info & Format Banner with GPU swipe feedback + smooth track morph
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            val d = swipeDragAnim.value
                            translationX = d * 0.55f
                            if (!isReducedMotion) {
                                val frac = (kotlin.math.abs(d) / 220f).coerceIn(0f, 1f)
                                scaleX = 1f - frac * 0.04f
                                scaleY = 1f - frac * 0.04f
                                alpha = 1f - frac * 0.25f
                            }
                        }
                ) {
                    AnimatedContent(
                        targetState = track,
                        contentKey = { it.id },
                        transitionSpec = {
                            if (isReducedMotion) {
                                ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut
                            } else {
                                (fadeIn(ObsidianMotion.Player.FadeEnterSpring) +
                                    scaleIn(initialScale = 0.94f, animationSpec = ObsidianMotion.Component.Smooth))
                                    .togetherWith(
                                        fadeOut(ObsidianMotion.Player.FadeExitSpring) +
                                            scaleOut(targetScale = 0.96f, animationSpec = ObsidianMotion.Micro.PressScale)
                                    )
                            }
                        },
                        label = "drive_mode_track_morph"
                    ) { curTrack ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Surface(
                                shape = ObsidianShapes.Dp8,
                                color = animatedPrimary.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "${curTrack.format} • ${curTrack.bitDepth} / ${curTrack.sampleRate}",
                                    color = animatedPrimary,
                                    fontFamily = ObsidianTheme.monoFont,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Text(
                                text = curTrack.title,
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 36.sp,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 42.sp
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Text(
                                text = curTrack.artist,
                                color = appColors.textSecondary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Progress Indicator (Interactive Scrubbing isolated in leaf composable to avoid screen-wide recomposition)
                DriveModeTimelineSection(
                    trackId = track.id,
                    durationSeconds = track.durationSeconds,
                    isPlaying = playerSlice.isPlaying,
                    playbackSpeed = playerSlice.playbackSpeed,
                    currentPositionFlow = viewModel.currentPositionSeconds,
                    accentColor = animatedPrimary,
                    textSecondaryColor = appColors.textSecondary,
                    trackColor = appColors.surfaceElevated,
                    onSeek = { sec, scrubbing -> viewModel.seekTo(sec, isScrubbing = scrubbing) }
                )

                // Main Oversized Transport Controls with tactile spring physics
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    IconButton(
                        onClick = { viewModel.playPrevious() },
                        modifier = Modifier
                            .size(88.dp)
                            .pressSpring(scaleDown = 0.88f, shape = CircleShape)
                            .obsidianMaterialSurface(CircleShape, elevated = true)
                    ) {
                        Icon(
                            Icons.Default.SkipPrevious,
                            contentDescription = "Previous",
                            tint = appColors.textPrimary,
                            modifier = Modifier.size(48.dp)
                        )
                    }

                    IconButton(
                        onClick = { viewModel.togglePlayPause() },
                        modifier = Modifier
                            .size(120.dp)
                            .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                            .clip(CircleShape)
                            .background(animatedPrimary)
                    ) {
                        AnimatedPlayPauseIcon(
                            isPlaying = playerSlice.isPlaying,
                            tint = com.anuj.obsidian.ui.theme.computeContrastOnColor(animatedPrimary),
                            size = 64.dp
                        )
                    }

                    IconButton(
                        onClick = { viewModel.playNext(forceLoop = false) },
                        modifier = Modifier
                            .size(88.dp)
                            .pressSpring(scaleDown = 0.88f, shape = CircleShape)
                            .obsidianMaterialSurface(CircleShape, elevated = true)
                    ) {
                        Icon(
                            Icons.Default.SkipNext,
                            contentDescription = "Next",
                            tint = appColors.textPrimary,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                }

                // Bottom Gesture Hint & Artist Radio Action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Swipe,
                            contentDescription = null,
                            tint = appColors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Swipe anywhere to skip",
                            color = appColors.textMuted,
                            fontSize = 13.sp
                        )
                    }

                    Surface(
                        onClick = { viewModel.startArtistRadio(track.artist, track.title) },
                        shape = ObsidianShapes.Dp16,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = obsidianOutlineBorder(),
                        tonalElevation = 2.dp,
                        modifier = Modifier.pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp16)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Radio,
                                contentDescription = null,
                                tint = animatedPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Artist Radio",
                                color = appColors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "No Track Playing",
                    color = appColors.textPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onExit,
                    colors = ButtonDefaults.buttonColors(containerColor = animatedPrimary),
                    modifier = Modifier.pressSpring(scaleDown = 0.94f)
                ) {
                    Text(
                        "Select Music in Library",
                        color = com.anuj.obsidian.ui.theme.computeContrastOnColor(animatedPrimary),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun DriveModeTimelineSection(
    trackId: Long,
    durationSeconds: Int,
    isPlaying: Boolean,
    playbackSpeed: Float,
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Float>,
    accentColor: Color,
    textSecondaryColor: Color,
    trackColor: Color,
    onSeek: (Float, Boolean) -> Unit
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val duration = durationSeconds.coerceAtLeast(1)
    val latestDuration by rememberUpdatedState(duration)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestSpeed by rememberUpdatedState(if (playbackSpeed.isFinite() && playbackSpeed > 0.1f) playbackSpeed else 1f)
    val isScrubbingDriveState = remember(trackId) { mutableStateOf(false) }
    val scrubPosDriveState = remember(trackId) { mutableFloatStateOf(0f) }
    val postSeekHoldDriveState = remember(trackId) { mutableStateOf<Float?>(null) }
    val postSeekCommitTimeMsState = remember(trackId) { mutableLongStateOf(0L) }
    val postSeekHoldGenState = remember(trackId) { mutableLongStateOf(0L) }
    val initialSafePos = remember(trackId) {
        currentPositionFlow.value.let { if (it.isFinite() && it >= 0f) it else 0f }
    }
    val livePositionSecState = remember(trackId) { mutableFloatStateOf(initialSafePos) }
    val smoothPositionSecState = remember(trackId) { mutableFloatStateOf(initialSafePos) }
    val anchorPosRef = remember(trackId) { floatArrayOf(initialSafePos, 0.65f) } // [anchorSec, elapsedSec]
    val wakeVSyncChannel = remember(trackId) {
        kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    }

    LaunchedEffect(lifecycleOwner, trackId, currentPositionFlow) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            currentPositionFlow.collect { livePos ->
                // STRICT SCRUB GATE: never let live position ticks fight the user's scrub thumb
                if (isScrubbingDriveState.value) return@collect
                val safe = if (livePos.isFinite() && livePos >= 0f) livePos else 0f
                livePositionSecState.floatValue = safe
                anchorPosRef[0] = safe
                anchorPosRef[1] = 0f
                wakeVSyncChannel.trySend(Unit)
                val target = postSeekHoldDriveState.value
                if (target != null) {
                    val elapsedSinceCommit = System.currentTimeMillis() - postSeekCommitTimeMsState.longValue
                    if (elapsedSinceCommit >= 250L && kotlin.math.abs(safe - target) < 0.75f) {
                        postSeekHoldDriveState.value = null
                    }
                }
                if (!isPlaying || kotlin.math.abs(safe - smoothPositionSecState.floatValue) > 1.25f) {
                    smoothPositionSecState.floatValue = safe
                }
            }
        }
    }

    // Choreographer VSync PLL so Drive Mode timeline advances fluidly at display refresh rate
    // (read only inside LinearProgressIndicator's draw lambda -> zero recompositions).
    val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current
    LaunchedEffect(lifecycleOwner, trackId, isPlaying, isReducedMotion) {
        if (!isPlaying || isReducedMotion) {
            smoothPositionSecState.floatValue = livePositionSecState.floatValue
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            var lastFrameNanos = 0L
            while (true) {
                if (isScrubbingDriveState.value || postSeekHoldDriveState.value != null || anchorPosRef[1] >= 0.65f) {
                    lastFrameNanos = 0L
                    wakeVSyncChannel.receive()
                    continue
                }
                androidx.compose.runtime.withFrameNanos { frameNanos ->
                    val dt = if (lastFrameNanos == 0L) 0.016f
                    else ((frameNanos - lastFrameNanos) * 1e-9f).coerceIn(0f, 0.1f)
                    lastFrameNanos = frameNanos
                    if (!isScrubbingDriveState.value && postSeekHoldDriveState.value == null && dt > 0f) {
                        val speed = latestSpeed
                        val dur = latestDuration.toFloat()
                        anchorPosRef[1] = (anchorPosRef[1] + dt).coerceAtMost(0.65f)
                        val predicted = (anchorPosRef[0] + anchorPosRef[1] * speed).coerceIn(0f, dur)
                        val current = smoothPositionSecState.floatValue
                        val err = predicted - current
                        val next = when {
                            kotlin.math.abs(err) > 1.25f -> predicted
                            err < -0.02f -> current + err * (dt * 12f).coerceIn(0.08f, 0.45f)
                            else -> current + dt * speed + err * (dt * 8f).coerceIn(0.05f, 0.35f)
                        }
                        smoothPositionSecState.floatValue = next.coerceIn(0f, dur)
                    }
                }
            }
        }
    }

    LaunchedEffect(trackId) {
        androidx.compose.runtime.snapshotFlow { postSeekHoldGenState.longValue }.collect { gen ->
            if (postSeekHoldDriveState.value != null) {
                kotlinx.coroutines.delay(1600L)
                // A newer seek during the delay owns the hold now; never clear it early.
                if (postSeekHoldGenState.longValue == gen) {
                    postSeekHoldDriveState.value = null
                    anchorPosRef[1] = 0f
                    wakeVSyncChannel.trySend(Unit)
                }
            }
        }
    }

    val effectivePosProvider: () -> Float = remember(trackId) {
        {
            val raw = livePositionSecState.floatValue
            val safeCur = if (raw.isFinite() && raw >= 0f) raw else 0f
            val hold = postSeekHoldDriveState.value
            when {
                isScrubbingDriveState.value -> scrubPosDriveState.floatValue
                hold != null -> hold
                else -> safeCur
            }
        }
    }

    val smoothPosProvider: () -> Float = remember(trackId) {
        {
            val hold = postSeekHoldDriveState.value
            when {
                isScrubbingDriveState.value -> scrubPosDriveState.floatValue
                hold != null -> hold
                else -> smoothPositionSecState.floatValue.let { if (it.isFinite() && it >= 0f) it else 0f }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("drive_mode_seekbar")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat()
                        if (w <= 0f || !w.isFinite()) return@awaitEachGesture
                        val initialFrac = if (down.position.x.isFinite()) (down.position.x / w).coerceIn(0f, 1f) else 0f
                        var dragStarted = false
                        val pointerId = down.id
                        val touchSlop = viewConfiguration.touchSlop
                        var dragXSum = 0f
                        var lastHapticFrac = initialFrac
                        var lastHapticMs = 0L

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: event.changes.firstOrNull()
                                if (change == null || !change.pressed) break
                                val dx = change.position.x - change.previousPosition.x
                                dragXSum += dx
                                if (!dragStarted && kotlin.math.abs(dragXSum) > touchSlop * 0.5f) {
                                    dragStarted = true
                                    isScrubbingDriveState.value = true
                                    haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    lastHapticMs = android.os.SystemClock.uptimeMillis()
                                }
                                if (dragStarted && change.position.x.isFinite()) {
                                    change.consume()
                                    val dur = latestDuration.toFloat()
                                    val frac = (change.position.x / w).coerceIn(0f, 1f)
                                    val target = (frac * dur).coerceIn(0f, dur)
                                    scrubPosDriveState.floatValue = target
                                    latestOnSeek(target, true)
                                    val nowMs = android.os.SystemClock.uptimeMillis()
                                    if (kotlin.math.abs(frac - lastHapticFrac) >= 0.05f && (nowMs - lastHapticMs) >= 85L) {
                                        lastHapticFrac = frac
                                        lastHapticMs = nowMs
                                        haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                            val dur = latestDuration.toFloat()
                            val finalPos = if (dragStarted) {
                                scrubPosDriveState.floatValue.coerceIn(0f, dur)
                            } else {
                                down.consume()
                                (initialFrac * dur).coerceIn(0f, dur)
                            }
                            scrubPosDriveState.floatValue = finalPos
                            livePositionSecState.floatValue = finalPos
                            smoothPositionSecState.floatValue = finalPos
                            anchorPosRef[0] = finalPos
                            anchorPosRef[1] = 0f
                            postSeekCommitTimeMsState.longValue = System.currentTimeMillis()
                            postSeekHoldDriveState.value = finalPos
                            postSeekHoldGenState.longValue++
                            latestOnSeek(finalPos, false)
                            haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        } finally {
                            isScrubbingDriveState.value = false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            DriveModeProgressIndicatorLeaf(
                duration = duration,
                isScrubbingState = isScrubbingDriveState,
                effectivePosProvider = smoothPosProvider,
                accentColor = accentColor,
                trackColor = trackColor
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            DriveModeElapsedTimeLeaf(
                trackId = trackId,
                effectivePosProvider = effectivePosProvider,
                textSecondaryColor = textSecondaryColor
            )
            Text(
                text = formatSecToTime(duration),
                color = textSecondaryColor,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun DriveModeProgressIndicatorLeaf(
    duration: Int,
    isScrubbingState: androidx.compose.runtime.State<Boolean>,
    effectivePosProvider: () -> Float,
    accentColor: Color,
    trackColor: Color
) {
    val invDuration = 1f / duration.coerceAtLeast(1).toFloat()
    LinearProgressIndicator(
        progress = { (effectivePosProvider() * invDuration).coerceIn(0f, 1f) },
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isScrubbingState.value) 14.dp else 10.dp)
            .clip(ObsidianShapes.Dp7),
        color = accentColor,
        trackColor = trackColor
    )
}

@Composable
private fun DriveModeElapsedTimeLeaf(
    trackId: Long,
    effectivePosProvider: () -> Float,
    textSecondaryColor: Color
) {
    val elapsedSec by remember(trackId) {
        derivedStateOf { effectivePosProvider().toInt().coerceAtLeast(0) }
    }
    Text(
        text = formatSecToTime(elapsedSec),
        color = textSecondaryColor,
        fontFamily = ObsidianTheme.monoFont,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium
    )
}
