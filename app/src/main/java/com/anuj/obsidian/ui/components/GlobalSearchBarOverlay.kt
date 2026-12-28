package com.anuj.obsidian.ui.components

import kotlinx.coroutines.flow.map
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.LocalGlassIntensity
import com.anuj.obsidian.ui.theme.glassAlphaFor
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.flow.distinctUntilChanged

private val SearchInputShape = ObsidianShapes.Dp28
private val SearchCardShape = ObsidianShapes.Dp14
private val SearchAlbumArtShape = ObsidianShapes.Dp10
private val SearchFilterChipShape = ObsidianShapes.Dp20
private val SearchTrackRowShape = ObsidianShapes.Dp12
private val SearchTrackArtShape = ObsidianShapes.Dp8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalSearchBarOverlay(
    viewModel: ObsidianViewModel,
    onDismiss: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    val query by viewModel.globalSearchQuery.collectAsStateWithLifecycle()
    val searchState by viewModel.globalSearchResults.collectAsStateWithLifecycle()
    val activeFilter = searchState.selectedFilter
    val isReducedMotion = isObsidianReducedMotion()
    val resultsListState = rememberLazyListState()

    LaunchedEffect(resultsListState) {
        snapshotFlow { resultsListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling -> DevicePerformanceManager.setListScrolling(resultsListState, scrolling) }
    }
    DisposableEffect(Unit) {
        onDispose { DevicePerformanceManager.setListScrolling(resultsListState, false) }
    }

    // Player backs first: while the full player is open above this
    // overlay, back must close the player — not this hidden overlay.
    val isPlayerVisible by remember(viewModel) {
        viewModel.playerState.map { it.isFullPlayerVisible }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.isFullPlayerVisible)

    BackHandler(enabled = !isPlayerVisible) {
        onDismiss()
    }

    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (e: Exception) {
            android.util.Log.w("GlobalSearchBar", "Focus request ignored: ${e.message}")
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("global_search_overlay"),
        color = appColors.background
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 8.dp)
            ) {
            // Search Input Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("global_search_back_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = appColors.textPrimary
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { viewModel.setGlobalSearchQuery(it) },
                    placeholder = {
                        Text(
                            text = "Search tracks, artists, albums, genres...",
                            color = appColors.textMuted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = appColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotBlank()) {
                                IconButton(
                                    onClick = { viewModel.setGlobalSearchQuery("") },
                                    modifier = Modifier.size(48.dp).testTag("global_search_clear_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "Clear",
                                        tint = appColors.textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    onDismiss()
                                    viewModel.showSongRecognition(true)
                                },
                                modifier = Modifier.size(48.dp).testTag("global_search_mic_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "Song Recognizer",
                                    tint = appColors.goldAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    shape = SearchInputShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)),
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .testTag("global_search_input")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Filter Chips Row
            val filterEntries = remember { GlobalSearchFilter.entries }
            val colorScheme = MaterialTheme.colorScheme
            val selectedFilterContainer = remember(appColors.primary) { appColors.primary.copy(alpha = 0.16f) }
            val glassIntensity = LocalGlassIntensity.current
            val unselectedFilterContainer = remember(colorScheme, glassIntensity) { colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, glassIntensity)) }
            val selectedFilterBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.30f) }
            val unselectedFilterBorder = remember(colorScheme) { colorScheme.outlineVariant.copy(alpha = 0.35f) }
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = filterEntries,
                    key = { it.name },
                    contentType = { "search_filter" }
                ) { filter ->
                    val isSelected = activeFilter == filter
                    val badgeCount = when (filter) {
                        GlobalSearchFilter.ALL -> searchState.totalCount
                        GlobalSearchFilter.TRACKS -> searchState.matchingTracks.size
                        GlobalSearchFilter.ALBUMS -> searchState.matchingAlbums.size
                        GlobalSearchFilter.ARTISTS -> searchState.matchingArtists.size
                        GlobalSearchFilter.GENRES -> searchState.matchingGenres.size
                    }
                    val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                    val containerColor by animateColorAsState(
                        targetValue = if (isSelected) selectedFilterContainer else unselectedFilterContainer,
                        animationSpec = colorSpec,
                        label = "search_filter_bg_${filter.name}"
                    )
                    val labelColor by animateColorAsState(
                        targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                        animationSpec = colorSpec,
                        label = "search_filter_label_${filter.name}"
                    )
                    val borderColor by animateColorAsState(
                        targetValue = if (isSelected) selectedFilterBorder else unselectedFilterBorder,
                        animationSpec = colorSpec,
                        label = "search_filter_border_${filter.name}"
                    )

                    Surface(
                        onClick = { viewModel.setGlobalSearchFilter(filter) },
                        shape = SearchFilterChipShape,
                        color = containerColor,
                        border = BorderStroke(0.75.dp, borderColor),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .pressSpring(scaleDown = 0.94f, shape = SearchFilterChipShape)
                            .semantics { selected = isSelected }
                            .testTag("filter_chip_${filter.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = if (query.isNotBlank()) "${filter.label} ($badgeCount)" else filter.label,
                                color = labelColor,
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Search Results Content with smooth spring state transitions
            val isQueryPending = query.isNotBlank() && query != searchState.query
            val contentPhase = when {
                query.isBlank() -> 0
                searchState.isLoading || (isQueryPending && searchState.totalCount == 0) -> 1
                searchState.totalCount == 0 -> 2
                else -> 3
            }
            AnimatedContent(
                targetState = contentPhase,
                transitionSpec = {
                    if (isReducedMotion) {
                        ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut
                    } else {
                        (fadeIn(ObsidianMotion.PlayerFadeEnterSpring) +
                            scaleIn(initialScale = 0.97f, animationSpec = MotionSpec.SpringSmooth)) togetherWith
                            (fadeOut(ObsidianMotion.PlayerFadeExitSpring) +
                                scaleOut(targetScale = 0.98f, animationSpec = MotionSpec.SpringMicro))
                    }
                },
                label = "global_search_phase",
                modifier = Modifier.weight(1f)
            ) { phase ->
            when (phase) {
                0 -> GlobalSearchEmptyState(
                    onSuggestionClick = { suggestion ->
                        viewModel.setGlobalSearchQuery(suggestion)
                    },
                    onEnrichClick = {
                        onDismiss()
                        viewModel.showEnrichmentSheet(true)
                    }
                )
                1 -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    ObsidianLoadingSpinner(size = 36.dp, color = appColors.primary)
                }
                2 -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ObsidianEmptyState(
                        icon = Icons.Default.Search,
                        title = "No results found for '$query'",
                        subtitle = "Try searching by another title, artist, album, or genre."
                    )
                }
                else -> LazyColumn(
                    state = resultsListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Artists Section
                    if ((activeFilter == GlobalSearchFilter.ALL || activeFilter == GlobalSearchFilter.ARTISTS) && searchState.matchingArtists.isNotEmpty()) {
                        item(key = "header_artists", contentType = "section_header") {
                            SectionHeader(title = "ARTISTS (${searchState.matchingArtists.size})")
                        }
                        item(key = "row_artists", contentType = "artists_row") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp)
                            ) {
                                itemsIndexed(
                                    items = searchState.matchingArtists,
                                    key = { index, artist -> "search_artist_${artist.stableKey}_$index" },
                                    contentType = { _, _ -> "search_artist_card" }
                                ) { _, artist ->
                                    ArtistSearchCard(
                                        artist = artist,
                                        modifier = if (isReducedMotion) Modifier else Modifier.animateItem(placementSpec = MotionSpec.SpringSmoothIntOffset),
                                        onClick = {
                                            viewModel.startArtistRadio(artist.name, "")
                                            onDismiss()
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Albums Section
                    if ((activeFilter == GlobalSearchFilter.ALL || activeFilter == GlobalSearchFilter.ALBUMS) && searchState.matchingAlbums.isNotEmpty()) {
                        item(key = "header_albums", contentType = "section_header") {
                            SectionHeader(title = "ALBUMS (${searchState.matchingAlbums.size})")
                        }
                        item(key = "row_albums", contentType = "albums_row") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 2.dp)
                            ) {
                                itemsIndexed(
                                    items = searchState.matchingAlbums,
                                    key = { index, album -> "search_album_${album.stableKey}_$index" },
                                    contentType = { _, _ -> "search_album_card" }
                                ) { _, album ->
                                    AlbumSearchCard(
                                        album = album,
                                        modifier = if (isReducedMotion) Modifier else Modifier.animateItem(placementSpec = MotionSpec.SpringSmoothIntOffset),
                                        onClick = {
                                            album.tracks.firstOrNull()?.let { firstTrack ->
                                                viewModel.playTrack(firstTrack)
                                                onDismiss()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Tracks Section
                    if ((activeFilter == GlobalSearchFilter.ALL || activeFilter == GlobalSearchFilter.TRACKS) && searchState.matchingTracks.isNotEmpty()) {
                        item(key = "header_tracks", contentType = "section_header") {
                            SectionHeader(title = "TRACKS (${searchState.matchingTracks.size})")
                        }
                        itemsIndexed(
                            items = searchState.matchingTracks,
                            key = { index, track ->
                                if (track.id > 0L) "search_track_${track.id}_$index" else "search_track_${track.localFilePath.ifBlank { "${track.title}_${track.artist}" }}_$index"
                            },
                            contentType = { _, _ -> "search_track_row" }
                        ) { _, track ->
                            TrackSearchRow(
                                track = track,
                                modifier = if (isReducedMotion) Modifier else Modifier.animateItem(placementSpec = MotionSpec.SpringSmoothIntOffset),
                                onPlay = {
                                    viewModel.playTrack(track)
                                    onDismiss()
                                },
                                onPlayNext = {
                                    viewModel.playNextInQueue(track)
                                },
                                onInspectTags = {
                                    onDismiss()
                                    viewModel.openTagInspector(track)
                                }
                            )
                        }
                    }

                    // Bottom padding
                    item(key = "search_bottom_spacer", contentType = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(100.dp))
                    }
                }
            }
            }
        }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    // Same section-label voice as Home's HomeSectionTitle: small, tracked, secondary.
    // The search field is the page's primary title, so result headers stay quiet.
    Text(
        text = title,
        color = ObsidianTheme.colors.textSecondary,
        fontFamily = ObsidianTheme.displayFont,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(vertical = 4.dp, horizontal = 2.dp)
    )
}

@Composable
private fun ArtistSearchCard(
    artist: ArtistInfo,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Surface(
        onClick = onClick,
        shape = SearchCardShape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
        modifier = modifier
            .width(108.dp)
            .pressSpring(scaleDown = 0.95f, shape = SearchCardShape)
            .testTag("artist_card_${artist.name}")
    ) {
        Column(
            modifier = Modifier.padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .graphicsLayer {
                        shape = CircleShape
                        clip = true
                    }
                    .background(appColors.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(40.dp)
                )
            }
            Spacer(modifier = Modifier.height(7.dp))
            Text(
                text = artist.name,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${artist.tracks.size} tracks",
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AlbumSearchCard(
    album: AlbumInfo,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Surface(
        onClick = onClick,
        shape = SearchCardShape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
        modifier = modifier
            .width(140.dp)
            .pressSpring(scaleDown = 0.95f, shape = SearchCardShape)
            .testTag("album_card_${album.title}")
    ) {
        Column(modifier = Modifier.padding(2.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .graphicsLayer {
                        shape = SearchAlbumArtShape
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current))),
                contentAlignment = Alignment.Center
            ) {
                if (album.coverArtUrl.isNotBlank()) {
                    val context = LocalContext.current
                    val albumArtRequest = remember(context, album.coverArtUrl) {
                        ImageRequest.Builder(context)
                            .data(album.coverArtUrl)
                            .memoryCacheKey("search_album_${album.coverArtUrl}")
                            .size(256)
                            .precision(coil.size.Precision.INEXACT)
                            .allowRgb565(true)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = albumArtRequest,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Album,
                        contentDescription = null,
                        tint = appColors.goldAccent,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = album.title,
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = album.artist,
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TrackSearchRow(
    track: DownloadedTrack,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onInspectTags: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Surface(
        onClick = onPlay,
        shape = SearchTrackRowShape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .pressSpring(scaleDown = 0.97f, shape = SearchTrackRowShape)
            .testTag("search_track_row_${track.id}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        shape = SearchTrackArtShape
                        clip = true
                    }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)))
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), SearchTrackArtShape),
                contentAlignment = Alignment.Center
            ) {
                if (track.albumArtUrl.isNotBlank()) {
                    val context = LocalContext.current
                    val trackArtRequest = remember(context, track.id, track.albumArtUrl) {
                        ImageRequest.Builder(context)
                            .data(track.albumArtUrl)
                            .memoryCacheKey("search_track_${track.id}_${track.albumArtUrl}")
                            .size(128)
                            .precision(coil.size.Precision.INEXACT)
                            .allowRgb565(true)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = trackArtRequest,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = appColors.primary)
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(1.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${track.artist} • ${track.album}",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = track.format,
                        color = appColors.goldAccent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(appColors.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    tint = appColors.primary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun GlobalSearchEmptyState(
    onSuggestionClick: (String) -> Unit,
    onEnrichClick: () -> Unit
) {
    val appColors = ObsidianTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Quick Suggestions",
            color = appColors.textPrimary,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 17.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.3).sp
        )

        Spacer(modifier = Modifier.height(10.dp))

        val suggestions = remember { listOf("FLAC", "Hi-Res", "Lossless", "Rock", "Pop", "Jazz", "Electronic") }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(
                items = suggestions,
                key = { it },
                contentType = { "search_suggestion" }
            ) { tag ->
                Surface(
                    onClick = { onSuggestionClick(tag) },
                    shape = SearchFilterChipShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassAlphaFor(DesignTokens.Alpha.glassStrong, LocalGlassIntensity.current)),
                    border = BorderStroke(
                        0.75.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.pressSpring(scaleDown = 0.94f, shape = SearchFilterChipShape)
                ) {
                    Text(
                        text = tag,
                        color = appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Auto-Enrich Callout
        Surface(
            onClick = onEnrichClick,
            shape = SearchCardShape,
            color = appColors.primary.copy(alpha = 0.10f),
            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.28f)),
            modifier = Modifier
                .fillMaxWidth()
                .pressSpring(scaleDown = 0.97f, shape = SearchCardShape)
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Identify Missing Library Tags",
                        color = appColors.textPrimary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = "Scan audio acoustic peaks to fix unknown artists and fetch Hi-Res covers.",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
        }
    }
}
