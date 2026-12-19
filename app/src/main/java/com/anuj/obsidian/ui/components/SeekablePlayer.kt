package com.anuj.obsidian.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import com.anuj.obsidian.ui.components.mornye.MornyeLinearProgress

@OptIn(ExperimentalTransitionApi::class)
@Composable
fun SeekablePlayer(
    currentPositionFlow: kotlinx.coroutines.flow.StateFlow<Float> = kotlinx.coroutines.flow.MutableStateFlow(0f),
    durationSeconds: Int = 180,
    trackId: Any = "default",
    onSeek: (Float, Boolean) -> Unit = { _, _ -> }
) {
    val state = remember { SeekableTransitionState(false) }
    val scope = rememberCoroutineScope()
    val livePos by currentPositionFlow.collectAsStateWithLifecycle()
    val safeDuration = durationSeconds.coerceAtLeast(1).toFloat()
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnSeek by rememberUpdatedState(onSeek)
    var isScrubbing by remember(trackId) { mutableStateOf(false) }
    var scrubPosSec by remember(trackId) { mutableFloatStateOf(0f) }
    var postSeekHold by remember(trackId) { mutableStateOf<Float?>(null) }
    var postSeekCommitTimeMs by remember(trackId) { mutableLongStateOf(0L) }
    var postSeekGen by remember(trackId) { mutableLongStateOf(0L) }

    LaunchedEffect(trackId, postSeekGen) {
        if (postSeekHold != null) {
            kotlinx.coroutines.delay(1600L)
            postSeekHold = null
        }
    }

    LaunchedEffect(trackId, livePos, postSeekHold) {
        val target = postSeekHold
        val elapsed = System.currentTimeMillis() - postSeekCommitTimeMs
        if (target != null && elapsed >= 250L && kotlin.math.abs(livePos - target) < 0.75f) {
            postSeekHold = null
        }
    }

    val safeLive = if (livePos.isFinite() && livePos >= 0f) livePos else 0f
    val effectivePosSec = when {
        isScrubbing -> scrubPosSec
        postSeekHold != null -> postSeekHold ?: safeLive
        else -> safeLive
    }
    
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(trackId) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat()
                        val dur = latestDuration
                        if (w > 0f && offset.x.isFinite()) {
                            isScrubbing = true
                            scrubPosSec = ((offset.x / w).coerceIn(0f, 1f) * dur).coerceIn(0f, dur)
                            latestOnSeek(scrubPosSec, true)
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        val w = size.width.toFloat()
                        val dur = latestDuration
                        if (w > 0f && change.position.x.isFinite()) {
                            change.consume()
                            isScrubbing = true
                            scrubPosSec = ((change.position.x / w).coerceIn(0f, 1f) * dur).coerceIn(0f, dur)
                            latestOnSeek(scrubPosSec, true)
                        }
                    },
                    onDragEnd = {
                        val finalPos = scrubPosSec.coerceIn(0f, latestDuration)
                        postSeekCommitTimeMs = System.currentTimeMillis()
                        postSeekHold = finalPos
                        postSeekGen++
                        latestOnSeek(finalPos, false)
                        isScrubbing = false
                    },
                    onDragCancel = {
                        val finalPos = scrubPosSec.coerceIn(0f, latestDuration)
                        postSeekCommitTimeMs = System.currentTimeMillis()
                        postSeekHold = finalPos
                        postSeekGen++
                        latestOnSeek(finalPos, false)
                        isScrubbing = false
                    }
                )
            }
            .pointerInput(trackId) {
                detectVerticalDragGestures(
                    onDragStart = { },
                    onDragEnd = {
                        scope.launch { state.animateTo(state.fraction > 0.5f) }
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            val newFraction = (state.fraction - dragAmount / 1000f).coerceIn(0f, 1f)
                            state.seekTo(newFraction, true)
                        }
                    }
                )
            }
    ) {
        MornyeLinearProgress(
            progress = { (effectivePosSec / safeDuration).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
