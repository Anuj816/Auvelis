package com.anuj.obsidian.ui.components

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.util.AudioCutterEngine
import com.anuj.obsidian.util.AudioWaveformExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import com.anuj.obsidian.ui.components.mornye.MornyeCard
import com.anuj.obsidian.ui.components.mornye.MornyeFilledTonalButton
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeElevatedButton
import com.anuj.obsidian.ui.theme.MornyeTypography
import com.anuj.obsidian.ui.components.mornye.MornyeModalBottomSheet

private enum class TrimHandle {
    START,
    END
}

private val TrimmerStepShape = ObsidianShapes.Dp10
private val TrimmerPresetShape = ObsidianShapes.Dp12
private val TrimmerActionShape = ObsidianShapes.Dp14
private val TrimmerWaveformShape = ObsidianShapes.Dp20
private val TrimmerBarCornerRadius = CornerRadius(4f, 4f)
private val TRIMMER_PRESETS = listOf(
    Triple("ringtone", "Ringtone", Icons.Default.NotificationsActive),
    Triple("alarm", "Alarm", Icons.Default.Alarm),
    Triple("notification", "Notice", Icons.Default.Notifications),
    Triple("mp3", "Export WAV", Icons.Default.MusicNote)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTrimmerSheet(
    track: DownloadedTrack?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var durationMs by remember(track?.id) {
        val sec = track?.durationSeconds ?: 0
        mutableFloatStateOf((if (sec > 0) sec * 1000f else 180_000f).coerceAtLeast(2_000f))
    }
    var startPosNorm by remember(track?.id) { mutableFloatStateOf(0.15f) }
    var endPosNorm by remember(track?.id) { mutableFloatStateOf(0.45f) }
    var activeDragHandle by remember { mutableStateOf<TrimHandle?>(null) }

    var fadeInEnabled by remember { mutableStateOf(true) }
    var fadeOutEnabled by remember { mutableStateOf(true) }
    var selectedPreset by remember { mutableStateOf("ringtone") }

    var isProcessing by remember { mutableStateOf(false) }
    var processingProgress by remember { mutableFloatStateOf(0f) }

    var canWriteSettings by remember { mutableStateOf(Settings.System.canWrite(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canWriteSettings = Settings.System.canWrite(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Real waveform amplitudes loaded asynchronously
    var waveformBars by remember(track?.id) {
        mutableStateOf(FloatArray(60) { 0.35f })
    }
    LaunchedEffect(track?.id, track?.localFilePath) {
        if (track != null && track.localFilePath.isNotBlank()) {
            val extracted = AudioWaveformExtractor.extractWaveformAmplitudes(
                context = context,
                trackId = track.id,
                localFilePath = track.localFilePath,
                barCount = 60
            )
            if (extracted != null && extracted.isNotEmpty()) {
                waveformBars = extracted
            }
        }
    }

    // Preview Player State
    var isPreviewPlaying by remember { mutableStateOf(false) }
    var previewPosNorm by remember { mutableFloatStateOf(0.15f) }
    val mediaPlayer = remember { MediaPlayer() }
    val isPlayerReleased = remember { AtomicBoolean(false) }
    var isPlayerPrepared by remember { mutableStateOf(false) }

    val minGapNorm = (1000f / durationMs.coerceAtLeast(2000f)).coerceIn(0.005f, 0.25f)
    val startTimeMs = (startPosNorm * durationMs).toLong()
    val endTimeMs = (endPosNorm * durationMs).toLong().coerceAtLeast(startTimeMs + 1000L)
    val sliceDurationSec = ((endTimeMs - startTimeMs) / 1000L).coerceAtLeast(1L)

    val latestIsPreviewPlaying by rememberUpdatedState(isPreviewPlaying)
    val latestIsPlayerPrepared by rememberUpdatedState(isPlayerPrepared)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestMinGapNorm by rememberUpdatedState(minGapNorm)

    fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return buildString(6) {
            append(min)
            append(':')
            if (sec < 10L) append('0')
            append(sec)
        }
    }

    // Initialize Preview MediaPlayer in background (prefer direct content:// URI to avoid cache copies)
    LaunchedEffect(track?.id, track?.localFilePath) {
        if (track == null || isPlayerReleased.get()) return@LaunchedEffect
        isPlayerPrepared = false
        isPreviewPlaying = false
        withContext(Dispatchers.IO) {
            val sourceUri = AudioCutterEngine.resolveSourceUri(track)
            val sourceFile = if (sourceUri == null) AudioCutterEngine.resolveSourceFile(context, track) else null
            if ((sourceUri != null || (sourceFile != null && sourceFile.exists())) && !isPlayerReleased.get()) {
                try {
                    var preparedDur = 0
                    synchronized(mediaPlayer) {
                        if (isPlayerReleased.get()) return@withContext
                        mediaPlayer.reset()
                        mediaPlayer.setOnErrorListener { _, what, extra ->
                            android.util.Log.w("AudioTrimmerSheet", "MediaPlayer error what=$what extra=$extra")
                            isPreviewPlaying = false
                            isPlayerPrepared = false
                            true
                        }
                        mediaPlayer.setOnCompletionListener {
                            isPreviewPlaying = false
                        }
                        if (sourceUri != null) {
                            mediaPlayer.setDataSource(context, sourceUri)
                        } else if (sourceFile != null) {
                            mediaPlayer.setDataSource(sourceFile.absolutePath)
                        }
                        mediaPlayer.prepare()
                        preparedDur = mediaPlayer.duration
                    }
                    if (!isPlayerReleased.get()) {
                        withContext(Dispatchers.Main) {
                            if (preparedDur > 1000) {
                                durationMs = preparedDur.toFloat()
                            }
                            isPlayerPrepared = true
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    android.util.Log.e("AudioTrimmerSheet", "Preview player init failed: ${e.message}")
                }
            }
        }
    }

    // Loop / Monitor Preview Playback
    LaunchedEffect(isPreviewPlaying, startTimeMs, endTimeMs) {
        if (!isPreviewPlaying) return@LaunchedEffect
        while (isActive && isPreviewPlaying && !isPlayerReleased.get()) {
            try {
                synchronized(mediaPlayer) {
                    if (isPlayerPrepared && !isPlayerReleased.get() && mediaPlayer.isPlaying) {
                        val currentPos = mediaPlayer.currentPosition.toLong()
                        val safeDuration = durationMs.coerceAtLeast(1f)
                        previewPosNorm = (currentPos.toFloat() / safeDuration).coerceIn(0f, 1f)
                        if (currentPos >= endTimeMs || currentPos < startTimeMs - 500) {
                            mediaPlayer.seekTo(startTimeMs.toInt().coerceAtLeast(0))
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            delay(50)
        }
    }

    // Cleanup player on dispose
    DisposableEffect(Unit) {
        onDispose {
            isPlayerReleased.set(true)
            isPreviewPlaying = false
            isPlayerPrepared = false
            try {
                synchronized(mediaPlayer) {
                    runCatching { if (mediaPlayer.isPlaying) mediaPlayer.stop() }
                    runCatching { mediaPlayer.release() }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun safeSeekPreview(posMs: Int) {
        if (!latestIsPlayerPrepared || isPlayerReleased.get()) return
        try {
            synchronized(mediaPlayer) {
                if (latestIsPlayerPrepared && !isPlayerReleased.get()) {
                    mediaPlayer.seekTo(posMs.coerceAtLeast(0))
                }
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AudioTrimmerSheet.safeSeekPreview")
        }
    }

    fun togglePreviewPlay() {
        if (isPlayerReleased.get()) return
        if (!isPlayerPrepared) {
            Toast.makeText(context, "Preparing audio preview...", Toast.LENGTH_SHORT).show()
            return
        }
        haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        try {
            synchronized(mediaPlayer) {
                if (isPlayerReleased.get()) return
                if (isPreviewPlaying) {
                    mediaPlayer.pause()
                    isPreviewPlaying = false
                } else {
                    mediaPlayer.seekTo(startTimeMs.toInt())
                    mediaPlayer.start()
                    isPreviewPlaying = true
                }
            }
        } catch (e: Exception) {
            isPreviewPlaying = false
            android.util.Log.e("AudioTrimmerSheet", "Preview toggle error: ${e.message}")
        }
    }

    fun stepStartTime(deltaMs: Long) {
        val maxStart = (endTimeMs - 1000L).coerceAtLeast(0L)
        val newStartMs = (startTimeMs + deltaMs).coerceIn(0L, maxStart)
        startPosNorm = (newStartMs / durationMs).coerceIn(0f, (endPosNorm - minGapNorm).coerceAtLeast(0f))
        if (isPreviewPlaying) {
            safeSeekPreview(newStartMs.toInt())
        }
    }

    fun stepEndTime(deltaMs: Long) {
        val maxDur = durationMs.toLong().coerceAtLeast(2000L)
        val minEnd = (startTimeMs + 1000L).coerceAtMost(maxDur)
        val newEndMs = (endTimeMs + deltaMs).coerceIn(minEnd, maxDur)
        endPosNorm = (newEndMs / durationMs).coerceIn((startPosNorm + minGapNorm).coerceAtMost(1f), 1f)
    }

    MornyeModalBottomSheet(shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            
        onDismissRequest = {
            if (isPreviewPlaying && !isPlayerReleased.get()) {
                runCatching {
                    synchronized(mediaPlayer) {
                        if (!isPlayerReleased.get() && mediaPlayer.isPlaying) {
                            mediaPlayer.stop()
                        }
                    }
                }
            }
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = com.anuj.obsidian.ui.theme.LocalMornyeTokens.current.panelTint,
        scrimColor = Color.Black.copy(alpha = 0.72f),
        dragHandle = null,
        modifier = Modifier.testTag("audio_trimmer_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(20.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFFFF8800), Color(0xFFFF0055))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCut,
                            contentDescription = "Audio Trimmer",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Audio Cutter & Ringtone Maker",
                            style = MornyeTypography.rowTitle,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = track?.title ?: "Select Range to Cut",
                            style = MornyeTypography.rowSubtitle,
                            color = appColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                MornyeIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = appColors.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Waveform Canvas with locked active drag handle & live playhead
            MornyeCard(
                shape = TrimmerWaveformShape,
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .obsidianMaterialSurface(
                        shape = TrimmerWaveformShape,
                        containerColor = appColors.surfaceElevated,
                        elevated = true
                    )
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    val activeColor = appColors.primary
                    val inactiveColor = appColors.textSecondary.copy(alpha = 0.25f)
                    val handleColor = Color(0xFF00E676)
                    val playheadColor = Color(0xFFFFCC00)

                    Spacer(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 18.dp)
                            .pointerInput(track?.id) {
                                detectTapGestures { offset ->
                                    val width = size.width.toFloat().coerceAtLeast(1f)
                                    val touchX = (offset.x / width).coerceIn(0f, 1f)
                                    val dStart = abs(touchX - startPosNorm)
                                    val dEnd = abs(touchX - endPosNorm)
                                    val gap = latestMinGapNorm
                                    if (dStart <= dEnd) {
                                        startPosNorm = touchX.coerceIn(0f, (endPosNorm - gap).coerceAtLeast(0f))
                                        if (latestIsPreviewPlaying) {
                                            safeSeekPreview((startPosNorm * latestDurationMs).toInt())
                                        }
                                    } else {
                                        endPosNorm = touchX.coerceIn((startPosNorm + gap).coerceAtMost(1f), 1f)
                                    }
                                }
                            }
                            .pointerInput(track?.id) {
                                detectDragGestures(
                                    onDragStart = { startOffset ->
                                        val width = size.width.toFloat().coerceAtLeast(1f)
                                        val touchX = (startOffset.x / width).coerceIn(0f, 1f)
                                        val dStart = abs(touchX - startPosNorm)
                                        val dEnd = abs(touchX - endPosNorm)
                                        activeDragHandle = if (dStart <= dEnd) TrimHandle.START else TrimHandle.END
                                    },
                                    onDragEnd = { activeDragHandle = null },
                                    onDragCancel = { activeDragHandle = null },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val width = size.width.toFloat().coerceAtLeast(1f)
                                        val touchX = (change.position.x / width).coerceIn(0f, 1f)
                                        val gap = latestMinGapNorm
                                        when (activeDragHandle) {
                                            TrimHandle.START -> {
                                                startPosNorm = touchX.coerceIn(0f, (endPosNorm - gap).coerceAtLeast(0f))
                                                if (latestIsPreviewPlaying) {
                                                    safeSeekPreview((startPosNorm * latestDurationMs).toInt())
                                                }
                                            }
                                            TrimHandle.END -> {
                                                endPosNorm = touchX.coerceIn((startPosNorm + gap).coerceAtMost(1f), 1f)
                                            }
                                            null -> Unit
                                        }
                                    }
                                )
                            }
                            .drawWithCache {
                                val w = size.width
                                val h = size.height
                                val bars = waveformBars
                                val barsCount = bars.size.coerceAtLeast(1)
                                val barW = w / barsCount
                                val barDrawW = (barW * 0.7f).coerceAtLeast(2f)
                                val handleStrokePx = 3.dp.toPx()
                                val handleRadiusPx = 7.dp.toPx()
                                val playheadStrokePx = 2.dp.toPx()
                                val midY = h / 2f

                                onDrawBehind {
                                    for (i in 0 until barsCount) {
                                        val normPos = i.toFloat() / barsCount
                                        val barH = (h * bars[i]).coerceAtLeast(6f)
                                        val x = i * barW
                                        val isSelected = normPos in startPosNorm..endPosNorm
                                        drawRoundRect(
                                            color = if (isSelected) activeColor else inactiveColor,
                                            topLeft = Offset(x, (h - barH) / 2f),
                                            size = Size(barDrawW, barH),
                                            cornerRadius = TrimmerBarCornerRadius
                                        )
                                    }

                                    val startX = startPosNorm * w
                                    val endX = endPosNorm * w

                                    drawLine(
                                        color = handleColor,
                                        start = Offset(startX, 0f),
                                        end = Offset(startX, h),
                                        strokeWidth = handleStrokePx
                                    )
                                    drawCircle(
                                        color = handleColor,
                                        radius = handleRadiusPx,
                                        center = Offset(startX, midY)
                                    )

                                    drawLine(
                                        color = handleColor,
                                        start = Offset(endX, 0f),
                                        end = Offset(endX, h),
                                        strokeWidth = handleStrokePx
                                    )
                                    drawCircle(
                                        color = handleColor,
                                        radius = handleRadiusPx,
                                        center = Offset(endX, midY)
                                    )

                                    if (isPreviewPlaying) {
                                        val playheadX = (previewPosNorm * w).coerceIn(
                                            minOf(startX, endX),
                                            maxOf(startX, endX)
                                        )
                                        drawLine(
                                            color = playheadColor,
                                            start = Offset(playheadX, 0f),
                                            end = Offset(playheadX, h),
                                            strokeWidth = playheadStrokePx
                                        )
                                    }
                                }
                            }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Time range & Stepper Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(horizontalAlignment = Alignment.Start) {
                    Text(
                        text = "Start: ${formatTimeMs(startTimeMs)}",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = appColors.textPrimary,
                        fontSize = 12.sp
                    )
                    Row(modifier = Modifier.padding(top = 4.dp)) {
                        MornyeFilledTonalButton(
                            onClick = { stepStartTime(-1000L) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trimmer_start_minus"),
                            shape = TrimmerStepShape,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("-1s", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        MornyeFilledTonalButton(
                            onClick = { stepStartTime(1000L) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trimmer_start_plus"),
                            shape = TrimmerStepShape,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("+1s", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                MornyeElevatedButton(
                    onClick = { togglePreviewPlay() },
                    shape = TrimmerPresetShape,
                    colors = ButtonDefaults.elevatedButtonColors(
                        containerColor = if (isPreviewPlaying) Color(0xFFFF0055) else appColors.primary,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("trimmer_preview_button")
                ) {
                    Icon(
                        imageVector = if (isPreviewPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPreviewPlaying) "Pause Preview" else "Play Preview",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isPreviewPlaying) "Pause" else "Preview",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "End: ${formatTimeMs(endTimeMs)} (${sliceDurationSec}s)",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = appColors.textPrimary,
                        fontSize = 12.sp
                    )
                    Row(modifier = Modifier.padding(top = 4.dp)) {
                        MornyeFilledTonalButton(
                            onClick = { stepEndTime(-1000L) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trimmer_end_minus"),
                            shape = TrimmerStepShape,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("-1s", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        MornyeFilledTonalButton(
                            onClick = { stepEndTime(1000L) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trimmer_end_plus"),
                            shape = TrimmerStepShape,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("+1s", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Preset Selection
            Text(
                text = "Apply Output As",
                style = MornyeTypography.rowTitle,
                fontWeight = FontWeight.Bold,
                color = appColors.textPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TRIMMER_PRESETS.forEach { (id, label, icon) ->
                    val isSelected = selectedPreset == id
                    Surface(
                        shape = TrimmerPresetShape,
                        color = if (isSelected) appColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .obsidianMaterialSurface(
                                shape = TrimmerPresetShape,
                                containerColor = appColors.surfaceElevated,
                                elevated = isSelected,
                                accentTint = if (isSelected) appColors.primary else null,
                                accentBlend = if (isSelected) 0.14f else 0f,
                                borderColor = if (isSelected) appColors.primary.copy(alpha = 0.55f) else null
                            )
                            .minimumInteractiveComponentSize()
                            .clickable {
                                haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                selectedPreset = id
                            }
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = label,
                                tint = if (isSelected) appColors.primary else appColors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = label,
                                style = MornyeTypography.rowSubtitle,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) appColors.primary else appColors.textSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
            AnimatedVisibility(
                visible = selectedPreset != "mp3" && !canWriteSettings,
                enter = if (isReducedMotion) {
                    com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeIn
                } else {
                    com.anuj.obsidian.ui.animation.MotionSpec.ExpandPanelEnter
                },
                exit = if (isReducedMotion) {
                    com.anuj.obsidian.ui.animation.ObsidianMotion.Sheets.ReducedFadeOut
                } else {
                    com.anuj.obsidian.ui.animation.MotionSpec.ExpandPanelExit
                }
            ) {
                Surface(
                    shape = TrimmerPresetShape,
                    color = Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .obsidianMaterialSurface(
                            shape = TrimmerPresetShape,
                            containerColor = appColors.surfaceCard,
                            elevated = true,
                            accentTint = appColors.primary,
                            accentBlend = 0.06f
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Grant system settings access to auto-apply ${selectedPreset}.",
                                style = MornyeTypography.rowSubtitle,
                                color = appColors.textPrimary,
                                fontSize = 11.sp
                            )
                        }
                        MornyeTextButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text(
                                text = "Grant",
                                fontWeight = FontWeight.Bold,
                                color = appColors.primary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Fade-in/Fade-out controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Smooth Fade In/Out (1.5s)",
                    style = MornyeTypography.rowTitle,
                    fontWeight = FontWeight.SemiBold,
                    color = appColors.textPrimary
                )
                ObsidianSwitch(
                    checked = fadeInEnabled,
                    onCheckedChange = {
                        fadeInEnabled = it
                        fadeOutEnabled = it
                    },
                    activeColor = appColors.primary,
                    uncheckedTrackColor = appColors.surfaceBorder
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Action Save Button
            MornyeElevatedButton(
                onClick = {
                    if (track == null || isProcessing) return@MornyeElevatedButton
                    haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    if (isPreviewPlaying && !isPlayerReleased.get()) {
                        runCatching {
                            synchronized(mediaPlayer) {
                                if (!isPlayerReleased.get()) mediaPlayer.pause()
                            }
                        }
                        isPreviewPlaying = false
                    }
                    isProcessing = true
                    scope.launch {
                        val result = AudioCutterEngine.cutAndSaveAudio(
                            context = context,
                            track = track,
                            startTimeMs = startTimeMs,
                            endTimeMs = endTimeMs,
                            preset = selectedPreset,
                            fadeIn = fadeInEnabled,
                            fadeOut = fadeOutEnabled,
                            onProgress = { progress -> processingProgress = progress }
                        )
                        isProcessing = false
                        Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                        if (result.success) {
                            onDismiss()
                        }
                    }
                },
                enabled = !isProcessing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = TrimmerActionShape,
                colors = ButtonDefaults.elevatedButtonColors(
                    containerColor = appColors.primary,
                    contentColor = Color.White
                )
            ) {
                if (isProcessing) {
                    MornyeCircularProgress(
                        modifier = Modifier.size(22.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Cutting Audio (${(processingProgress * 100).toInt()}%)...",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                } else {
                    Icon(imageVector = Icons.Default.Check, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Cut & Save (${sliceDurationSec}s)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }
    }
}
