package com.anuj.obsidian.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.border
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistEntry
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.ObsidianEmptyState
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.viewmodel.YouTubePlaylistBrowser
import com.anuj.obsidian.ui.viewmodel.YouTubePlaylistUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// SimpleDateFormat is not thread-safe, so one formatter per thread instead of per header draw.
private val playlistDateFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
}

/**
 * Full-screen in-app YouTube playlist browser. Purely a browsing surface: it only calls back into
 * playback when the user presses Play all / Shuffle / Queue or taps a track row.
 */
@Composable
internal fun YouTubePlaylistDetailHost(
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    val state by YouTubePlaylistBrowser.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.isOpen) { YouTubePlaylistBrowser.close() }
    AnimatedVisibility(
        visible = state.isOpen,
        enter = MotionSpec.NavEnterSlide,
        exit = MotionSpec.NavExitSlide,
        modifier = modifier
    ) {
        YouTubePlaylistDetailScreen(
            state = state,
            appColors = appColors,
            onBack = YouTubePlaylistBrowser::close,
            onRetry = YouTubePlaylistBrowser::retry,
            onLoadMore = YouTubePlaylistBrowser::loadMore,
            onFilterChange = YouTubePlaylistBrowser::setFilter,
            onPlayAll = YouTubePlaylistBrowser::playAll,
            onShuffle = YouTubePlaylistBrowser::shuffle,
            onAddToQueue = YouTubePlaylistBrowser::addToQueue,
            onPlayEntry = YouTubePlaylistBrowser::playEntry,
            onAddEntryToQueue = YouTubePlaylistBrowser::addEntryToQueue,
            onResolveEntry = YouTubePlaylistBrowser::resolveEntry
        )
    }
}

@Composable
internal fun YouTubePlaylistDetailScreen(
    state: YouTubePlaylistUiState,
    appColors: AppThemePalette,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onFilterChange: (String) -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayEntry: (YouTubePlaylistEntry) -> Unit,
    onAddEntryToQueue: (YouTubePlaylistEntry) -> Unit,
    onResolveEntry: (YouTubePlaylistEntry) -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val visible = state.visibleEntries
    val hasPlayable = state.availableEntries.isNotEmpty()
    var descriptionExpanded by remember(state.playlistId) { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            // Keep every gesture inside the browser: dead zones must not reach the app underneath.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
            .testTag("youtube_playlist_screen"),
        color = appColors.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("youtube_playlist_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = appColors.textPrimary
                    )
                }
                Text(
                    text = "Playlist",
                    color = appColors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.weight(1f))
                if (state.isRefreshing || state.isPreparingPlayback) {
                    ObsidianLoadingSpinner(
                        size = 16.dp,
                        color = appColors.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("youtube_playlist_tracks"),
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                item(key = "playlist_header") {
                    PlaylistHeader(
                        state = state,
                        appColors = appColors,
                        descriptionExpanded = descriptionExpanded,
                        onToggleDescription = { descriptionExpanded = !descriptionExpanded }
                    )
                }

                item(key = "playlist_actions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PlaylistActionButton(
                            label = "Play all",
                            icon = Icons.Default.PlayArrow,
                            enabled = hasPlayable && !state.isPreparingPlayback,
                            onClick = onPlayAll,
                            appColors = appColors,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("youtube_playlist_play_all")
                        )
                        PlaylistActionButton(
                            label = "Shuffle",
                            icon = Icons.Default.Shuffle,
                            enabled = hasPlayable && !state.isPreparingPlayback,
                            onClick = onShuffle,
                            appColors = appColors,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("youtube_playlist_shuffle")
                        )
                        PlaylistActionButton(
                            label = "Queue",
                            icon = Icons.Default.Add,
                            enabled = hasPlayable && !state.isPreparingPlayback,
                            onClick = onAddToQueue,
                            appColors = appColors,
                            modifier = Modifier
                                .weight(0.8f)
                                .testTag("youtube_playlist_add_queue")
                        )
                    }
                }

                item(key = "playlist_filter") {
                    OutlinedTextField(
                        value = state.filterQuery,
                        onValueChange = onFilterChange,
                        placeholder = {
                            Text("Filter tracks", color = appColors.textMuted, fontSize = 13.sp)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (state.filterQuery.isNotBlank()) {
                                IconButton(onClick = { onFilterChange("") }) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "Clear filter",
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = ObsidianShapes.Dp18,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = appColors.primary,
                            unfocusedBorderColor = colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = appColors.textPrimary,
                            unfocusedTextColor = appColors.textPrimary,
                            focusedContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                            unfocusedContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("youtube_playlist_filter")
                    )
                }

                if (state.errorMessage != null) {
                    item(key = "playlist_error") {
                        Surface(
                            color = colorScheme.errorContainer.copy(alpha = 0.55f),
                            shape = ObsidianShapes.Dp12,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("youtube_playlist_error")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = state.errorMessage.orEmpty(),
                                    color = colorScheme.onErrorContainer,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (state.canRetry) {
                                    TextButton(onClick = onRetry) {
                                        Text("Retry", color = appColors.primary, fontSize = 11.5.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                when {
                    state.isInitialLoading && state.entries.isEmpty() -> {
                        item(key = "playlist_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                ObsidianLoadingSpinner(size = 24.dp)
                            }
                        }
                    }
                    state.isEmpty && state.entries.isEmpty() -> {
                        item(key = "playlist_empty") {
                            ObsidianEmptyState(
                                icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                                title = "This playlist is empty",
                                subtitle = "YouTube returned no tracks for this playlist.",
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)
                            )
                        }
                    }
                    visible.isEmpty() && state.filterQuery.isNotBlank() -> {
                        item(key = "playlist_no_matches") {
                            ObsidianEmptyState(
                                icon = Icons.Default.Search,
                                title = "No matching tracks",
                                subtitle = "Nothing in this playlist matches \"${state.filterQuery.trim()}\".",
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)
                            )
                        }
                    }
                    else -> {
                        items(items = visible, key = { it.stableKey }) { entry ->
                            PlaylistEntryRow(
                                entry = entry,
                                isHighlighted = entry.track.videoId.isNotBlank() &&
                                    entry.track.videoId == state.highlightVideoId,
                                appColors = appColors,
                                onPlay = { onPlayEntry(entry) },
                                onAddToQueue = { onAddEntryToQueue(entry) },
                                onResolve = { onResolveEntry(entry) }
                            )
                        }
                    }
                }

                if (state.hasMore && visible.isNotEmpty() && state.filterQuery.isBlank()) {
                    item(key = "playlist_load_more") {
                        LaunchedEffect(state.entries.size) { onLoadMore() }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.isLoadingMore) {
                                ObsidianLoadingSpinner(size = 20.dp)
                            } else {
                                Text(
                                    text = "Scroll for more tracks",
                                    color = appColors.textMuted,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                }

                if (state.hasMore && state.filterQuery.isNotBlank()) {
                    item(key = "playlist_filter_load_more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(
                                onClick = onLoadMore,
                                enabled = !state.isLoadingMore
                            ) {
                                Text(
                                    text = if (state.isLoadingMore) "Loading…" else "Load more tracks to search deeper",
                                    color = appColors.primary,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistHeader(
    state: YouTubePlaylistUiState,
    appColors: AppThemePalette,
    descriptionExpanded: Boolean,
    onToggleDescription: () -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .clip(ObsidianShapes.Dp16)
                    .background(appColors.surfaceCard)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp16),
                contentAlignment = Alignment.Center
            ) {
                if (state.thumbnailUrl.isNotBlank()) {
                    val context = LocalContext.current
                    val thumbnailModel = remember(state.thumbnailUrl, context) {
                        ImageRequest.Builder(context)
                            .data(state.thumbnailUrl)
                            .memoryCacheKey("yt_playlist_thumb_${state.thumbnailUrl.hashCode()}")
                            .size(320)
                            .precision(Precision.INEXACT)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = thumbnailModel,
                        contentDescription = state.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = null,
                        tint = appColors.primary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.title.ifBlank { "YouTube Playlist" },
                    color = appColors.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.channel.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = state.channel,
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MetaPill(
                        text = if (state.totalTrackCount > state.entries.size) {
                            "${state.entries.size} of ${state.totalTrackCount} tracks"
                        } else {
                            "${state.entries.size} track${if (state.entries.size == 1) "" else "s"}"
                        },
                        appColors = appColors
                    )
                    MetaPill(text = state.providerLabel, appColors = appColors)
                }
                val updated = formatPlaylistUpdated(state.lastUpdatedEpochSeconds)
                if (updated.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Updated $updated",
                        color = appColors.textMuted,
                        fontSize = 10.sp
                    )
                }
            }
        }
        if (state.description.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = state.description,
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = if (descriptionExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { onToggleDescription() }
            )
        }
    }
}

@Composable
private fun MetaPill(text: String, appColors: AppThemePalette) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassSoft),
        border = BorderStroke(
            0.75.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        ),
        shape = ObsidianShapes.Dp8
    ) {
        Text(
            text = text,
            color = appColors.textSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PlaylistActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = ObsidianShapes.Dp14,
        color = if (enabled) appColors.primary.copy(alpha = 0.16f) else appColors.surfaceCard,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp14)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) appColors.primary else appColors.textMuted,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                color = if (enabled) appColors.textPrimary else appColors.textMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PlaylistEntryRow(
    entry: YouTubePlaylistEntry,
    isHighlighted: Boolean,
    appColors: AppThemePalette,
    onPlay: () -> Unit,
    onAddToQueue: () -> Unit,
    onResolve: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val playable = entry.isPlayable
    // Resolve only when the row is actually on screen; the shared resolver bounds concurrency
    // and caches misses, so scrolling never fans out over the whole playlist.
    LaunchedEffect(entry.stableKey, entry.alternate != null) {
        if (!entry.isAvailable && entry.alternate == null) onResolve()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    isHighlighted -> appColors.primary.copy(alpha = 0.10f)
                    else -> Color.Transparent
                }
            )
            .pressSpring(scaleDown = 0.98f)
            .clickable(enabled = playable, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("youtube_playlist_row_${entry.stableKey}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.position.toString(),
            color = appColors.textMuted,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = 10.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.width(24.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(ObsidianShapes.Dp8)
                .background(appColors.surfaceCard)
                .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), ObsidianShapes.Dp8),
            contentAlignment = Alignment.Center
        ) {
            if (entry.track.thumbnailUrl.isNotBlank()) {
                val context = LocalContext.current
                val thumbnailModel = remember(entry.track.thumbnailUrl, context) {
                    ImageRequest.Builder(context)
                        .data(entry.track.thumbnailUrl)
                        .memoryCacheKey("yt_playlist_row_${entry.track.thumbnailUrl.hashCode()}")
                        .size(128)
                        .precision(Precision.INEXACT)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = thumbnailModel,
                    contentDescription = entry.displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = appColors.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.displayTitle,
                color = if (playable) appColors.textPrimary else appColors.textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.displayArtist.ifBlank { "Unknown artist" },
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Native availability is untouched: a dead row shows its reason unless the same
                // song was found elsewhere, in which case it shows that provider honestly.
                val alternate = entry.alternate
                val statusLabel = when {
                    entry.isAvailable -> ""
                    alternate != null -> alternate.providerLabel
                    else -> entry.unavailableReason
                }
                if (statusLabel.isNotBlank()) {
                    Text(
                        text = " • $statusLabel",
                        color = appColors.textMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = formatDuration(entry.track.durationSeconds),
            color = appColors.textMuted,
            fontSize = 10.sp
        )
        Box {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier
                    .size(32.dp)
                    .testTag("youtube_playlist_more_${entry.stableKey}")
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "More actions",
                    tint = appColors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                // One menu surface language across the app.
                shape = ObsidianShapes.Dp14,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    .copy(alpha = DesignTokens.Alpha.glassStrong),
                tonalElevation = 0.dp,
                shadowElevation = 8.dp
            ) {
                DropdownMenuItem(
                    text = { Text("Play now", fontSize = 13.sp) },
                    enabled = playable,
                    onClick = {
                        menuOpen = false
                        onPlay()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Add to queue", fontSize = 13.sp) },
                    enabled = playable,
                    onClick = {
                        menuOpen = false
                        onAddToQueue()
                    }
                )
            }
        }
    }
}

private fun formatPlaylistUpdated(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return ""
    return runCatching {
        playlistDateFormat.get()?.format(Date(epochSeconds * 1000L))
    }.getOrNull().orEmpty()
}
