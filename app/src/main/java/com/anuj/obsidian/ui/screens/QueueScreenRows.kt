package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.QualityBadge
import com.anuj.obsidian.ui.player.PrefetchStatus
import com.anuj.obsidian.ui.player.PrefetchTrackState
import com.anuj.obsidian.ui.theme.ObsidianTheme

private val NowPlayingCardShape = ObsidianShapes.Dp20
private val NowPlayingArtShape = ObsidianShapes.Dp10
private val QueueRowShape = ObsidianShapes.Dp12
private val QueueArtShape = ObsidianShapes.Dp8
private val PrefetchChipShape = ObsidianShapes.Dp6
private val PrefetchBlueBg = Color(0xFF00B0FF).copy(alpha = 0.16f)
private val PrefetchBlueText = Color(0xFF40C4FF)
private val QueueRemoveRed = Color(0xFFFF5252)

@Composable
fun NowPlayingQueueCard(
    track: DownloadedTrack,
    isPlaying: Boolean,
    onPlayPauseToggle: () -> Unit,
    onCardClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val cardColor = remember(colorScheme.surfaceContainerHigh, appColors.primary) {
        lerp(colorScheme.surfaceContainerHigh.copy(alpha = 0.48f), appColors.primary, 0.14f)
    }
    val cardBorder = remember(appColors.primary) {
        BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f))
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .pressSpring(scaleDown = 0.985f, shape = NowPlayingCardShape)
            .clickable(onClick = onCardClick),
        color = cardColor,
        tonalElevation = 0.dp,
        border = cardBorder,
        shape = NowPlayingCardShape
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Album Artwork with Equalizer Overlay
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(NowPlayingArtShape)
                    .background(Color.Black.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                val allowRgb565 = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565
                val hasNowArt = remember(track.id, track.albumArtUrl, track.localFilePath) {
                    com.anuj.obsidian.ui.components.hasRealArtwork(track)
                }
                val nowMemKey = remember(track.id, track.albumArtUrl, track.localFilePath) {
                    "queue_now_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
                }
                val nowImageLoader = remember(context) { coil.Coil.imageLoader(context) }
                val nowInitiallyCached = remember(nowMemKey, nowImageLoader) {
                    nowImageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(nowMemKey)) != null
                }
                var nowArtLoaded by remember(nowMemKey) { mutableStateOf(nowInitiallyCached) }
                var nowArtFailed by remember(nowMemKey) { mutableStateOf(false) }
                if (!hasNowArt || nowArtFailed || !nowArtLoaded) {
                    com.anuj.obsidian.ui.components.TrackArtworkPlaceholder(
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 10.dp,
                        iconSize = 22.dp
                    )
                }
                if (hasNowArt && !nowArtFailed) {
                    AsyncImage(
                        model = remember(track.id, track.albumArtUrl, track.localFilePath, nowMemKey, allowRgb565) {
                            ImageRequest.Builder(context)
                                .data(track)
                                .memoryCacheKey(nowMemKey)
                                .size(192)
                                .precision(coil.size.Precision.INEXACT)
                                .allowRgb565(allowRgb565)
                                .crossfade(false)
                                .build()
                        },
                        onSuccess = {
                            nowArtLoaded = true
                            nowArtFailed = false
                        },
                        onError = {
                            nowArtFailed = true
                            nowArtLoaded = false
                        },
                        contentDescription = "Artwork",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Playing",
                            tint = appColors.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Track Details
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${track.artist} • ${track.album}",
                    color = appColors.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QualityBadge(
                        bitDepth = track.bitDepth,
                        sampleRate = track.sampleRate,
                        compact = true
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val formattedDur = remember(track.durationSeconds) { formatDuration(track.durationSeconds) }
                    Text(
                        text = formattedDur,
                        color = appColors.textSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            // Play / Pause Action Button
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(
                onClick = onPlayPauseToggle,
                modifier = Modifier
                    .size(44.dp)
                    .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                    .clip(CircleShape)
                    .background(appColors.primary.copy(alpha = 0.16f))
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = appColors.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
fun ClassicQueueTrackRow(
    track: DownloadedTrack,
    position: Int,
    isPlaying: Boolean = false,
    isHighlighted: Boolean = false,
    prefetchState: PrefetchTrackState? = null,
    onClick: () -> Unit,
    onPlayNext: () -> Unit = {},
    onAddToEnd: () -> Unit = {},
    onRemove: () -> Unit,
    dragHandleModifier: Modifier = Modifier,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    var showTrackMenu by remember { mutableStateOf(false) }
    val dragHandleTint = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.65f) }
    val positionTextColor = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.8f) }
    val actionIconTint = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.7f) }
    val formattedDuration = remember(track.durationSeconds) { formatDuration(track.durationSeconds) }

    val rowBg = if (isHighlighted) appColors.primary.copy(alpha = 0.14f) else Color.Transparent
    val rowBorder = if (isHighlighted) appColors.primary.copy(alpha = 0.30f) else Color.Transparent

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = QueueRowShape
                clip = true
            }
            .background(rowBg, QueueRowShape)
            .border(0.75.dp, rowBorder, QueueRowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Drag Handle on Left for Classic Native Reordering
        Box(
            modifier = Modifier
                .size(48.dp)
                .then(dragHandleModifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = "Drag to reorder",
                tint = if (isHighlighted) appColors.primary else dragHandleTint,
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        // Position Number or Playing Indicator
        if (isPlaying) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = "Currently Playing",
                tint = appColors.primary,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Text(
                text = "$position",
                color = if (isHighlighted) appColors.primary else positionTextColor,
                fontSize = 11.5.sp,
                fontWeight = if (isHighlighted) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.width(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // Isolated artwork leaf so Coil load callbacks never recompose the queue row
        QueueScreenRowArtworkThumbnail(
            track = track,
            artworkBgColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
        )

        Spacer(modifier = Modifier.width(12.dp))

        // Track Info
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = appColors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.artist,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (prefetchState != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    PrefetchBadgeChip(prefetchState = prefetchState)
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Duration
        Text(
            text = formattedDuration,
            color = appColors.textSecondary,
            fontSize = 11.5.sp
        )

        Spacer(modifier = Modifier.width(4.dp))

        // Row Action Menu
        Box {
            IconButton(
                onClick = { showTrackMenu = true },
                modifier = Modifier.size(width = 40.dp, height = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Track Actions",
                    tint = actionIconTint,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (showTrackMenu) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { showTrackMenu = false },
                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                ) {
                    DropdownMenuItem(
                        text = { Text("Play Now", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = appColors.primary) },
                        onClick = {
                            showTrackMenu = false
                            onClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Move to Top (Play Next)", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null, tint = appColors.primary) },
                        onClick = {
                            showTrackMenu = false
                            onPlayNext()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add to End", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.textSecondary) },
                        onClick = {
                            showTrackMenu = false
                            onAddToEnd()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove from Queue", color = QueueRemoveRed) },
                        leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, tint = QueueRemoveRed) },
                        onClick = {
                            showTrackMenu = false
                            onRemove()
                        }
                    )
                }
            }
        }

        // Quick Remove Button
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(width = 40.dp, height = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove from Queue",
                tint = actionIconTint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun UpcomingTrackRow(
    track: DownloadedTrack,
    position: Int,
    isPlaying: Boolean = false,
    isHighlighted: Boolean = false,
    prefetchState: PrefetchTrackState? = null,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToEnd: () -> Unit = {},
    dragHandleModifier: Modifier = Modifier,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    var showTrackMenu by remember { mutableStateOf(false) }
    val dragHandleTint = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.65f) }
    val positionTextColor = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.8f) }
    val playNextTint = remember(appColors.primary) { appColors.primary.copy(alpha = 0.85f) }
    val actionIconTint = remember(appColors.textSecondary) { appColors.textSecondary.copy(alpha = 0.7f) }
    val formattedDuration = remember(track.durationSeconds) { formatDuration(track.durationSeconds) }

    val rowBg = if (isHighlighted) appColors.primary.copy(alpha = 0.14f) else Color.Transparent
    val rowBorder = if (isHighlighted) appColors.primary.copy(alpha = 0.30f) else Color.Transparent

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = QueueRowShape
                clip = true
            }
            .background(rowBg, QueueRowShape)
            .border(0.75.dp, rowBorder, QueueRowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Drag Handle on Left for Native Reordering
        Box(
            modifier = Modifier
                .size(48.dp)
                .then(dragHandleModifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = "Drag to reorder",
                tint = if (isHighlighted) appColors.primary else dragHandleTint,
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        // Position Number or Playing Indicator
        if (isPlaying) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = "Currently Playing",
                tint = appColors.primary,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Text(
                text = "$position",
                color = if (isHighlighted) appColors.primary else positionTextColor,
                fontSize = 11.5.sp,
                fontWeight = if (isHighlighted) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.width(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // Isolated artwork leaf so Coil load callbacks never recompose the queue row
        QueueScreenRowArtworkThumbnail(
            track = track,
            artworkBgColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
        )

        Spacer(modifier = Modifier.width(12.dp))

        // Track Info
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = appColors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.artist,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (prefetchState != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    PrefetchBadgeChip(prefetchState = prefetchState)
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Duration
        Text(
            text = formattedDuration,
            color = appColors.textSecondary,
            fontSize = 11.5.sp
        )

        Spacer(modifier = Modifier.width(4.dp))

        // Quick "Play Next" Button
        IconButton(
            onClick = onPlayNext,
            modifier = Modifier.size(width = 40.dp, height = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = "Queue to Play Next",
                tint = playNextTint,
                modifier = Modifier.size(18.dp)
            )
        }

        // More Options Menu
        Box {
            IconButton(
                onClick = { showTrackMenu = true },
                modifier = Modifier.size(width = 40.dp, height = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Upcoming Track Actions",
                    tint = actionIconTint,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (showTrackMenu) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { showTrackMenu = false },
                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f))
                ) {
                    DropdownMenuItem(
                        text = { Text("Play Now", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = appColors.primary) },
                        onClick = {
                            showTrackMenu = false
                            onClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Play Next (Move to Queue)", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null, tint = appColors.primary) },
                        onClick = {
                            showTrackMenu = false
                            onPlayNext()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add to End of Queue", color = appColors.textPrimary) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.textSecondary) },
                        onClick = {
                            showTrackMenu = false
                            onAddToEnd()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueScreenRowArtworkThumbnail(
    track: DownloadedTrack,
    artworkBgColor: Color
) {
    val context = LocalContext.current
    val allowRgb565 = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565
    val hasRowArt = remember(track.id, track.albumArtUrl, track.localFilePath) {
        com.anuj.obsidian.ui.components.hasRealArtwork(track)
    }
    val rowMemKey = remember(track.id, track.albumArtUrl, track.localFilePath) {
        "queue_thumb_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
    }
    val rowImageLoader = remember(context) { coil.Coil.imageLoader(context) }
    val rowInitiallyCached = remember(rowMemKey, rowImageLoader) {
        rowImageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(rowMemKey)) != null
    }
    var rowArtLoaded by remember(rowMemKey) { mutableStateOf(rowInitiallyCached) }
    var rowArtFailed by remember(rowMemKey) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                shape = QueueArtShape
                clip = true
            }
            .background(artworkBgColor),
        contentAlignment = Alignment.Center
    ) {
        if (!hasRowArt || rowArtFailed || !rowArtLoaded) {
            com.anuj.obsidian.ui.components.TrackArtworkPlaceholder(
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 8.dp,
                iconSize = 18.dp
            )
        }
        if (hasRowArt && !rowArtFailed) {
            AsyncImage(
                model = remember(track.id, track.albumArtUrl, track.localFilePath, rowMemKey, allowRgb565) {
                    ImageRequest.Builder(context)
                        .data(track)
                        .memoryCacheKey(rowMemKey)
                        .size(160)
                        .precision(coil.size.Precision.INEXACT)
                        .allowRgb565(allowRgb565)
                        .crossfade(false)
                        .build()
                },
                onSuccess = {
                    rowArtLoaded = true
                    rowArtFailed = false
                },
                onError = {
                    rowArtFailed = true
                    rowArtLoaded = false
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

internal fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "0:00"
    val mins = seconds / 60
    val secs = seconds % 60
    return if (secs < 10) "$mins:0$secs" else "$mins:$secs"
}

internal fun formatQueueDuration(totalSeconds: Int): String {
    if (totalSeconds <= 0) return "0 min"
    val hours = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    return if (hours > 0) {
        "${hours}h ${mins}m"
    } else {
        "${mins}m"
    }
}

@Composable
internal fun PrefetchBadgeChip(prefetchState: PrefetchTrackState) {
    val appColors = ObsidianTheme.colors
    val (label, bgColor, textColor) = when (prefetchState.status) {
        PrefetchStatus.READY_CACHED, PrefetchStatus.READY_LOCAL -> Triple(
            "CACHED #${prefetchState.queueOrder}",
            appColors.primary.copy(alpha = 0.16f),
            appColors.primary
        )
        PrefetchStatus.PREFETCHING -> {
            val pct = (prefetchState.progress * 100).toInt().coerceIn(1, 99)
            Triple(
                "PREFETCH $pct%",
                PrefetchBlueBg,
                PrefetchBlueText
            )
        }
        PrefetchStatus.QUEUED -> Triple(
            "QUEUED #${prefetchState.queueOrder}",
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
            appColors.textSecondary
        )
        PrefetchStatus.FAILED -> return
    }

    Surface(
        color = bgColor,
        shape = PrefetchChipShape
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
internal fun QueueHeaderMetaSubtitle(
    viewModel: ObsidianViewModel,
    currentTrack: DownloadedTrack?,
    queueTracks: List<com.anuj.obsidian.data.model.QueueEntry>,
    upcomingTracks: List<com.anuj.obsidian.data.model.QueueEntry>,
    totalQueueDuration: Int,
    playbackSpeed: Float,
    isPlaying: Boolean,
    is24HourClock: Boolean,
    accentColor: Color
) {
    val prefetchStates by viewModel.prefetchStatusFlow.collectAsStateWithLifecycle()
    var finishClockTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(currentTrack?.id, queueTracks.size, upcomingTracks.size, playbackSpeed, isPlaying) {
        finishClockTickMs = System.currentTimeMillis()
        while (isPlaying && currentTrack != null) {
            kotlinx.coroutines.delay(15_000L)
            finishClockTickMs = System.currentTimeMillis()
        }
    }

    val estimatedFinishLabel = remember(
        currentTrack?.id,
        queueTracks.size,
        upcomingTracks.size,
        totalQueueDuration,
        playbackSpeed,
        finishClockTickMs,
        is24HourClock
    ) {
        val posMs = (viewModel.currentPositionSeconds.value * 1000f).toLong().coerceAtLeast(0L)
        val remainingMs = com.anuj.obsidian.ui.player.QueueSessionHelper.computeRemainingPlaybackMs(
            currentTrack = currentTrack,
            currentPositionMs = posMs,
            queueEntries = queueTracks,
            upcomingEntries = upcomingTracks,
            playbackSpeed = playbackSpeed
        )
        com.anuj.obsidian.ui.player.QueueSessionHelper.formatFinishClockTime(
            remainingMs = remainingMs,
            nowEpochMs = finishClockTickMs,
            is24Hour = is24HourClock
        )
    }

    val totalCount = queueTracks.size + upcomingTracks.size + (if (currentTrack != null) 1 else 0)
    val readyNextCount = remember(prefetchStates) {
        var ready = 0
        for (st in prefetchStates.values) {
            if (st.status == PrefetchStatus.READY_CACHED || st.status == PrefetchStatus.READY_LOCAL) {
                ready++
            }
        }
        ready
    }
    val targetNextCount = prefetchStates.size
    val endsSuffix = if (estimatedFinishLabel.isNotBlank()) " • ${estimatedFinishLabel.uppercase()}" else ""

    Text(
        text = if (totalCount > 0) {
            val prefetchSuffix = if (targetNextCount > 0) " • CACHE $readyNextCount/$targetNextCount" else ""
            "$totalCount TRACKS • ${formatQueueDuration(totalQueueDuration).uppercase()}$endsSuffix$prefetchSuffix"
        } else {
            "QUEUE EMPTY"
        },
        color = accentColor,
        fontFamily = ObsidianTheme.monoFont,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
