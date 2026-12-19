package com.anuj.obsidian.ui.screens

import android.widget.Toast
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
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.ObsidianGridFastScroller
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildAlphabeticalSections
import com.anuj.obsidian.ui.components.formatSecToTime
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import com.anuj.obsidian.ui.components.mornye.MornyeFilledTonalButton
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton

private val ArtistCardShape = ObsidianShapes.Dp16
private val GenreCardShape = ObsidianShapes.Dp16
private val GenreIconBadgeShape = ObsidianShapes.Dp10

@Composable
fun ArtistGrid(
    artists: List<ArtistInfo>,
    onSelectArtist: (ArtistInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors

    if (artists.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth().height(240.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("No artists found in library.", color = appColors.textSecondary, fontSize = 14.sp)
        }
    } else {
        val staticRenderFlags by remember {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.budgetFlow
                .map { it.allowRgb565 to it.isReducedMotion }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(
            initialValue = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.let {
                it.allowRgb565 to it.isReducedMotion
            }
        )
        val (allowRgb565, budgetReducedMotion) = staticRenderFlags
        val isReducedMotion = com.anuj.obsidian.ui.animation.LocalReducedMotion.current || budgetReducedMotion
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val listPrefetch = remember {
            androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 3)
        }
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val listState = androidx.compose.foundation.lazy.rememberLazyListState(
            prefetchStrategy = listPrefetch
        )
        androidx.compose.runtime.LaunchedEffect(listState) {
            androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
                }
        }
        androidx.compose.runtime.DisposableEffect(Unit) {
            onDispose {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false)
            }
        }
        val useAsyncArtistIndex = artists.size > 150
        val syncArtistBundle = remember(artists, useAsyncArtistIndex) {
            if (useAsyncArtistIndex) {
                null
            } else {
                val seen = HashMap<String, Int>(artists.size)
                val keys = artists.map { artist ->
                    val base = artist.stableKey
                    val count = seen[base] ?: 0
                    seen[base] = count + 1
                    if (count == 0) base else "${base}_dup_$count"
                }
                val sections = buildAlphabeticalSections(artists.size, labelAt = { artists[it].name })
                keys to sections
            }
        }
        var asyncArtistBundle by remember {
            mutableStateOf(
                emptyList<String>() to emptyList<com.anuj.obsidian.ui.components.FastScrollSection>()
            )
        }
        LaunchedEffect(artists, useAsyncArtistIndex) {
            if (useAsyncArtistIndex) {
                asyncArtistBundle = withContext(Dispatchers.Default) {
                    val seen = HashMap<String, Int>(artists.size)
                    val keys = artists.map { artist ->
                        val base = artist.stableKey
                        val count = seen[base] ?: 0
                        seen[base] = count + 1
                        if (count == 0) base else "${base}_dup_$count"
                    }
                    val sections = buildAlphabeticalSections(artists.size, labelAt = { artists[it].name })
                    keys to sections
                }
            }
        }
        val effectiveArtistBundle = syncArtistBundle ?: asyncArtistBundle
        val artistKeys = effectiveArtistBundle.first
        val artistSections = effectiveArtistBundle.second
        val isListScrolling = remember(listState) {
            androidx.compose.runtime.derivedStateOf { listState.isScrollInProgress }
        }
        val isListScrollingProvider = remember(isListScrolling) { { isListScrolling.value } }
        Box(modifier = modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = if (artists.size >= 8) 24.dp else 14.dp,
                    top = 8.dp,
                    bottom = 8.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    items = artists,
                    key = { idx, artist -> artistKeys.getOrElse(idx) { "${artist.stableKey}_$idx" } },
                    contentType = { _, _ -> "artist_row_card" }
                ) { _, artist ->
                    val onArtistClick = remember(artist, onSelectArtist) { { onSelectArtist(artist) } }
                    ArtistRowCard(
                        artist = artist,
                        allowRgb565 = allowRgb565,
                        isReducedMotion = isReducedMotion,
                        isScrollingProvider = isListScrollingProvider,
                        onClick = onArtistClick,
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
                item(key = "artists_bottom_spacer", contentType = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(110.dp))
                }
            }
            ObsidianVerticalFastScroller(
                listState = listState,
                itemCount = artists.size,
                sections = artistSections,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}

@Composable
fun ArtistRowCard(
    artist: ArtistInfo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    allowRgb565: Boolean = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565,
    isReducedMotion: Boolean = com.anuj.obsidian.ui.animation.isObsidianReducedMotion(),
    isScrollingProvider: () -> Boolean = { false }
) {
    val appColors = ObsidianTheme.colors
    val cardBorderColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.14f) }
    val subtitleText = remember(artist.tracks.size, artist.albumCount) {
        "${artist.tracks.size} songs • ${artist.albumCount} album${if (artist.albumCount > 1) "s" else ""}"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = ArtistCardShape
                clip = true
            }
            .background(appColors.surfaceCard, ArtistCardShape)
            .border(0.75.dp, cardBorderColor, ArtistCardShape)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .graphicsLayer {
                    shape = CircleShape
                    clip = true
                }
                .background(appColors.surfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            ArtistRowArtwork(
                artist = artist,
                allowRgb565 = allowRgb565,
                primaryColor = appColors.primary,
                isScrollingProvider = isScrollingProvider
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                color = appColors.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = subtitleText,
                color = appColors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = "View Artist",
            tint = appColors.primary,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun ArtistRowArtwork(
    artist: ArtistInfo,
    allowRgb565: Boolean,
    primaryColor: Color,
    isScrollingProvider: () -> Boolean
) {
    val placeholderTint = remember(primaryColor) { primaryColor.copy(alpha = 0.7f) }
    val deferredTint = remember(primaryColor) { primaryColor.copy(alpha = 0.55f) }
    val representativeTrack = artist.primaryArtTrack
    if (representativeTrack == null || !hasRealArtwork(representativeTrack)) {
        Icon(
            imageVector = Icons.Default.Person,
            contentDescription = null,
            tint = placeholderTint,
            modifier = Modifier.size(28.dp)
        )
        return
    }
    val context = LocalContext.current
    val imageLoader = remember(context) { coil.Coil.imageLoader(context) }
    val memKey = remember(representativeTrack.id) { "artist_row_${representativeTrack.id}" }
    var shouldLoadArt by remember(memKey, imageLoader) {
        val cached = imageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(memKey)) != null
        mutableStateOf(cached)
    }
    val loadNow by remember(memKey, isScrollingProvider) {
        androidx.compose.runtime.derivedStateOf {
            shouldLoadArt || !isScrollingProvider()
        }
    }
    if (loadNow && !shouldLoadArt) {
        SideEffect {
            shouldLoadArt = true
        }
    }
    if (loadNow) {
        val imageRequest = remember(representativeTrack.id, context, allowRgb565, memKey) {
            ImageRequest.Builder(context)
                .data(representativeTrack)
                .memoryCacheKey(memKey)
                .size(144)
                .precision(coil.size.Precision.INEXACT)
                .allowRgb565(allowRgb565)
                .crossfade(false)
                .build()
        }
        AsyncImage(
            model = imageRequest,
            contentDescription = artist.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Icon(
            imageVector = Icons.Default.Person,
            contentDescription = null,
            tint = deferredTint,
            modifier = Modifier.size(28.dp)
        )
    }
}

@Composable
fun ArtistDetailView(
    artist: ArtistInfo,
    onBack: () -> Unit,
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val currentPlayingTrackId by remember(viewModel) {
        viewModel.playerState.map { it.currentTrack?.id }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack?.id)
    val useAsyncArtistTrackKeys = artist.tracks.size > 200
    val syncArtistTrackKeys = remember(artist.tracks, useAsyncArtistTrackKeys) {
        if (useAsyncArtistTrackKeys) {
            null
        } else {
            buildUniqueHomeLazyKeys(artist.tracks) { track ->
                if (track.id > 0L) "artist_track_${track.id}" else "artist_track_${track.localFilePath}_${track.title}"
            }
        }
    }
    var asyncArtistTrackKeys by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(artist.tracks, useAsyncArtistTrackKeys) {
        if (useAsyncArtistTrackKeys) {
            asyncArtistTrackKeys = withContext(Dispatchers.Default) {
                buildUniqueHomeLazyKeys(artist.tracks) { track ->
                    if (track.id > 0L) "artist_track_${track.id}" else "artist_track_${track.localFilePath}_${track.title}"
                }
            }
        }
    }
    val artistTrackKeys = syncArtistTrackKeys ?: asyncArtistTrackKeys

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
            MornyeIconButton(onClick = onBack, modifier = Modifier.pressSpring()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Artists",
                    tint = appColors.primary
                )
            }
            Text(
                text = "Artist Details",
                color = appColors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }

        val artistDetailListState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(artistDetailListState) {
            snapshotFlow { artistDetailListState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
                }
        }
        DisposableEffect(Unit) {
            onDispose { com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false) }
        }

        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
        val activeRowBg = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
        val activeRowBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.42f) }
        val inactiveRowBorder = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.50f) }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = artistDetailListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = if (artist.tracks.size >= 8) 24.dp else 14.dp,
                    bottom = 120.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "artist_detail_header", contentType = "detail_header") {
                    Surface(
                        shape = CategoryDetailHeaderShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .obsidianMaterialSurface(
                                shape = CategoryDetailHeaderShape,
                                containerColor = appColors.surfaceCard,
                                elevated = true
                            )
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(CircleShape)
                                    .background(appColors.surfaceElevated),
                                contentAlignment = Alignment.Center
                            ) {
                                val representativeTrack = artist.primaryArtTrack
                                if (representativeTrack != null && hasRealArtwork(representativeTrack)) {
                                    val imageRequest = remember(representativeTrack.id, context) {
                                        ImageRequest.Builder(context)
                                            .data(representativeTrack)
                                            .memoryCacheKey("artist_detail_${representativeTrack.id}")
                                            .size(360)
                                            .precision(coil.size.Precision.INEXACT)
                                            .crossfade(160)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = imageRequest,
                                        contentDescription = artist.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = appColors.primary.copy(alpha = 0.7f),
                                        modifier = Modifier.size(48.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = artist.name,
                                color = appColors.textPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Text(
                                text = "${artist.tracks.size} tracks • ${artist.albumCount} albums • ${formatSecToTime(artist.totalDurationSeconds)}",
                                color = appColors.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeButton(
                            onClick = {
                                artist.tracks.firstOrNull()?.let { firstT ->
                                    viewModel.playTrackFromList(
                                        firstT,
                                        artist.tracks,
                                        sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ARTIST,
                                        sourceId = artist.name,
                                        sourceTitle = artist.name
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp12),
                            shape = ObsidianShapes.Dp12,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            )
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play Artist", fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        }

                        MornyeFilledTonalButton(
                            onClick = {
                                if (artist.tracks.isNotEmpty()) {
                                    viewModel.playTrackFromList(
                                        null,
                                        artist.tracks,
                                        forceShuffle = true,
                                        sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ARTIST,
                                        sourceId = artist.name,
                                        sourceTitle = artist.name
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp12),
                            shape = ObsidianShapes.Dp12,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = appColors.surfaceElevated,
                                contentColor = appColors.textPrimary
                            )
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shuffle", fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        }

                        MornyeIconButton(
                            onClick = {
                                if (artist.tracks.isNotEmpty()) {
                                    viewModel.addTracksToQueue(artist.tracks)
                                    Toast.makeText(context, "Added ${artist.tracks.size} tracks to Queue", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .pressSpring(scaleDown = 0.92f, shape = ObsidianShapes.Dp12)
                                .clip(ObsidianShapes.Dp12)
                                .background(appColors.surfaceCard)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Queue All", tint = appColors.primary)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = artist.tracks,
                    key = { index, track ->
                        artistTrackKeys.getOrElse(index) {
                            if (track.id > 0L) "artist_track_${track.id}_$index" else "artist_track_${track.localFilePath}_${track.title}_$index"
                        }
                    },
                    contentType = { _, _ -> "artist_track_item" }
                ) { _, track ->
                    val isCurrentlyPlaying = currentPlayingTrackId != null && currentPlayingTrackId == track.id
                    val rowBg = if (isCurrentlyPlaying) activeRowBg else appColors.surfaceCard
                    val rowBorder = if (isCurrentlyPlaying) activeRowBorder else inactiveRowBorder
                    val trackMetaText = remember(track.album, track.durationSeconds, track.format) {
                        "${track.album.ifBlank { "Single" }} • ${formatSecToTime(track.durationSeconds)} • ${track.format}"
                    }
                    val onPlayTrack = remember(viewModel, track, artist.tracks, artist.name) {
                        {
                            viewModel.playTrackFromList(
                                track,
                                artist.tracks,
                                sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.ARTIST,
                                sourceId = artist.name,
                                sourceTitle = artist.name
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
                            .clickable(onClick = onPlayTrack)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = if (isCurrentlyPlaying) appColors.primary else appColors.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = trackMetaText,
                                color = appColors.textMuted,
                                fontSize = 11.5.sp
                            )
                        }

                        MornyeIconButton(onClick = onToggleFav) {
                            Icon(
                                imageVector = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorite",
                                tint = if (track.isFavorite) appColors.primary else appColors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        MornyeIconButton(onClick = onAddToQueue) {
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
            ObsidianVerticalFastScroller(
                listState = artistDetailListState,
                itemCount = artist.tracks.size,
                headerOffset = 1,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}

@Composable
fun GenreGrid(
    genres: List<GenreInfo>,
    onSelectGenre: (GenreInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors

    if (genres.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth().height(240.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("No genres found in library.", color = appColors.textSecondary, fontSize = 14.sp)
        }
    } else {
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val genreGridPrefetch = remember {
            androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy(nestedPrefetchItemCount = 0)
        }
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(
            prefetchStrategy = genreGridPrefetch
        )
        androidx.compose.runtime.LaunchedEffect(gridState) {
            androidx.compose.runtime.snapshotFlow { gridState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
                }
        }
        androidx.compose.runtime.DisposableEffect(Unit) {
            onDispose {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false)
            }
        }
        val useAsyncGenreIndex = genres.size > 150
        val syncGenreBundle = remember(genres, useAsyncGenreIndex) {
            if (useAsyncGenreIndex) {
                null
            } else {
                val seen = HashMap<String, Int>(genres.size)
                val keys = genres.map { genre ->
                    val base = genre.stableKey
                    val count = seen[base] ?: 0
                    seen[base] = count + 1
                    if (count == 0) base else "${base}_dup_$count"
                }
                val sections = buildAlphabeticalSections(genres.size, labelAt = { genres[it].name })
                keys to sections
            }
        }
        var asyncGenreBundle by remember {
            mutableStateOf(
                emptyList<String>() to emptyList<com.anuj.obsidian.ui.components.FastScrollSection>()
            )
        }
        LaunchedEffect(genres, useAsyncGenreIndex) {
            if (useAsyncGenreIndex) {
                asyncGenreBundle = withContext(Dispatchers.Default) {
                    val seen = HashMap<String, Int>(genres.size)
                    val keys = genres.map { genre ->
                        val base = genre.stableKey
                        val count = seen[base] ?: 0
                        seen[base] = count + 1
                        if (count == 0) base else "${base}_dup_$count"
                    }
                    val sections = buildAlphabeticalSections(genres.size, labelAt = { genres[it].name })
                    keys to sections
                }
            }
        }
        val effectiveGenreBundle = syncGenreBundle ?: asyncGenreBundle
        val genreKeys = effectiveGenreBundle.first
        val genreSections = effectiveGenreBundle.second
        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
        Box(modifier = modifier.fillMaxSize()) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 156.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = if (genres.size >= 8) 24.dp else 12.dp,
                    top = 8.dp,
                    bottom = 8.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    items = genres,
                    key = { idx, genre -> genreKeys.getOrElse(idx) { "${genre.stableKey}_$idx" } },
                    contentType = { _, _ -> "genre_grid_card" }
                ) { _, genre ->
                    val onGenreClick = remember(genre, onSelectGenre) { { onSelectGenre(genre) } }
                    GenreCard(
                        genre = genre,
                        onClick = onGenreClick,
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
                    key = "genres_bottom_spacer",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = "bottom_spacer"
                ) {
                    Spacer(modifier = Modifier.height(110.dp))
                }
            }
            ObsidianGridFastScroller(
                gridState = gridState,
                itemCount = genres.size,
                sections = genreSections,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}

@Composable
fun GenreCard(
    genre: GenreInfo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val cardBorderColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.14f) }
    val badgeBgColor = remember(appColors.primary) { appColors.primary.copy(alpha = 0.15f) }
    val trackCountText = remember(genre.tracks.size) { "${genre.tracks.size} tracks" }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = GenreCardShape
                clip = true
            }
            .background(appColors.surfaceCard, GenreCardShape)
            .border(0.75.dp, cardBorderColor, GenreCardShape)
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .graphicsLayer {
                    shape = GenreIconBadgeShape
                    clip = true
                }
                .background(badgeBgColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = genre.name,
            color = appColors.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(3.dp))

        Text(
            text = trackCountText,
            color = appColors.textSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun GenreDetailView(
    genre: GenreInfo,
    onBack: () -> Unit,
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val currentPlayingTrackId by remember(viewModel) {
        viewModel.playerState.map { it.currentTrack?.id }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack?.id)
    val useAsyncGenreTrackKeys = genre.tracks.size > 200
    val syncGenreTrackKeys = remember(genre.tracks, useAsyncGenreTrackKeys) {
        if (useAsyncGenreTrackKeys) {
            null
        } else {
            buildUniqueHomeLazyKeys(genre.tracks) { track ->
                if (track.id > 0L) "genre_track_${track.id}" else "genre_track_${track.localFilePath}_${track.title}"
            }
        }
    }
    var asyncGenreTrackKeys by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(genre.tracks, useAsyncGenreTrackKeys) {
        if (useAsyncGenreTrackKeys) {
            asyncGenreTrackKeys = withContext(Dispatchers.Default) {
                buildUniqueHomeLazyKeys(genre.tracks) { track ->
                    if (track.id > 0L) "genre_track_${track.id}" else "genre_track_${track.localFilePath}_${track.title}"
                }
            }
        }
    }
    val genreTrackKeys = syncGenreTrackKeys ?: asyncGenreTrackKeys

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
            MornyeIconButton(onClick = onBack, modifier = Modifier.pressSpring()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Genres",
                    tint = appColors.primary
                )
            }
            Text(
                text = "Genre: ${genre.name}",
                color = appColors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }

        val genreDetailListState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(genreDetailListState) {
            snapshotFlow { genreDetailListState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
                }
        }
        DisposableEffect(Unit) {
            onDispose { com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false) }
        }

        val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
        val activeRowBg = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
        val activeRowBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.42f) }
        val inactiveRowBorder = remember(appColors.surfaceBorder) { appColors.surfaceBorder.copy(alpha = 0.50f) }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = genreDetailListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = if (genre.tracks.size >= 8) 24.dp else 14.dp,
                    bottom = 120.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "genre_detail_header", contentType = "detail_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeButton(
                            onClick = {
                                genre.tracks.firstOrNull()?.let { firstT ->
                                    viewModel.playTrackFromList(
                                        firstT,
                                        genre.tracks,
                                        sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.GENRE,
                                        sourceId = genre.name,
                                        sourceTitle = genre.name
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = ObsidianShapes.Dp12,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            )
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play All", fontWeight = FontWeight.Bold)
                        }

                        MornyeFilledTonalButton(
                            onClick = {
                                if (genre.tracks.isNotEmpty()) {
                                    viewModel.playTrackFromList(
                                        null,
                                        genre.tracks,
                                        forceShuffle = true,
                                        sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.GENRE,
                                        sourceId = genre.name,
                                        sourceTitle = genre.name
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = ObsidianShapes.Dp12,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = appColors.surfaceElevated,
                                contentColor = appColors.textPrimary
                            )
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shuffle", fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = genre.tracks,
                    key = { index, track ->
                        genreTrackKeys.getOrElse(index) {
                            if (track.id > 0L) "genre_track_${track.id}_$index" else "genre_track_${track.localFilePath}_${track.title}_$index"
                        }
                    },
                    contentType = { _, _ -> "genre_track_item" }
                ) { _, track ->
                    val isCurrentlyPlaying = currentPlayingTrackId != null && currentPlayingTrackId == track.id
                    val rowBg = if (isCurrentlyPlaying) activeRowBg else appColors.surfaceCard
                    val rowBorder = if (isCurrentlyPlaying) activeRowBorder else inactiveRowBorder
                    val onPlayTrack = remember(viewModel, track, genre.tracks, genre.name) {
                        {
                            viewModel.playTrackFromList(
                                track,
                                genre.tracks,
                                sourceType = com.anuj.obsidian.data.model.PlaybackSourceType.GENRE,
                                sourceId = genre.name,
                                sourceTitle = genre.name
                            )
                        }
                    }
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
                            .clickable(onClick = onPlayTrack)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = if (isCurrentlyPlaying) appColors.primary else appColors.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${track.artist} • ${formatSecToTime(track.durationSeconds)} • ${track.format}",
                                color = appColors.textMuted,
                                fontSize = 11.5.sp
                            )
                        }

                        MornyeIconButton(onClick = { viewModel.toggleFavorite(track) }) {
                            Icon(
                                imageVector = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorite",
                                tint = if (track.isFavorite) appColors.primary else appColors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        MornyeIconButton(onClick = {
                            viewModel.addToQueue(track)
                            Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                        }) {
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
            ObsidianVerticalFastScroller(
                listState = genreDetailListState,
                itemCount = genre.tracks.size,
                headerOffset = 1,
                proportionalLabelAt = { idx -> "#${idx + 1}" },
                bottomClearance = 148.dp
            )
        }
    }
}
