package com.anuj.obsidian.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import com.anuj.obsidian.ui.components.mornye.MornyeActionPillButton
import com.anuj.obsidian.ui.components.mornye.MornyePillStyle
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.ObsidianGridFastScroller
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildAlphabeticalSections
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.formatFixed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val PLAYLIST_DATE_FORMAT = object : ThreadLocal<java.text.SimpleDateFormat>() {
    override fun initialValue(): java.text.SimpleDateFormat =
        java.text.SimpleDateFormat("MMM dd, yyyy", java.util.Locale.US)
}
internal val CategoryTrackRowShape = ObsidianShapes.Dp12
internal val CategoryDetailHeaderShape = ObsidianShapes.Dp20
private val CategoryDetailPlaylistIconShape = ObsidianShapes.Dp16
private val AlbumDetailCoverShape = ObsidianShapes.Dp14

/** One empty state for every Library grid so Albums, Artists and Genres read as one surface. */
@Composable
internal fun LibraryGridEmptyState(message: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(240.dp)
            .padding(horizontal = DesignTokens.Spacing.xxl),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            color = ObsidianTheme.colors.textSecondary,
            fontSize = DesignTokens.Type.body,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun AlbumGrid(
    albums: List<AlbumInfo>,
    onSelectAlbum: (AlbumInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    if (albums.isEmpty()) {
        LibraryGridEmptyState(message = "No albums found in library.", modifier = modifier)
    } else {
        val staticRenderFlags by remember {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
                .map { Triple(it.allowRgb565, it.isReducedMotion, it.coilMaxBitmapPx) }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.let {
                Triple(it.allowRgb565, it.isReducedMotion, it.coilMaxBitmapPx)
            }
        )
        val (allowRgb565, budgetReducedMotion, coilMaxBitmapPx) = staticRenderFlags
        val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current || budgetReducedMotion
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val gridPrefetch = remember {
            androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy(nestedPrefetchItemCount = 0)
        }
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(
            prefetchStrategy = gridPrefetch
        )
        androidx.compose.runtime.LaunchedEffect(gridState) {
            androidx.compose.runtime.snapshotFlow { gridState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(gridState, scrolling)
                }
        }
        androidx.compose.runtime.DisposableEffect(Unit) {
            onDispose {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(gridState, false)
            }
        }
        val isLargeAlbumGrid = albums.size > 150
        val syncAlbumGridMeta = remember(albums, isLargeAlbumGrid) {
            if (isLargeAlbumGrid) {
                emptyList<String>() to emptyList<com.anuj.obsidian.ui.components.FastScrollSection>()
            } else {
                val seen = HashMap<String, Int>(albums.size)
                val keys = albums.map { album ->
                    val base = album.stableKey
                    val count = seen[base] ?: 0
                    seen[base] = count + 1
                    if (count == 0) base else "${base}_dup_$count"
                }
                val sections = buildAlphabeticalSections(albums.size, labelAt = { albums[it].title })
                keys to sections
            }
        }
        var asyncAlbumGridMeta by remember {
            mutableStateOf<Pair<List<String>, List<com.anuj.obsidian.ui.components.FastScrollSection>>>(
                emptyList<String>() to emptyList()
            )
        }
        androidx.compose.runtime.LaunchedEffect(albums, isLargeAlbumGrid) {
            if (!isLargeAlbumGrid) return@LaunchedEffect
            val snapshot = albums
            asyncAlbumGridMeta = withContext(Dispatchers.Default) {
                val seen = HashMap<String, Int>(snapshot.size)
                val keys = snapshot.map { album ->
                    val base = album.stableKey
                    val count = seen[base] ?: 0
                    seen[base] = count + 1
                    if (count == 0) base else "${base}_dup_$count"
                }
                val sections = buildAlphabeticalSections(snapshot.size, labelAt = { snapshot[it].title })
                keys to sections
            }
        }
        val (albumKeys, albumSections) = if (isLargeAlbumGrid) asyncAlbumGridMeta else syncAlbumGridMeta
        val shouldTrimOffscreenAlbumArt = albums.size > 40
        Box(modifier = modifier.fillMaxSize()) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 156.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = if (albums.size >= 8) 24.dp else 12.dp,
                    top = 8.dp,
                    bottom = 8.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
            ) {
                itemsIndexed(
                    items = albums,
                    key = { idx, album -> albumKeys.getOrElse(idx) { "${album.stableKey}_$idx" } },
                    contentType = { _, _ -> "album_grid_card" }
                ) { _, album ->
                    val onAlbumClick = remember(album, onSelectAlbum) { { onSelectAlbum(album) } }
                    AlbumCard(
                        album = album,
                        allowRgb565 = allowRgb565,
                        isReducedMotion = isReducedMotion,
                        coilMaxBitmapPx = coilMaxBitmapPx,
                        trimOffscreenMemory = shouldTrimOffscreenAlbumArt,
                        onClick = onAlbumClick,
                        modifier = if (isReducedMotion) {
                            Modifier
                        } else {
                            Modifier.animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = null,
                                placementSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
                            )
                        }
                    )
                }
                item(
                    key = "albums_bottom_spacer",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = "bottom_spacer"
                ) {
                    Spacer(modifier = Modifier.height(8.dp)) // page inset already clears nav + mini-player
                }
            }
            ObsidianGridFastScroller(
                gridState = gridState,
                itemCount = albums.size,
                sections = albumSections,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}

private val AlbumCardShape = ObsidianShapes.Dp16
private val AlbumArtShape = ObsidianShapes.Dp12
private val Black78 = Color.Black.copy(alpha = 0.78f)
private val White06 = Color.White.copy(alpha = 0.06f)

@Composable
fun AlbumCard(
    album: AlbumInfo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    allowRgb565: Boolean = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565,
    isReducedMotion: Boolean = com.anuj.obsidian.ui.animation.isObsidianReducedMotion(),
    coilMaxBitmapPx: Int = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.coilMaxBitmapPx,
    trimOffscreenMemory: Boolean = false
) {
    val appColors = ObsidianTheme.colors
    val subtitleText = remember(album.tracks.size, album.totalDurationSeconds) {
        "${album.tracks.size} tracks • ${formatSecToTime(album.totalDurationSeconds)}"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = AlbumCardShape
                clip = true
            }
            .pressSpring(scaleDown = 0.97f, shape = AlbumCardShape)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    shape = AlbumArtShape
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
            contentAlignment = Alignment.Center
        ) {
            val representativeTrack = album.primaryArtTrack
            val hasArt = remember(album.coverArtUrl, representativeTrack?.id) {
                hasRealArtwork(album.coverArtUrl) || hasRealArtwork(representativeTrack)
            }
            AlbumCardArtwork(
                album = album,
                hasArt = hasArt,
                allowRgb565 = allowRgb565,
                coilMaxBitmapPx = coilMaxBitmapPx,
                primaryColor = appColors.primary
            )

            if (album.isLossless) {
                Surface(
                    color = Black78,
                    shape = ObsidianShapes.Dp6,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    Text(
                        text = "HI-RES",
                        color = appColors.primary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(DesignTokens.Spacing.sm))

        Text(
            text = album.title,
            color = appColors.textPrimary,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = DesignTokens.Type.headline,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(1.dp))

        Text(
            text = album.artist,
            color = appColors.textSecondary,
            fontSize = DesignTokens.Type.body,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xs))

        Text(
            text = subtitleText,
            color = appColors.textMuted,
            fontSize = DesignTokens.Type.caption,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun AlbumDetailView(
    album: AlbumInfo,
    onBack: () -> Unit,
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val currentPlayingTrackId by remember(viewModel) {
        viewModel.playerState.map { it.currentTrack?.id }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack?.id)

    val isLargeAlbum = album.tracks.size > 150
    val syncAlbumMeta = remember(album.tracks, isLargeAlbum) {
        if (isLargeAlbum) {
            Triple(emptyList<DownloadedTrack>(), false, emptyList<String>())
        } else {
            val sorted = album.tracks.sortedWith(
                compareBy<DownloadedTrack> { if (it.discNumber > 0) it.discNumber else 1 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else 999 }
                    .thenBy { it.title.lowercase() }
            )
            val multiDisc = sorted.map { if (it.discNumber > 0) it.discNumber else 1 }.distinct().size > 1
            val keys = buildUniqueHomeLazyKeys(sorted) { track ->
                if (track.id > 0L) "alb_tr_${track.id}" else "alb_tr_${track.localFilePath}_${track.discNumber}_${track.trackNumber}_${track.title}"
            }
            Triple(sorted, multiDisc, keys)
        }
    }
    var asyncAlbumMeta by remember {
        mutableStateOf<Triple<List<DownloadedTrack>, Boolean, List<String>>>(
            Triple(emptyList(), false, emptyList())
        )
    }
    LaunchedEffect(album.tracks, isLargeAlbum) {
        if (!isLargeAlbum) return@LaunchedEffect
        val tracksSnapshot = album.tracks
        asyncAlbumMeta = withContext(Dispatchers.Default) {
            val sorted = tracksSnapshot.sortedWith(
                compareBy<DownloadedTrack> { if (it.discNumber > 0) it.discNumber else 1 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else 999 }
                    .thenBy { it.title.lowercase() }
            )
            val multiDisc = sorted.map { if (it.discNumber > 0) it.discNumber else 1 }.distinct().size > 1
            val keys = buildUniqueHomeLazyKeys(sorted) { track ->
                if (track.id > 0L) "alb_tr_${track.id}" else "alb_tr_${track.localFilePath}_${track.discNumber}_${track.trackNumber}_${track.title}"
            }
            Triple(sorted, multiDisc, keys)
        }
    }
    val (sortedAlbumTracks, hasMultipleDiscs, albumTrackKeys) = if (isLargeAlbum) asyncAlbumMeta else syncAlbumMeta

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(appColors.background)
    ) {
        // Top Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.pressSpring()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Albums",
                    tint = appColors.primary
                )
            }
            Text(
                text = "Album Details",
                color = appColors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }

        val albumDetailListState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(albumDetailListState) {
            snapshotFlow { albumDetailListState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(albumDetailListState, scrolling)
                }
        }
        DisposableEffect(Unit) {
            onDispose { com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(albumDetailListState, false) }
        }

        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
        val activeRowBg = remember(appColors.primary) { appColors.primary.copy(alpha = 0.14f) }
        val activeRowBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.30f) }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = albumDetailListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = DesignTokens.Spacing.md,
                    end = if (sortedAlbumTracks.size >= 8) 24.dp else DesignTokens.Spacing.md,
                    bottom = 120.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
            item(key = "album_detail_header", contentType = "detail_header") {
                Surface(
                    shape = ObsidianShapes.Dp20,
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(DesignTokens.Spacing.lg),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(120.dp)
                                .graphicsLayer {
                                    shape = AlbumDetailCoverShape
                                    clip = true
                                }
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
                            contentAlignment = Alignment.Center
                        ) {
                            val representativeTrack = album.primaryArtTrack
                            if (hasRealArtwork(album.coverArtUrl) || hasRealArtwork(representativeTrack)) {
                                val artData: Any = representativeTrack ?: album.coverArtUrl
                                val imageRequest = remember(representativeTrack?.id, album.coverArtUrl, context) {
                                    ImageRequest.Builder(context)
                                        .data(artData)
                                        .memoryCacheKey("album_detail_${album.title}_${album.artist}")
                                        .size(480)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(160)
                                        .build()
                                }
                                AsyncImage(
                                    model = imageRequest,
                                    contentDescription = album.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Album,
                                    contentDescription = null,
                                    tint = appColors.primary.copy(alpha = 0.7f),
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = album.title,
                                color = appColors.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = album.artist,
                                color = appColors.primary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            if (album.year.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Released ${album.year}",
                                    color = appColors.textMuted,
                                    fontSize = DesignTokens.Type.caption
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${album.tracks.size} tracks • ${formatSecToTime(album.totalDurationSeconds)} • ${formatFixed(album.totalSizeMb, 1)} MB",
                                color = appColors.textSecondary,
                                fontSize = DesignTokens.Type.caption,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MornyeActionPillButton(
                        text = "Play Album",
                        icon = Icons.Default.PlayArrow,
                        style = MornyePillStyle.PrimarySolid,
                        onClick = {
                            sortedAlbumTracks.firstOrNull()?.let { firstT ->
                                viewModel.playTrackFromList(
                                    firstT,
                                    sortedAlbumTracks,
                                    sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ALBUM,
                                    sourceId = album.title,
                                    sourceTitle = album.title
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )

                    MornyeActionPillButton(
                        text = "Shuffle",
                        icon = Icons.Default.Shuffle,
                        style = MornyePillStyle.SecondaryGlass,
                        onClick = {
                            if (sortedAlbumTracks.isNotEmpty()) {
                                viewModel.playTrackFromList(
                                    null,
                                    sortedAlbumTracks,
                                    forceShuffle = true,
                                    sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ALBUM,
                                    sourceId = album.title,
                                    sourceTitle = album.title
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = {
                            if (sortedAlbumTracks.isNotEmpty()) {
                                viewModel.addTracksToQueue(sortedAlbumTracks)
                                Toast.makeText(context, "Added ${sortedAlbumTracks.size} tracks to Queue", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .pressSpring(scaleDown = 0.92f, shape = CircleShape)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                    ) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Queue All", tint = appColors.primary)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }

            itemsIndexed(
                sortedAlbumTracks,
                key = { index, track ->
                    albumTrackKeys.getOrElse(index) {
                        if (track.id > 0L) "alb_tr_${track.id}_$index" else "alb_tr_${track.localFilePath}_${track.trackNumber}_${track.title}_$index"
                    }
                },
                contentType = { _, _ -> "album_track_item" }
            ) { index, track ->
                val isCurrentlyPlaying = currentPlayingTrackId != null && currentPlayingTrackId == track.id
                val prevTrack = if (index > 0) sortedAlbumTracks[index - 1] else null
                val showDiscHeader = hasMultipleDiscs && (index == 0 || (prevTrack != null && prevTrack.discNumber != track.discNumber))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isReducedMotion) {
                                Modifier
                            } else {
                                Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    placementSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
                                )
                            }
                        )
                ) {
                    if (showDiscHeader) {
                        val discNum = if (track.discNumber > 0) track.discNumber else 1
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            shape = ObsidianShapes.Dp6,
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .padding(vertical = 6.dp)
                        ) {
                            Text(
                                text = "DISC $discNum",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    val rowBg = if (isCurrentlyPlaying) activeRowBg else Color.Transparent
                    val rowBorder = if (isCurrentlyPlaying) activeRowBorder else Color.Transparent
                    val trackMetaText = remember(track.durationSeconds, track.format, track.bitDepth) {
                        "${formatSecToTime(track.durationSeconds)} • ${track.format} • ${track.bitDepth}"
                    }
                    val onPlayTrack = remember(viewModel, track, sortedAlbumTracks, album.title) {
                        {
                            viewModel.playTrackFromList(
                                track,
                                sortedAlbumTracks,
                                sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ALBUM,
                                sourceId = album.title,
                                sourceTitle = album.title
                            )
                        }
                    }
                    val onToggleFav = remember(viewModel, track) { { viewModel.toggleFavorite(track) } }
                    val onAddToQueue = remember(viewModel, track, context) {
                        {
                            viewModel.addToQueue(track)
                            Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                shape = CategoryTrackRowShape
                                clip = true
                            }
                            .background(rowBg, CategoryTrackRowShape)
                            .border(0.75.dp, rowBorder, CategoryTrackRowShape)
                            .clickable(onClick = onPlayTrack)
                            .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (track.trackNumber > 0) "${track.trackNumber}" else "${index + 1}",
                            color = if (isCurrentlyPlaying) appColors.primary else appColors.textMuted,
                            fontSize = DesignTokens.Type.body,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(28.dp)
                        )

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = appColors.textPrimary,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = trackMetaText,
                                color = appColors.textMuted,
                                fontSize = DesignTokens.Type.caption,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(onClick = onToggleFav) {
                            Icon(
                                imageVector = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorite",
                                tint = if (track.isFavorite) appColors.primary else appColors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        IconButton(onClick = onAddToQueue) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Add to Queue",
                                tint = appColors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            }
            ObsidianVerticalFastScroller(
                listState = albumDetailListState,
                itemCount = sortedAlbumTracks.size,
                headerOffset = 1,
                proportionalLabelAt = { idx ->
                    val tr = sortedAlbumTracks.getOrNull(idx)
                    if (tr != null && tr.trackNumber > 0) "Tr ${tr.trackNumber}" else "#${idx + 1}"
                },
                bottomClearance = 148.dp
            )
        }
    }
}

@Composable
private fun AlbumCardArtwork(
    album: AlbumInfo,
    hasArt: Boolean,
    allowRgb565: Boolean,
    coilMaxBitmapPx: Int,
    primaryColor: Color
) {
    val placeholderTint = remember(primaryColor) { primaryColor.copy(alpha = 0.7f) }
    if (!hasArt) {
        Icon(
            imageVector = Icons.Default.Album,
            contentDescription = null,
            tint = placeholderTint,
            modifier = Modifier.size(44.dp)
        )
        return
    }
    val context = LocalContext.current
    val representativeTrack = album.primaryArtTrack
    val memKey = remember(album.title, album.artist) {
        "album_card_${album.title}_${album.artist}"
    }
    val artData: Any = representativeTrack ?: album.coverArtUrl
    val targetSizePx = coilMaxBitmapPx.coerceAtMost(240)
    val imageRequest = remember(representativeTrack?.id, album.coverArtUrl, context, targetSizePx, memKey, allowRgb565) {
        ImageRequest.Builder(context)
            .data(artData)
            .memoryCacheKey(memKey)
            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
            .size(targetSizePx)
            .precision(coil.size.Precision.INEXACT)
            .allowRgb565(allowRgb565)
            .crossfade(false)
            .build()
    }
    AsyncImage(
        model = imageRequest,
        contentDescription = album.title,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
fun PlaylistDetailView(
    playlist: Playlist,
    onBack: () -> Unit,
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val currentPlayingTrackId by remember(viewModel) {
        viewModel.playerState.map { it.currentTrack?.id }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack?.id)
    val playlistTracks by viewModel.getPlaylistAllTracksFlow(playlist.id).collectAsStateWithLifecycle(initialValue = emptyList<DownloadedTrack>())
    val playlistTrackKeys = remember(playlistTracks) {
        buildUniqueHomeLazyKeys(playlistTracks) { track ->
            if (track.id > 0L) "pl_track_${track.id}" else "pl_track_${track.localFilePath}_${track.title}"
        }
    }
    val totalSec = remember(playlistTracks) { playlistTracks.sumOf { it.durationSeconds } }
    var showAddSongsSheet by remember { mutableStateOf(false) }

    if (showAddSongsSheet) {
        val allTracks by viewModel.tracks.collectAsStateWithLifecycle()
        com.anuj.obsidian.ui.components.SelectSongsForQueueSheet(
            allTracks = allTracks,
            onAddNext = { selected ->
                viewModel.addTracksToPlaylist(playlist.id, selected.map { it.id })
                Toast.makeText(context, "Added ${selected.size} track(s) to playlist", Toast.LENGTH_SHORT).show()
                showAddSongsSheet = false
            },
            onAddEnd = { selected ->
                viewModel.addTracksToPlaylist(playlist.id, selected.map { it.id })
                Toast.makeText(context, "Added ${selected.size} track(s) to playlist", Toast.LENGTH_SHORT).show()
                showAddSongsSheet = false
            },
            onDismiss = { showAddSongsSheet = false }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(appColors.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.pressSpring()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Playlists",
                    tint = appColors.primary
                )
            }
            Text(
                text = playlist.name,
                color = appColors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            TextButton(
                onClick = { showAddSongsSheet = true },
                modifier = Modifier.padding(end = 4.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("+ Add Songs", color = appColors.primary, fontSize = DesignTokens.Type.body, fontWeight = FontWeight.Bold)
            }
        }

        val playlistDetailListState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(playlistDetailListState) {
            snapshotFlow { playlistDetailListState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(playlistDetailListState, scrolling)
                }
        }
        DisposableEffect(Unit) {
            onDispose { com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(playlistDetailListState, false) }
        }

        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = playlistDetailListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = DesignTokens.Spacing.md,
                    end = if (playlistTracks.size >= 8) 24.dp else DesignTokens.Spacing.md,
                    bottom = 120.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
            item(key = "playlist_detail_header", contentType = "detail_header") {
                Surface(
                    shape = CategoryDetailHeaderShape,
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(DesignTokens.Spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val headerArtTrack = playlistTracks.firstOrNull()
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .clip(CategoryDetailPlaylistIconShape)
                                .background(appColors.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (headerArtTrack != null && hasRealArtwork(headerArtTrack)) {
                                val imageRequest = remember(playlist.id, headerArtTrack.id, headerArtTrack.albumArtUrl, headerArtTrack.localFilePath) {
                                    ImageRequest.Builder(context)
                                        .data(headerArtTrack)
                                        .memoryCacheKey("playlist_detail_${playlist.id}_${headerArtTrack.id}")
                                        .size(240)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(160)
                                        .build()
                                }
                                AsyncImage(
                                    model = imageRequest,
                                    contentDescription = playlist.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                    contentDescription = null,
                                    tint = appColors.primary,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = playlist.name,
                            color = appColors.textPrimary,
                            fontSize = DesignTokens.Type.display,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        val formattedTotalTime = if (totalSec > 0) " • ${formatSecToTime(totalSec)}" else ""
                        val formattedCreatedDate = remember(playlist.createdAt) {
                            (PLAYLIST_DATE_FORMAT.get()
                                ?: java.text.SimpleDateFormat("MMM dd, yyyy", java.util.Locale.US))
                                .format(java.util.Date(playlist.createdAt))
                        }
                        Text(
                            text = "${playlistTracks.size} tracks$formattedTotalTime • Created $formattedCreatedDate",
                            color = appColors.textSecondary,
                            fontSize = DesignTokens.Type.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MornyeActionPillButton(
                        text = "Play Playlist",
                        icon = Icons.Default.PlayArrow,
                        style = MornyePillStyle.PrimarySolid,
                        enabled = playlistTracks.isNotEmpty(),
                        onClick = {
                            if (playlistTracks.isNotEmpty()) {
                                viewModel.playPlaylist(playlist.id)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )

                    MornyeActionPillButton(
                        text = "Shuffle",
                        icon = Icons.Default.Shuffle,
                        style = MornyePillStyle.SecondaryGlass,
                        enabled = playlistTracks.isNotEmpty(),
                        onClick = {
                            if (playlistTracks.isNotEmpty()) {
                                viewModel.playPlaylist(playlist.id, forceShuffle = true)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = {
                            viewModel.deletePlaylist(playlist)
                            Toast.makeText(context, "Playlist deleted", Toast.LENGTH_SHORT).show()
                            onBack()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .pressSpring(scaleDown = 0.92f, shape = CircleShape)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Playlist", tint = com.anuj.obsidian.ui.theme.ErrorRed)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }

            if (playlistTracks.isEmpty()) {
                item(key = "playlist_empty_state", contentType = "empty_state") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "No songs in this playlist yet.",
                                color = appColors.textMuted,
                                textAlign = TextAlign.Center,
                                fontSize = DesignTokens.Type.body,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(DesignTokens.Spacing.sm))
                            Button(
                                onClick = { showAddSongsSheet = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = appColors.primary,
                                    contentColor = appColors.onPrimary
                                ),
                                shape = ObsidianShapes.Dp14
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Select Songs to Add", fontWeight = FontWeight.Bold, fontSize = DesignTokens.Type.body)
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(
                    playlistTracks,
                    key = { index, track ->
                        playlistTrackKeys.getOrElse(index) {
                            if (track.id > 0L) "pl_track_${track.id}_$index" else "pl_track_${track.localFilePath}_${track.title}_$index"
                        }
                    },
                    contentType = { _, _ -> "playlist_track_item" }
                ) { index, track ->
                    val isCurrentlyPlaying = currentPlayingTrackId != null && currentPlayingTrackId == track.id
                    val rowBg = if (isCurrentlyPlaying) appColors.primary.copy(alpha = 0.14f) else Color.Transparent
                    val rowBorder = if (isCurrentlyPlaying) appColors.primary.copy(alpha = 0.30f) else Color.Transparent
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (isReducedMotion) {
                                    Modifier
                                } else {
                                    Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset
                                    )
                                }
                            )
                            .graphicsLayer {
                                shape = CategoryTrackRowShape
                                clip = true
                            }
                            .background(rowBg, CategoryTrackRowShape)
                            .border(0.75.dp, rowBorder, CategoryTrackRowShape)
                            .clickable { viewModel.playPlaylist(playlist.id, startTrack = track) }
                            .padding(horizontal = DesignTokens.Spacing.md, vertical = DesignTokens.Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                            com.anuj.obsidian.ui.components.QueueRowArtworkThumbnail(
                                track = track,
                                isPlaying = isCurrentlyPlaying,
                                isScrollingProvider = { false }
                            )
                            Spacer(modifier = Modifier.width(10.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    color = appColors.textPrimary,
                                    fontSize = DesignTokens.Type.headline,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${track.artist} • ${formatSecToTime(track.durationSeconds)} • ${track.format}",
                                    color = appColors.textMuted,
                                    fontSize = DesignTokens.Type.caption,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (index > 0) {
                                    IconButton(
                                        onClick = { viewModel.reorderPlaylistTrack(playlist.id, index, index - 1) },
                                        modifier = Modifier.size(width = 40.dp, height = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowUpward,
                                            contentDescription = "Move Up",
                                            tint = appColors.textMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                if (index < playlistTracks.size - 1) {
                                    IconButton(
                                        onClick = { viewModel.reorderPlaylistTrack(playlist.id, index, index + 1) },
                                        modifier = Modifier.size(width = 40.dp, height = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ArrowDownward,
                                            contentDescription = "Move Down",
                                            tint = appColors.textMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.removeTrackFromPlaylist(playlist.id, track.id)
                                    },
                                    modifier = Modifier.size(width = 40.dp, height = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove Track",
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
            }
            }
            ObsidianVerticalFastScroller(
                listState = playlistDetailListState,
                itemCount = playlistTracks.size,
                headerOffset = 1,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}
