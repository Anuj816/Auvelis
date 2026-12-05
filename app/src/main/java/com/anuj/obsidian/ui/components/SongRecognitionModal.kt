package com.anuj.obsidian.ui.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.audio.recognition.AudioFingerprintRecognizer
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongRecognitionModal(
    onDismiss: () -> Unit,
    onPlayTrack: (SearchResultItem) -> Unit,
    onDownloadTrack: (SearchResultItem) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val appColors = ObsidianTheme.colors
    val recognitionState by AudioFingerprintRecognizer.recognitionState.collectAsStateWithLifecycle()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasMicPermission = isGranted
        permissionDenied = !isGranted
        if (isGranted) {
            coroutineScope.launch {
                AudioFingerprintRecognizer.startListening(context)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (hasMicPermission) {
            AudioFingerprintRecognizer.startListening(context)
        }
        // When permission is not yet granted, display the clear on-screen rationale first
        // instead of blindly popping the system RECORD_AUDIO prompt.
    }

    DisposableEffect(Unit) {
        onDispose {
            AudioFingerprintRecognizer.stopListening()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            AudioFingerprintRecognizer.stopListening()
            onDismiss()
        },
        containerColor = appColors.surface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(appColors.textMuted.copy(alpha = 0.45f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = null,
                        tint = appColors.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "SONG RECOGNIZER",
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.1.sp
                    )
                }

                IconButton(
                    onClick = {
                        AudioFingerprintRecognizer.stopListening()
                        onDismiss()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("close_recognition_modal_btn")
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close recognizer",
                        tint = appColors.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            val isReducedMotion by remember {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
                    .map { it.isReducedMotion }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(
                initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow.value.isReducedMotion
            )
            val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
            val canAnimateRadar = recognitionState.isListening &&
                !isReducedMotion &&
                !com.anuj.obsidian.ui.animation.LocalReducedMotion.current &&
                lifecycleState.isAtLeast(Lifecycle.State.STARTED)

            // Radar Pulse Animation gated on listening state and rendered purely on RenderThread graphicsLayer
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(136.dp)
            ) {
                if (canAnimateRadar) {
                    val latestAudioLevel by androidx.compose.runtime.rememberUpdatedState(recognitionState.audioLevel)
                    val infiniteTransition = rememberInfiniteTransition(label = "radarPulse")
                    val pulseProgress = infiniteTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.Continuous.SlowSpinSpec,
                        label = "radar_progress"
                    )
                    Box(
                        modifier = Modifier
                            .size(124.dp)
                            .graphicsLayer {
                                val p = pulseProgress.value
                                val maxScale = 1.38f + (latestAudioLevel.coerceIn(0f, 1f) * 0.25f)
                                val s = 1.0f + (maxScale - 1.0f) * p
                                scaleX = s
                                scaleY = s
                                alpha = 0.55f * (1f - p)
                            }
                            .clip(CircleShape)
                            .background(appColors.secondary)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(appColors.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (recognitionState.matchedTrack != null) Icons.Default.MusicNote else Icons.Default.Mic,
                        contentDescription = "Microphone acoustic sensor",
                        tint = appColors.onPrimary,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Live 32-band FFT Spectrogram Bar Visualization
            val idleBands = remember { List(32) { 0.06f } }
            val latestBands by rememberUpdatedState(
                if (recognitionState.spectrumBands.isNotEmpty()) recognitionState.spectrumBands else idleBands
            )
            val latestIsListening by rememberUpdatedState(recognitionState.isListening)
            val barBrush = remember(appColors.secondary, appColors.primary) {
                Brush.verticalGradient(
                    colors = listOf(appColors.secondary, appColors.primary)
                )
            }
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 8.dp)
                    .testTag("recognition_fft_spectrum")
                    .drawWithCache {
                        onDrawBehind {
                            if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
                            val activeBands = latestBands
                            val count = activeBands.size
                            if (count <= 0) return@onDrawBehind
                            val slotWidth = size.width / count
                            val barWidth = (slotWidth * 0.62f).coerceAtLeast(2f)
                            val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
                            val xOffset = (slotWidth - barWidth) / 2f
                            val drawAlpha = if (latestIsListening) 0.92f else 0.3f
                            val minBarH = minOf(4f, size.height)
                            for (i in 0 until count) {
                                val raw = activeBands[i]
                                val mag = if (raw.isFinite()) raw.coerceIn(0.05f, 1f) else 0.05f
                                val barHeight = (size.height * mag).coerceIn(minBarH, size.height)
                                val x = i * slotWidth + xOffset
                                val y = size.height - barHeight
                                drawRoundRect(
                                    brush = barBrush,
                                    topLeft = Offset(x, y),
                                    size = Size(barWidth, barHeight),
                                    cornerRadius = corner,
                                    alpha = drawAlpha
                                )
                            }
                        }
                    }
            )

            Spacer(modifier = Modifier.height(14.dp))

            val displayStatus = if (!hasMicPermission) {
                if (permissionDenied) "Microphone Permission Required" else "Allow Microphone to Listen"
            } else {
                recognitionState.statusText
            }
            Text(
                text = displayStatus,
                color = if (recognitionState.hasError || permissionDenied) Color(0xFFFF6E6E) else Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            if (!hasMicPermission) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Auvelis uses your microphone only while this screen is open to sample ambient music for identification. Playback visualizers use internal audio and never require microphone access.",
                    color = Color(0xFFB0BAC5),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    colors = ButtonDefaults.buttonColors(containerColor = appColors.primary),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("grant_mic_permission_btn")
                ) {
                    Text(
                        text = if (permissionDenied) "Grant Microphone Permission" else "Allow Microphone & Listen",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (recognitionState.hasError || (!recognitionState.isListening && recognitionState.matchedTrack == null)) {
                if (recognitionState.errorMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = recognitionState.errorMessage,
                        color = Color.LightGray,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
                if (!recognitionState.isListening && !recognitionState.statusText.startsWith("Analyzing")) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = {
                            if (hasMicPermission) {
                                coroutineScope.launch {
                                    AudioFingerprintRecognizer.startListening(context)
                                }
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = appColors.primary),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("retry_recognition_btn")
                    ) {
                        Text("Listen Again", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Matched Track Result Card
            val matched = recognitionState.matchedTrack
            if (matched != null) {
                Spacer(modifier = Modifier.height(20.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .obsidianMaterialSurface(
                            shape = RoundedCornerShape(16.dp),
                            containerColor = appColors.surfaceCard,
                            borderColor = appColors.primary.copy(alpha = 0.4f),
                            elevated = true,
                            accentTint = appColors.primary,
                            accentBlend = 0.08f
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val artShape = remember { RoundedCornerShape(8.dp) }
                        AsyncImage(
                            model = remember(matched.coverUrl, context) {
                                ImageRequest.Builder(context)
                                    .data(matched.coverUrl)
                                    .memoryCacheKey("search_thumb_${matched.coverUrl}")
                                    .size(168)
                                    .allowRgb565(true)
                                    .precision(coil.size.Precision.INEXACT)
                                    .crossfade(false)
                                    .build()
                            },
                            contentDescription = "Identified track cover art",
                            modifier = Modifier
                                .size(56.dp)
                                .graphicsLayer {
                                    shape = artShape
                                    clip = true
                                }
                                .background(appColors.surfaceElevated)
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = matched.title,
                                color = appColors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${matched.artist} • ${matched.album}",
                                color = appColors.textSecondary,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = {
                                onPlayTrack(matched)
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(appColors.primary)
                                .testTag("play_recognized_track_btn")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play identified track", tint = appColors.onPrimary)
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        IconButton(
                            onClick = {
                                onDownloadTrack(matched)
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(appColors.surfaceElevated)
                                .testTag("download_recognized_track_btn")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Download identified track", tint = appColors.secondary)
                        }
                    }
                }
            }
        }
    }
}

