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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.DesignTokens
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
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.HomeChartSkeleton
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlin.math.roundToInt

internal val HomeGlassShape14 = ObsidianShapes.Dp14
internal val HomeGlassShape16 = ObsidianShapes.Dp16
internal val HomeGlassShape20 = ObsidianShapes.Dp20
internal val HomeGlassShape26 = ObsidianShapes.Dp26
private val SearchResultThumbShape = ObsidianShapes.Dp12
private val BadgeCornerShape = ObsidianShapes.Dp6
private val SmallBadgeCornerShape = ObsidianShapes.Dp4
private val ProgressCornerShape = ObsidianShapes.Dp2
private val ForYouArtShape = ObsidianShapes.Dp16
private val CategoryArtShape = ObsidianShapes.Dp16
private val CategoryArtScrimBrush = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f))
)

private val RankSilverColor = Color(0xFFC0C0C0)
private val RankBronzeColor = Color(0xFFCD7F32)
private val StatusWarningAmber = Color(0xFFFFA726)
private val StatusWarningAmberBg = StatusWarningAmber.copy(alpha = 0.18f)
private val StatusFailedCoral = Color(0xFFFF5252)

/**
 * Shared premium section-header label: 19sp bold display type in the primary
 * tone with tight tracking — the single title voice for Home/Discover.
 * Owners of the header set the surrounding 22dp-top / 12dp-bottom rhythm.
 */
@Composable
internal fun HomeSectionTitle(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        color = ObsidianTheme.colors.textPrimary,
        fontFamily = ObsidianTheme.displayFont,
        fontSize = 19.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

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
    val actionChipBg = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
    val actionChipBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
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
            .clip(SearchResultThumbShape)
            .pressSpring(scaleDown = 0.98f, shape = SearchResultThumbShape)
            .clickable(onClick = onPlay)
            .padding(horizontal = 8.dp, vertical = 4.dp)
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
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Box(
            modifier = Modifier
                .size(52.dp)
                .graphicsLayer {
                    shape = SearchResultThumbShape
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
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
                    iconSize = 20.dp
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
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitleText,
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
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

        var showMoreActions by remember(item.id) { mutableStateOf(false) }
        val hasMoreActions = onAddToQueue != null || onStartArtistRadio != null || onAddToPlaylist != null
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((-6).dp)
        ) {
            HomeTrackActionButton(
                onClick = onPlay,
                testTag = "play_track_${item.id}",
                contentDescription = "Play Now",
                icon = Icons.Default.PlayArrow,
                iconTint = appColors.onPrimary,
                circleColor = appColors.primary,
                iconSize = 17.dp
            )
            HomeTrackActionButton(
                onClick = onDownload,
                testTag = "download_track_${item.id}",
                contentDescription = if (isDownloaded) "Downloaded FLAC (Play)" else "Download FLAC",
                icon = if (isDownloaded) Icons.Default.CheckCircle else Icons.Default.Download,
                iconTint = if (isDownloaded) appColors.secondary else appColors.textPrimary,
                circleColor = if (isDownloaded) downloadedChipBg else actionChipBg,
                borderColor = if (isDownloaded) appColors.secondary.copy(alpha = 0.45f) else actionChipBorder
            )
            if (hasMoreActions) {
                Box {
                    HomeTrackActionButton(
                        onClick = { showMoreActions = true },
                        testTag = "more_actions_track_${item.id}",
                        contentDescription = "More Actions",
                        icon = Icons.Default.MoreVert,
                        iconTint = appColors.textPrimary,
                        circleColor = actionChipBg,
                        borderColor = actionChipBorder
                    )
                    DropdownMenu(
                        expanded = showMoreActions,
                        onDismissRequest = { showMoreActions = false },
                        // One menu surface language: same glass, radius and elevation as the
                        // library track popup and the sort menu.
                        shape = ObsidianShapes.Dp14,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            .copy(alpha = DesignTokens.Alpha.glassStrong),
                        tonalElevation = 0.dp,
                        shadowElevation = 8.dp
                    ) {
                        if (onAddToQueue != null) {
                            DropdownMenuItem(
                                text = { Text("Add to Queue", color = appColors.textPrimary) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = appColors.textPrimary) },
                                onClick = {
                                    showMoreActions = false
                                    onAddToQueue()
                                },
                                modifier = Modifier.testTag("queue_track_${item.id}")
                            )
                        }
                        if (onStartArtistRadio != null) {
                            DropdownMenuItem(
                                text = { Text("Artist Radio", color = appColors.textPrimary) },
                                leadingIcon = { Icon(Icons.Default.Radio, contentDescription = null, tint = appColors.primary) },
                                onClick = {
                                    showMoreActions = false
                                    onStartArtistRadio()
                                },
                                modifier = Modifier.testTag("radio_track_${item.id}")
                            )
                        }
                        if (onAddToPlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("Add to Playlist", color = appColors.textPrimary) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = appColors.textPrimary) },
                                onClick = {
                                    showMoreActions = false
                                    onAddToPlaylist()
                                },
                                modifier = Modifier.testTag("add_to_playlist_track_${item.id}")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTrackActionButton(
    onClick: () -> Unit,
    testTag: String,
    contentDescription: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    circleColor: Color,
    borderColor: Color? = null,
    iconSize: androidx.compose.ui.unit.Dp = 16.dp
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressSpring(scaleDown = 0.90f, shape = CircleShape)
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(circleColor, CircleShape)
                .then(if (borderColor != null) Modifier.border(0.75.dp, borderColor, CircleShape) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(iconSize)
            )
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
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        modifier = modifier
            .fillMaxWidth()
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
                            fontSize = 11.5.sp,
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
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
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
                        fontSize = 11.5.sp,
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
                                    fontSize = 10.sp,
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
                                    fontSize = 10.sp,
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
                        fontSize = 11.5.sp,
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
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                HomeSectionTitle(text = title)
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
                Box(
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .clip(CircleShape)
                        .background(appColors.primary.copy(alpha = 0.14f), CircleShape)
                        .pressSpring(scaleDown = 0.94f, shape = CircleShape)
                        .clickable(onClick = onActionClick)
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                        .then(
                            if (!actionTestTag.isNullOrBlank()) Modifier.testTag(actionTestTag)
                            else Modifier
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = actionLabel,
                            tint = appColors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = actionLabel,
                            color = appColors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        if (tracks.isEmpty()) {
            Surface(
                shape = SearchResultThumbShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                tonalElevation = 0.dp,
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
                        fontSize = 11.5.sp,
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
                    .collect { scrolling -> DevicePerformanceManager.setListScrolling(rowState, scrolling) }
            }
            DisposableEffect(Unit) {
                onDispose { DevicePerformanceManager.setListScrolling(rowState, false) }
            }
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                        // No card-level clip: it sliced the song title under the artwork's
                        // rounded edge. The artwork box clips itself instead.
                        modifier = Modifier
                            .width(144.dp)
                            .pressSpring(scaleDown = 0.96f)
                            .clickable(onClick = onCardClick),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .graphicsLayer {
                                    shape = ForYouArtShape
                                    clip = true
                                }
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                                .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ForYouArtShape)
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
                                TrackArtworkPlaceholder(
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 16.dp
                                )
                            }
                            if (hasForYouArt && !forYouArtFailed) {
                                AsyncImage(
                                    model = remember(track.id, track.albumArtUrl, track.localFilePath, memKey, perfBudget.allowRgb565) {
                                        ImageRequest.Builder(context)
                                            .data(track)
                                            .memoryCacheKey(memKey)
                                            .size(288)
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
                                        // Opaque: the album art must not show through the button.
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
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
                                        onDismissRequest = { menuExpanded = false },
                                        shape = ObsidianShapes.Dp14,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                            .copy(alpha = DesignTokens.Alpha.glassStrong),
                                        tonalElevation = 0.dp,
                                        shadowElevation = 8.dp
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
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = track.artist,
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp,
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
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 22.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                HomeSectionTitle(text = title)
                Text(
                    text = subtitle,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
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
                        .collect { scrolling -> DevicePerformanceManager.setListScrolling(carouselState, scrolling) }
                }
                DisposableEffect(Unit) {
                    onDispose { DevicePerformanceManager.setListScrolling(carouselState, false) }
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
        // No card-level clip: the artwork box clips itself, and clipping the whole column
        // cut the title text at the card's rounded edge.
        modifier = modifier
            .width(144.dp)
            .pressSpring(scaleDown = 0.96f)
            .clickable(onClick = onPlay),
        horizontalAlignment = Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    shape = CategoryArtShape
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), CategoryArtShape)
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
                    cornerRadius = 18.dp,
                    iconSize = 36.dp
                )
            }
            if (hasCandidateArt && !artFailed) {
                AsyncImage(
                    model = remember(item.id, item.coverUrl, item.title, item.artist, memKey) {
                        ImageRequest.Builder(context)
                            .data(item)
                            .memoryCacheKey(memKey)
                            .size(320)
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
                    .background(CategoryArtScrimBrush, CategoryArtShape)
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.BottomEnd
            ) {
                Box(
                    modifier = Modifier
                        .padding(8.dp)
                        .size(40.dp)
                        .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                        .clip(CircleShape)
                        .background(Color.White, CircleShape)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play",
                        tint = Color.Black,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = item.title,
            color = appColors.textPrimary,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(1.dp))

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

