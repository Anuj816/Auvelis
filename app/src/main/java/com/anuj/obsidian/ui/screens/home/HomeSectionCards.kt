package com.anuj.obsidian.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.HomeChartSkeleton
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlin.math.roundToInt

internal val HomeGlassShape14 = ObsidianShapes.Dp14
internal val HomeGlassShape16 = ObsidianShapes.Dp16
internal val HomeGlassShape20 = ObsidianShapes.Dp20
internal val HomeGlassShape26 = ObsidianShapes.Dp26
private val SearchResultCardShape = ObsidianShapes.Dp18
private val SearchResultThumbShape = ObsidianShapes.Dp12
private val BadgeCornerShape = ObsidianShapes.Dp6
private val SmallBadgeCornerShape = ObsidianShapes.Dp4
private val ProgressCornerShape = ObsidianShapes.Dp2
private val ForYouCardShape = ObsidianShapes.Dp14
private val ForYouArtShape = ObsidianShapes.Dp8
private val CategoryCardShape = ObsidianShapes.Dp18
private val CategoryArtShape = ObsidianShapes.Dp14

private val RankSilverColor = Color(0xFFC0C0C0)
private val RankBronzeColor = Color(0xFFCD7F32)
private val StatusWarningAmber = Color(0xFFFFA726)
private val StatusWarningAmberBg = StatusWarningAmber.copy(alpha = 0.18f)
private val StatusFailedCoral = Color(0xFFFF5252)
private val ForYouMenuScrimColor = Color.Black.copy(alpha = 0.56f)

private fun formatDownloadSpeedMbPerSec(speedKbps: Float): String {
    val tenths = ((speedKbps / 1024f) * 10f).roundToInt().coerceAtLeast(0)
    return "${tenths / 10}.${tenths % 10} MB/s"
}

@Composable
fun SearchResultCard(
    item: SearchResultItem,
    rank: Int? = null,
    isDownloaded: Boolean = false,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onStartArtistRadio: (() -> Unit)? = null,
    onDownload: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null
) {
    val appColors = ObsidianTheme.colors
    val rowTintBrush = remember(item.album, item.artist, appColors.surfaceCard, appColors.primary, appColors.secondary) {
        val hash = ((item.album.hashCode() * 31) + item.artist.hashCode()) and 0x7FFFFFFF
        val ratio = (hash % 100) / 100f
        val tintColor = Color(
            red = appColors.primary.red * (1f - ratio * 0.45f) + appColors.secondary.red * (ratio * 0.45f),
            green = appColors.primary.green * (1f - ratio * 0.45f) + appColors.secondary.green * (ratio * 0.45f),
            blue = appColors.primary.blue * (1f - ratio * 0.45f) + appColors.secondary.blue * (ratio * 0.45f),
            alpha = 1f
        )
        Brush.horizontalGradient(
            colors = listOf(
                tintColor.copy(alpha = 0.10f),
                appColors.surfaceCard.copy(alpha = 0.86f),
                appColors.surfaceCard.copy(alpha = 0.92f)
            )
        )
    }
    val cardBorder = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.56f) }
    val actionChipBg = remember(appColors.surfaceElevated) { appColors.surfaceElevated }
    val actionChipBorder = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.45f) }
    val downloadedChipBg = remember(appColors.secondary) { appColors.secondary.copy(alpha = 0.20f) }
    val subtitleText = remember(item.artist, item.album) {
        val cleanArtist = item.artist.trim()
        val cleanAlbum = item.album.trim()
        when {
            cleanArtist.isNotEmpty() && cleanAlbum.isNotEmpty() && !cleanAlbum.equals("Unknown Album", ignoreCase = true) ->
                "$cleanArtist • $cleanAlbum"
            cleanArtist.isNotEmpty() -> cleanArtist
            cleanAlbum.isNotEmpty() -> cleanAlbum
            else -> "Unknown Artist"
        }
    }
    val context = LocalContext.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = SearchResultCardShape
                clip = true
            }
            .background(rowTintBrush, SearchResultCardShape)
            .border(0.85.dp, cardBorder, SearchResultCardShape)
            .clickable(onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag("track_card_${item.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (rank != null) {
            val isTopThree = rank in 1..3
            val rankColor = when (rank) {
                1 -> appColors.secondary
                2 -> RankSilverColor
                3 -> RankBronzeColor
                else -> appColors.textMuted
            }
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(width = 24.dp, height = 24.dp)
                    .then(
                        if (isTopThree) {
                            Modifier
                                .clip(ObsidianShapes.Dp8)
                                .background(rankColor.copy(alpha = 0.16f), ObsidianShapes.Dp8)
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "$rank",
                    color = rankColor,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Box(
            modifier = Modifier
                .size(56.dp)
                .graphicsLayer {
                    shape = SearchResultThumbShape
                    clip = true
                }
                .background(appColors.surfaceElevated)
                .border(0.75.dp, actionChipBorder, SearchResultThumbShape),
            contentAlignment = Alignment.Center
        ) {
            val hasCandidateArt = hasRealArtwork(item.coverUrl) || item.title.isNotBlank()
            val memKey = remember(item.id, item.coverUrl) {
                "search_thumb_${item.id}_${item.coverUrl.hashCode()}"
            }
            val initiallyCached = remember(memKey) {
                coil.Coil.imageLoader(context).memoryCache?.get(coil.memory.MemoryCache.Key(memKey)) != null
            }
            var artFailed by remember(memKey) { mutableStateOf(false) }
            var artLoaded by remember(memKey) { mutableStateOf(initiallyCached) }
            if (!hasCandidateArt || artFailed || !artLoaded) {
                TrackArtworkPlaceholder(
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 12.dp,
                    iconSize = 22.dp
                )
            }
            if (hasCandidateArt && !artFailed) {
                AsyncImage(
                    model = remember(item.id, item.coverUrl, item.title, item.artist, memKey) {
                        ImageRequest.Builder(context)
                            .data(item)
                            .memoryCacheKey(memKey)
                            .size(192)
                            .allowRgb565(true)
                            .precision(Precision.INEXACT)
                            .crossfade(true)
                            .build()
                    },
                    onSuccess = {
                        artLoaded = true
                        artFailed = false
                    },
                    onError = {
                        artFailed = true
                        artLoaded = false
                    },
                    contentDescription = "Cover",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.35f)
                            )
                        ),
                        SearchResultThumbShape
                    )
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(appColors.primary, CircleShape)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play Now",
                        tint = appColors.onPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = item.title,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitleText,
                color = appColors.textSecondary,
                fontSize = 12.5.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            val showMetadataOnlyBadge = item.isMetadataOnly && !item.hasValidStreamUrl() && !isDownloaded
            if (showMetadataOnlyBadge || isDownloaded) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (showMetadataOnlyBadge) {
                        Box(
                            modifier = Modifier
                                .clip(BadgeCornerShape)
                                .background(StatusWarningAmberBg, BadgeCornerShape)
                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                .testTag("metadata_only_badge_${item.id}")
                        ) {
                            Text(
                                text = "Metadata only",
                                color = StatusWarningAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (isDownloaded) {
                        if (showMetadataOnlyBadge) {
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Box(
                            modifier = Modifier
                                .clip(BadgeCornerShape)
                                .background(downloadedChipBg, BadgeCornerShape)
                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                        ) {
                            Text(
                                text = "Downloaded",
                                color = appColors.secondary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((-6).dp)
        ) {
            if (onAddToQueue != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAddToQueue)
                        .testTag("queue_track_${item.id}"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(actionChipBg, CircleShape)
                            .border(0.75.dp, actionChipBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Add to Queue",
                            tint = appColors.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (onStartArtistRadio != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onStartArtistRadio)
                        .testTag("radio_track_${item.id}"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(actionChipBg, CircleShape)
                            .border(0.75.dp, actionChipBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radio,
                            contentDescription = "Artist Radio",
                            tint = appColors.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onPlay)
                    .testTag("play_track_${item.id}"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(appColors.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play Now",
                        tint = appColors.onPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDownload)
                    .testTag("download_track_${item.id}"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (isDownloaded) downloadedChipBg else actionChipBg, CircleShape)
                        .border(0.75.dp, if (isDownloaded) appColors.secondary.copy(alpha = 0.45f) else actionChipBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDownloaded) Icons.Default.CheckCircle else Icons.Default.Download,
                        contentDescription = if (isDownloaded) "Downloaded FLAC (Play)" else "Download FLAC",
                        tint = if (isDownloaded) appColors.secondary else appColors.textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (onAddToPlaylist != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAddToPlaylist)
                        .testTag("add_to_playlist_track_${item.id}"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(actionChipBg, CircleShape)
                            .border(0.75.dp, actionChipBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = "Add to Playlist",
                            tint = appColors.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DownloadTaskCard(
    task: DownloadTask,
    onCancel: () -> Unit,
    onRetryTag: ((Long) -> Unit)? = null,
    onRetryFailed: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val isDone = task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.COMPLETED_WITHOUT_TAGS
    val isTagged = task.status == DownloadStatus.COMPLETED
    val isWithoutTags = task.status == DownloadStatus.COMPLETED_WITHOUT_TAGS

    Surface(
        shape = HomeGlassShape14,
        color = Color.Transparent,
        modifier = modifier
            .fillMaxWidth()
            .obsidianMaterialSurface(
                shape = HomeGlassShape14,
                containerColor = appColors.surfaceCard,
                accentTint = if (isWithoutTags) StatusWarningAmber else null,
                accentBlend = if (isWithoutTags) 0.14f else 0f
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasRealArtwork(task.albumArtUrl)) {
                        val context = LocalContext.current
                        AsyncImage(
                            model = remember(task.albumArtUrl) {
                                ImageRequest.Builder(context)
                                    .data(task.albumArtUrl)
                                    .memoryCacheKey("task_thumb_${task.albumArtUrl}")
                                    .size(160)
                                    .allowRgb565(true)
                                    .precision(Precision.INEXACT)
                                    .crossfade(false)
                                    .build()
                            },
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(BadgeCornerShape)
                        )
                    } else {
                        TrackArtworkPlaceholder(
                            modifier = Modifier.size(40.dp),
                            cornerRadius = 6.dp,
                            iconSize = 16.dp
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))

                    Column {
                        Text(
                            text = task.title,
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${task.artist} • ${task.quality}",
                            color = appColors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (isTagged) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Done (Tagged)",
                        tint = appColors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                } else if (isWithoutTags) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Saved Without Tags",
                        tint = StatusWarningAmber,
                        modifier = Modifier.size(22.dp)
                    )
                } else {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel",
                            tint = appColors.textMuted,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val isReducedMotion = isObsidianReducedMotion()
            val isNodeConnecting = task.status == DownloadStatus.QUEUED ||
                task.status == DownloadStatus.FETCHING_METADATA ||
                task.status == DownloadStatus.CONNECTING_PROVIDER
            val isNodeSyncActive = !isDone &&
                task.status != DownloadStatus.FAILED &&
                task.status != DownloadStatus.CANCELLED
            val clampedProgress = when {
                isDone -> 1f
                isNodeConnecting && task.progress <= 0.02f -> when (task.status) {
                    DownloadStatus.CONNECTING_PROVIDER -> 0.16f
                    DownloadStatus.FETCHING_METADATA -> 0.10f
                    else -> 0.05f
                }
                else -> task.progress.coerceIn(0f, 1f)
            }
            val smoothDownloadProgressState = if (isReducedMotion) {
                rememberUpdatedState(clampedProgress)
            } else {
                animateFloatAsState(
                    targetValue = clampedProgress,
                    animationSpec = MotionSpec.SpringProgress,
                    label = "download_progress_${task.taskId}"
                )
            }
            val progressBarColor = when {
                isTagged -> appColors.primary
                isWithoutTags -> StatusWarningAmber
                task.status == DownloadStatus.FAILED -> StatusFailedCoral
                else -> appColors.secondary
            }
            LinearProgressIndicator(
                progress = { smoothDownloadProgressState.value },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(ProgressCornerShape)
                    .decentralizedNodePulseOverlay(
                        isPulsing = isNodeSyncActive && !isReducedMotion,
                        pulseColor = progressBarColor,
                        progressProvider = { smoothDownloadProgressState.value }
                    ),
                color = progressBarColor,
                trackColor = appColors.surfaceBorder
            )

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val statusText = when (task.status) {
                    DownloadStatus.QUEUED -> "Queued..."
                    DownloadStatus.FETCHING_METADATA -> "Resolving Album Art & Lyrics..."
                    DownloadStatus.CONNECTING_PROVIDER -> "Connecting to lossless stream..."
                    DownloadStatus.DOWNLOADING_STREAM -> "Downloading FLAC (${(task.progress * 100).toInt()}%)"
                    DownloadStatus.EMBEDDING_TAGS -> "Embedding artwork & lyrics..."
                    DownloadStatus.COMPLETED -> "Saved to Music/Auvelis/ (Tagged)"
                    DownloadStatus.COMPLETED_WITHOUT_TAGS -> task.errorMessage ?: "Audio saved, but metadata/artwork embedding failed"
                    DownloadStatus.FAILED -> task.errorMessage ?: "Download failed"
                    DownloadStatus.CANCELLED -> "Cancelled"
                }

                val statusColor = when {
                    task.status == DownloadStatus.COMPLETED -> appColors.primary
                    task.status == DownloadStatus.COMPLETED_WITHOUT_TAGS -> StatusWarningAmber
                    task.status == DownloadStatus.FAILED -> StatusFailedCoral
                    task.status == DownloadStatus.EMBEDDING_TAGS -> appColors.secondary
                    else -> appColors.textSecondary
                }

                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = statusText,
                        color = statusColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = if (isWithoutTags || task.status == DownloadStatus.FAILED) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isWithoutTags && onRetryTag != null) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(BadgeCornerShape)
                                .clickable { onRetryTag(task.taskId) }
                                .testTag("retry_tag_${task.taskId}")
                        ) {
                            Surface(
                                shape = SmallBadgeCornerShape,
                                color = StatusWarningAmberBg
                            ) {
                                Text(
                                    text = "Retry Tag",
                                    color = StatusWarningAmber,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    } else if (task.status == DownloadStatus.FAILED && onRetryFailed != null) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(BadgeCornerShape)
                                .clickable { onRetryFailed(task.taskId) }
                                .testTag("retry_download_${task.taskId}")
                        ) {
                            Surface(
                                shape = SmallBadgeCornerShape,
                                color = appColors.secondary.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = "Retry",
                                    color = appColors.secondary,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                if (!isDone && task.speedKbps > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = formatDownloadSpeedMbPerSec(task.speedKbps),
                        color = appColors.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
fun ForYouSubsectionRow(
    title: String,
    subtitle: String,
    tracks: List<DownloadedTrack>,
    emptyText: String,
    appColors: AppThemePalette,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    actionTestTag: String? = null,
    onStartRadio: ((DownloadedTrack) -> Unit)? = null,
    onNotInterested: ((DownloadedTrack) -> Unit)? = null,
    onTrackClick: (DownloadedTrack, List<DownloadedTrack>) -> Unit
) {
    val perfBudget = DevicePerformanceManager.currentBudget
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    letterSpacing = (-0.3).sp
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        letterSpacing = (-0.1).sp
                    )
                }
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Row(
                    modifier = Modifier.padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(
                        onClick = onActionClick,
                        modifier = if (!actionTestTag.isNullOrBlank()) {
                            Modifier.testTag(actionTestTag)
                        } else {
                            Modifier
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = actionLabel,
                                tint = appColors.onPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = actionLabel,
                                color = appColors.onPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (tracks.isEmpty()) {
            Surface(
                shape = SearchResultThumbShape,
                color = appColors.surfaceCard,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = emptyText,
                        color = appColors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else {
            val context = LocalContext.current
            val forYouKeys = remember(tracks) {
                buildUniqueHomeLazyKeys(tracks) { tr ->
                    if (tr.id > 0L) "fy_${tr.id}"
                    else "fy_p_${tr.localFilePath.ifBlank { "${tr.title}_${tr.artist}" }}"
                }
            }
            @OptIn(ExperimentalFoundationApi::class)
            val rowPrefetch = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
            @OptIn(ExperimentalFoundationApi::class)
            val rowState = rememberLazyListState(prefetchStrategy = rowPrefetch)
            LaunchedEffect(rowState) {
                snapshotFlow { rowState.isScrollInProgress }
                    .distinctUntilChanged()
                    .collect { scrolling -> DevicePerformanceManager.setListScrolling(scrolling) }
            }
            DisposableEffect(Unit) {
                onDispose { DevicePerformanceManager.setListScrolling(false) }
            }
            val cardBorderColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
            val artBorderColor = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.45f) }
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(
                    items = tracks,
                    key = { index, _ -> forYouKeys.getOrElse(index) { "fy_fallback_$index" } },
                    contentType = { _, _ -> "for_you_track" }
                ) { _, track ->
                    val onCardClick = remember(track, tracks, onTrackClick) {
                        { onTrackClick(track, tracks) }
                    }
                    Column(
                        modifier = Modifier
                            .width(130.dp)
                            .graphicsLayer {
                                shape = ForYouCardShape
                                clip = true
                            }
                            .background(appColors.surfaceCard, ForYouCardShape)
                            .border(0.75.dp, cardBorderColor, ForYouCardShape)
                            .clickable(onClick = onCardClick)
                            .padding(8.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(114.dp)
                                .graphicsLayer {
                                    shape = ForYouArtShape
                                    clip = true
                                }
                                .background(appColors.surfaceElevated)
                                .border(0.75.dp, artBorderColor, ForYouArtShape)
                        ) {
                            val hasForYouArt = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                hasRealArtwork(track)
                            }
                            val memKey = remember(track.id, track.albumArtUrl, track.localFilePath) {
                                "foryou_thumb_${track.id}_${track.albumArtUrl.hashCode()}_${track.localFilePath.hashCode()}"
                            }
                            val initiallyCached = remember(memKey) {
                                coil.Coil.imageLoader(context).memoryCache?.get(coil.memory.MemoryCache.Key(memKey)) != null
                            }
                            var forYouArtLoaded by remember(memKey) {
                                mutableStateOf(initiallyCached)
                            }
                            var forYouArtFailed by remember(memKey) {
                                mutableStateOf(false)
                            }
                            if (!hasForYouArt || forYouArtFailed || !forYouArtLoaded) {
                                TrackArtworkPlaceholder(modifier = Modifier.fillMaxSize())
                            }
                            if (hasForYouArt && !forYouArtFailed) {
                                AsyncImage(
                                    model = remember(track.id, track.albumArtUrl, track.localFilePath, memKey, perfBudget.allowRgb565) {
                                        ImageRequest.Builder(context)
                                            .data(track)
                                            .memoryCacheKey(memKey)
                                            .size(200)
                                            .allowRgb565(perfBudget.allowRgb565)
                                            .precision(Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    },
                                    onSuccess = {
                                        forYouArtLoaded = true
                                        forYouArtFailed = false
                                    },
                                    onError = {
                                        forYouArtFailed = true
                                        forYouArtLoaded = false
                                    },
                                    contentDescription = track.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (onStartRadio != null || onNotInterested != null) {
                                var menuExpanded by remember(track.id, track.localFilePath) {
                                    mutableStateOf(false)
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = ForYouMenuScrimColor,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable { menuExpanded = true }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.MoreVert,
                                                contentDescription = "Options for ${track.title}",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false }
                                    ) {
                                        if (onStartRadio != null) {
                                            DropdownMenuItem(
                                                text = { Text("Start Song Radio") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.Radio,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    onStartRadio(track)
                                                }
                                            )
                                        }
                                        if (onNotInterested != null) {
                                            DropdownMenuItem(
                                                text = { Text("Not interested") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.Block,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    onNotInterested(track)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = track.title,
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = track.artist,
                            color = appColors.textSecondary,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CategoryArtworkCarousel(
    title: String,
    subtitle: String,
    badgeText: String? = null,
    items: List<SearchResultItem>,
    isLoading: Boolean = false,
    appColors: AppThemePalette,
    onPlayItem: (SearchResultItem) -> Unit,
    onDownloadItem: (SearchResultItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4).sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = appColors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!badgeText.isNullOrBlank()) {
                FormatChip(
                    text = badgeText,
                    color = appColors.primary
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        val isSkeletonReducedMotion = isObsidianReducedMotion()
        AnimatedContent(
            targetState = items.isEmpty() && isLoading,
            transitionSpec = {
                if (isSkeletonReducedMotion) {
                    ObsidianMotion.Sheets.ReducedFadeIn
                        .togetherWith(ObsidianMotion.Sheets.ReducedFadeOut)
                } else {
                    (fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                        scaleIn(initialScale = 0.97f, animationSpec = MotionSpec.SpringSmooth))
                        .togetherWith(fadeOut(ObsidianMotion.PlayerFadeExitSpring))
                }
            },
            label = "carousel_skeleton_transition_$title"
        ) { showingSkeleton ->
            if (showingSkeleton) {
                HomeChartSkeleton()
            } else {
                val carouselKeys = remember(items) {
                    buildUniqueHomeLazyKeys(items) { "car_${it.provider}_${it.id}" }
                }
                @OptIn(ExperimentalFoundationApi::class)
                val carouselPrefetch = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
                @OptIn(ExperimentalFoundationApi::class)
                val carouselState = rememberLazyListState(prefetchStrategy = carouselPrefetch)
                LaunchedEffect(carouselState) {
                    snapshotFlow { carouselState.isScrollInProgress }
                        .distinctUntilChanged()
                        .collect { scrolling -> DevicePerformanceManager.setListScrolling(scrolling) }
                }
                DisposableEffect(Unit) {
                    onDispose { DevicePerformanceManager.setListScrolling(false) }
                }
                LazyRow(
                    state = carouselState,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(
                        items = items,
                        key = { index, _ -> carouselKeys.getOrElse(index) { "car_fallback_$index" } },
                        contentType = { _, _ -> "category_artwork_card" }
                    ) { _, item ->
                        val onPlay = remember(item, onPlayItem) { { onPlayItem(item) } }
                        val onDownload = remember(item, onDownloadItem) { { onDownloadItem(item) } }
                        CategoryArtworkCard(
                            item = item,
                            appColors = appColors,
                            onPlay = onPlay,
                            onDownload = onDownload
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CategoryArtworkCard(
    item: SearchResultItem,
    appColors: AppThemePalette,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .width(160.dp)
            .graphicsLayer {
                shape = CategoryCardShape
                clip = true
            }
            .background(appColors.surfaceCard, CategoryCardShape)
            .border(0.75.dp, appColors.primary.copy(alpha = 0.20f), CategoryCardShape)
            .clickable(onClick = onPlay)
            .padding(10.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .graphicsLayer {
                    shape = CategoryArtShape
                    clip = true
                }
                .background(appColors.surfaceElevated)
                .border(0.75.dp, appColors.surfaceBorder.copy(alpha = 0.45f), CategoryArtShape)
        ) {
            val hasCandidateArt = hasRealArtwork(item.coverUrl) || item.title.isNotBlank()
            val memKey = remember(item.id, item.coverUrl) {
                "carousel_thumb_${item.id}_${item.coverUrl.hashCode()}"
            }
            val initiallyCached = remember(memKey) {
                coil.Coil.imageLoader(context).memoryCache?.get(coil.memory.MemoryCache.Key(memKey)) != null
            }
            var artFailed by remember(memKey) { mutableStateOf(false) }
            var artLoaded by remember(memKey) { mutableStateOf(initiallyCached) }
            if (!hasCandidateArt || artFailed || !artLoaded) {
                TrackArtworkPlaceholder(
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 14.dp,
                    iconSize = 36.dp
                )
            }
            if (hasCandidateArt && !artFailed) {
                AsyncImage(
                    model = remember(item.id, item.coverUrl, item.title, item.artist, memKey) {
                        ImageRequest.Builder(context)
                            .data(item)
                            .memoryCacheKey(memKey)
                            .size(256)
                            .allowRgb565(true)
                            .precision(Precision.INEXACT)
                            .crossfade(false)
                            .build()
                    },
                    onSuccess = {
                        artLoaded = true
                        artFailed = false
                    },
                    onError = {
                        artFailed = true
                        artLoaded = false
                    },
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.30f)
                            )
                        ),
                        CategoryArtShape
                    )
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.BottomEnd
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(appColors.primary, CircleShape)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play",
                        tint = appColors.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = item.title,
            color = appColors.textPrimary,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )

        Text(
            text = item.artist,
            color = appColors.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}


fun <T> buildUniqueHomeLazyKeys(items: List<T>, baseKey: (T) -> String): List<String> {
    val seen = HashMap<String, Int>(items.size.coerceAtLeast(8))
    return items.map { item ->
        val base = baseKey(item)
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "${base}_dup_$count"
    }
}

