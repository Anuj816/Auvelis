package com.anuj.obsidian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.remote.OnlinePlaylist
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.delay

private val OnlinePlaylistCardShape = ObsidianShapes.Dp14

/**
 * Dedicated Library tab for online playlists: curated featured charts, public playlist search
 * and a direct link field, all playing back through the in-app resolver.
 */
@Composable
internal fun LibraryOnlinePlaylistsTab(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val colorScheme = MaterialTheme.colorScheme
    val isResolvingLink by viewModel.isSearching.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<OnlinePlaylist>>(emptyList()) }
    var isSearchingPlaylists by remember { mutableStateOf(false) }
    var linkInput by remember { mutableStateOf("") }
    var chartPlaylists by remember { mutableStateOf<List<OnlinePlaylist>>(emptyList()) }

    LaunchedEffect(Unit) {
        chartPlaylists = OnlinePlaylistCatalog.browseCharts()
    }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) {
            results = emptyList()
            isSearchingPlaylists = false
            return@LaunchedEffect
        }
        delay(350)
        isSearchingPlaylists = true
        try {
            results = OnlinePlaylistCatalog.search(clean)
        } finally {
            isSearchingPlaylists = false
        }
    }

    val inputColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = appColors.primary,
        unfocusedBorderColor = colorScheme.outlineVariant.copy(alpha = 0.55f),
        focusedTextColor = appColors.textPrimary,
        unfocusedTextColor = appColors.textPrimary,
        focusedContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        unfocusedContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
    )
    val showingSearch = query.trim().length >= 2
    val playlists = if (showingSearch) results else OnlinePlaylistCatalog.featured
    val canSubmitLink = linkInput.isNotBlank() && !isResolvingLink

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("library_online_playlists_tab"),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "online_playlists_intro") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Online Playlists",
                    color = appColors.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Stream curated charts and public playlists inside Auvelis.",
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp
                )
            }
        }

        item(key = "online_playlists_search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text("Search playlists", color = appColors.textMuted, fontSize = 13.sp)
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
                    if (query.isNotBlank()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear playlist search",
                                tint = appColors.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = ObsidianShapes.Dp18,
                colors = inputColors,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("online_playlist_search_input")
            )
        }

        item(key = "online_playlists_link") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = linkInput,
                    onValueChange = { linkInput = it },
                    placeholder = {
                        Text("Paste playlist link", color = appColors.textMuted, fontSize = 13.sp)
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                            contentDescription = null,
                            tint = appColors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    singleLine = true,
                    shape = ObsidianShapes.Dp18,
                    colors = inputColors,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("online_playlist_url_input")
                )
                Surface(
                    onClick = {
                        val link = linkInput.trim()
                        if (link.isNotEmpty()) {
                            linkInput = ""
                            viewModel.importAndPlayPlaylistUrl(link, shuffle = false)
                        }
                    },
                    enabled = canSubmitLink,
                    shape = ObsidianShapes.Dp14,
                    color = if (canSubmitLink) {
                        appColors.primary.copy(alpha = 0.16f)
                    } else {
                        colorScheme.surfaceContainerHigh.copy(alpha = 0.62f)
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (canSubmitLink) {
                            appColors.primary.copy(alpha = 0.30f)
                        } else {
                            colorScheme.outlineVariant.copy(alpha = 0.35f)
                        }
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 64.dp, minHeight = 56.dp)
                        .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp14)
                        .testTag("online_playlist_url_play")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = if (canSubmitLink) "Play playlist link" else "Play playlist link disabled",
                            tint = if (canSubmitLink) appColors.primary else appColors.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        if (isResolvingLink) {
            item(key = "online_playlists_resolving") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = appColors.primary,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "Loading playlist…",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        item(key = "online_playlists_section") {
            Text(
                text = if (showingSearch) "Search Results" else "Featured Playlists",
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            )
        }

        when {
            isSearchingPlaylists -> {
                item(key = "online_playlists_searching") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = appColors.primary,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Searching playlists…",
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
            playlists.isEmpty() -> {
                item(key = "online_playlists_empty") {
                    Text(
                        text = "No playlists found",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
            else -> {
                items(
                    items = playlists,
                    key = { playlist -> "${if (showingSearch) "search" else "featured"}_${playlist.id}" }
                ) { playlist ->
                    OnlinePlaylistCard(
                        playlist = playlist,
                        appColors = appColors,
                        enabled = !isResolvingLink,
                        onClick = {
                            viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false)
                        }
                    )
                }
            }
        }

        if (!showingSearch && chartPlaylists.isNotEmpty()) {
            item(key = "online_playlists_chart_header") {
                Text(
                    text = "Top Playlists",
                    color = appColors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                )
            }
            items(
                items = chartPlaylists,
                key = { playlist -> "chart_${playlist.id}" }
            ) { playlist ->
                OnlinePlaylistCard(
                    playlist = playlist,
                    appColors = appColors,
                    enabled = !isResolvingLink,
                    onClick = {
                        viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false)
                    }
                )
            }
        }

        if (!showingSearch) {
            item(key = "online_playlists_hint") {
                Text(
                    text = "Search above for public Deezer playlists, or paste any playlist link to stream it in Auvelis.",
                    color = appColors.textMuted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun OnlinePlaylistCard(
    playlist: OnlinePlaylist,
    appColors: AppThemePalette,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val subtitle = remember(playlist.provider, playlist.owner, playlist.trackCount) {
        listOfNotNull(
            playlist.provider.takeIf { it.isNotBlank() },
            playlist.owner.takeIf { it.isNotBlank() },
            playlist.trackCount.takeIf { it > 0 }?.let { "$it tracks" }
        ).joinToString(" • ")
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = OnlinePlaylistCardShape,
        color = colorScheme.surfaceContainerHigh.copy(alpha = if (enabled) 0.82f else 0.55f),
        border = BorderStroke(0.75.dp, colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .pressSpring(scaleDown = 0.97f, shape = OnlinePlaylistCardShape)
            .testTag("online_playlist_item_${playlist.id}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .graphicsLayer {
                        shape = CircleShape
                        clip = true
                    }
                    .background(appColors.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.title,
                    color = appColors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Play ${playlist.title}",
                tint = if (enabled) appColors.primary else appColors.textMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
