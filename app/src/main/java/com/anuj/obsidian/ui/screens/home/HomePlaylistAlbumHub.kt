package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.remote.OnlinePlaylist
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

private val HubShelfTabs = listOf("Top", "Mine", "Albums")

private data class HubEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val iconTint: Color,
    val artworkModel: Any? = null,
    val onClick: () -> Unit
)

/**
 * Home shelf with its own in-tab selector so Top chart playlists, the user's playlists and
 * library albums can be browsed and played without leaving Home.
 */
@Composable
internal fun HomePlaylistAlbumHub(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    var shelfTab by rememberSaveable { mutableStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Playlists & Albums",
                color = appColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.55).sp
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubShelfTabs.forEachIndexed { index, label ->
                val selected = shelfTab == index
                Surface(
                    shape = CircleShape,
                    color = if (selected) appColors.primary.copy(alpha = 0.20f) else appColors.surfaceCard,
                    border = BorderStroke(
                        0.75.dp,
                        if (selected) appColors.primary.copy(alpha = 0.45f) else appColors.surfaceBorder.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .pressSpring(scaleDown = 0.94f, shape = CircleShape)
                        .clickable { shelfTab = index }
                ) {
                    Text(
                        text = label,
                        color = if (selected) appColors.primary else appColors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (shelfTab) {
            0 -> {
                val entries = remember(appColors) {
                    OnlinePlaylistCatalog.featured.map { playlist: OnlinePlaylist ->
                        HubEntry(
                            id = playlist.id,
                            title = playlist.title,
                            subtitle = listOf(playlist.provider, playlist.owner)
                                .filter { it.isNotBlank() }
                                .joinToString(" • "),
                            icon = Icons.Default.Public,
                            iconTint = appColors.primary,
                            onClick = { viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false) }
                        )
                    }
                }
                HubEntryRow(entries = entries, appColors = appColors, emptyText = "No chart playlists available")
            }
            1 -> {
                val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                val entries = remember(playlists, appColors) {
                    playlists.map { playlist: Playlist ->
                        HubEntry(
                            id = "pl_${playlist.id}",
                            title = playlist.name,
                            subtitle = playlist.description.ifBlank { "Your playlist" },
                            icon = Icons.AutoMirrored.Filled.QueueMusic,
                            iconTint = appColors.primary,
                            onClick = { viewModel.playPlaylist(playlist.id) }
                        )
                    }
                }
                HubEntryRow(entries = entries, appColors = appColors, emptyText = "No playlists yet")
            }
            else -> {
                val albums by viewModel.libraryAlbums.collectAsStateWithLifecycle()
                val entries = remember(albums, appColors) {
                    albums.map { album: AlbumInfo ->
                        HubEntry(
                            id = album.stableKey,
                            title = album.title,
                            subtitle = album.artist,
                            icon = Icons.Default.Album,
                            iconTint = appColors.secondary,
                            artworkModel = album.primaryArtTrack ?: album.coverArtUrl.takeIf { it.isNotBlank() },
                            onClick = {
                                album.tracks.firstOrNull()?.let { first ->
                                    viewModel.playTrackFromList(first, album.tracks)
                                }
                            }
                        )
                    }
                }
                HubEntryRow(entries = entries, appColors = appColors, emptyText = "No albums yet")
            }
        }
    }
}

@Composable
private fun HubEntryRow(
    entries: List<HubEntry>,
    appColors: AppThemePalette,
    emptyText: String
) {
    if (entries.isEmpty()) {
        Text(
            text = emptyText,
            color = appColors.textMuted,
            fontSize = 12.5.sp,
            modifier = Modifier.padding(vertical = 10.dp)
        )
        return
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(end = 24.dp)
    ) {
        items(items = entries, key = { it.id }) { entry ->
            HubEntryCard(entry = entry, appColors = appColors)
        }
    }
}

@Composable
private fun HubEntryCard(
    entry: HubEntry,
    appColors: AppThemePalette
) {
    val context = LocalContext.current
    Surface(
        shape = ObsidianShapes.Dp16,
        color = appColors.surfaceCard,
        border = BorderStroke(0.75.dp, appColors.surfaceBorder.copy(alpha = 0.55f)),
        modifier = Modifier
            .width(176.dp)
            .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp16)
            .clickable(onClick = entry.onClick)
    ) {
        Row(
            modifier = Modifier.padding(9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(ObsidianShapes.Dp10)
                    .background(appColors.surfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = entry.icon,
                    contentDescription = null,
                    tint = entry.iconTint.copy(alpha = 0.75f),
                    modifier = Modifier.size(19.dp)
                )
                val artwork = entry.artworkModel
                if (artwork != null) {
                    val request = remember(entry.id, artwork) {
                        ImageRequest.Builder(context)
                            .data(artwork)
                            .memoryCacheKey("home_hub_${entry.id}")
                            .size(160)
                            .precision(coil.size.Precision.INEXACT)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = entry.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Spacer(modifier = Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    color = appColors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = entry.subtitle,
                    color = appColors.textSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
