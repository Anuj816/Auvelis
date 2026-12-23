package com.anuj.obsidian.ui.screens

import androidx.compose.material3.MaterialTheme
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
import androidx.compose.foundation.lazy.LazyListScope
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
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

private val HubShelfTabs = listOf("Top", "Mine", "Albums")

/**
 * Home shelf with its own in-tab selector so Top chart playlists, the user's playlists and
 * library albums can be browsed and played without leaving Home.
 *
 * Rows are keyed on the source models and each card is built only when it is composed, so a
 * 600-album library costs nothing until the Albums tab is scrolled.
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
            .padding(bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier.padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            HomeSectionTitle(text = "Playlists & Albums")
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubShelfTabs.forEachIndexed { index, label ->
                val selected = shelfTab == index
                Surface(
                    shape = CircleShape,
                    color = if (selected) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(
                        0.75.dp,
                        if (selected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .pressSpring(scaleDown = 0.94f, shape = CircleShape)
                        .clickable { shelfTab = index }
                ) {
                    Text(
                        text = label,
                        color = if (selected) appColors.primary else appColors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (shelfTab) {
            0 -> HubShelfRow {
                items(OnlinePlaylistCatalog.featured, key = { "top_${it.id}" }) { playlist ->
                    HubEntryCard(
                        title = playlist.title,
                        subtitle = listOf(playlist.provider, playlist.owner)
                            .filter { it.isNotBlank() }
                            .joinToString(" • "),
                        icon = Icons.Default.Public,
                        iconTint = appColors.primary,
                        appColors = appColors,
                        onClick = { viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false) }
                    )
                }
            }
            1 -> {
                val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                if (playlists.isEmpty()) {
                    HubEmptyText("No playlists yet", appColors)
                } else {
                    HubShelfRow {
                        items(playlists, key = { "pl_${it.id}" }) { playlist ->
                            HubEntryCard(
                                title = playlist.name,
                                subtitle = playlist.description.ifBlank { "Your playlist" },
                                icon = Icons.AutoMirrored.Filled.QueueMusic,
                                iconTint = appColors.primary,
                                appColors = appColors,
                                onClick = { viewModel.playPlaylist(playlist.id) }
                            )
                        }
                    }
                }
            }
            else -> {
                val albums by viewModel.libraryAlbums.collectAsStateWithLifecycle()
                if (albums.isEmpty()) {
                    HubEmptyText("No albums yet", appColors)
                } else {
                    HubShelfRow {
                        items(albums, key = { "album_${it.stableKey}" }) { album ->
                            HubEntryCard(
                                title = album.title,
                                subtitle = album.artist,
                                icon = Icons.Default.Album,
                                iconTint = appColors.secondary,
                                artworkModel = album.primaryArtTrack ?: album.coverArtUrl.takeIf { it.isNotBlank() },
                                artworkKey = album.stableKey,
                                appColors = appColors,
                                onClick = {
                                    album.tracks.firstOrNull()?.let { first ->
                                        viewModel.playTrackFromList(first, album.tracks)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HubShelfRow(content: LazyListScope.() -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(end = 24.dp),
        content = content
    )
}

@Composable
private fun HubEmptyText(label: String, appColors: AppThemePalette) {
    // Same quiet glass strip as the other Home shelves' empty rows.
    Surface(
        shape = ObsidianShapes.Dp12,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun HubEntryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color,
    appColors: AppThemePalette,
    artworkModel: Any? = null,
    artworkKey: String = title,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Surface(
        shape = ObsidianShapes.Dp20,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .width(182.dp)
            .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(ObsidianShapes.Dp10)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint.copy(alpha = 0.75f),
                    modifier = Modifier.size(19.dp)
                )
                if (artworkModel != null) {
                    val request = remember(artworkKey, artworkModel) {
                        ImageRequest.Builder(context)
                            .data(artworkModel)
                            .memoryCacheKey("home_hub_$artworkKey")
                            .size(160)
                            .precision(coil.size.Precision.INEXACT)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = appColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
