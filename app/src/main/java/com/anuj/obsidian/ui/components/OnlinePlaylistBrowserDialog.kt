package com.anuj.obsidian.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.remote.OnlinePlaylist
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.delay
import com.anuj.obsidian.ui.components.mornye.MornyeAlertDialog
import com.anuj.obsidian.ui.components.mornye.MornyeTextField
import com.anuj.obsidian.ui.components.mornye.MornyeTextButton
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeSurface

/**
 * In-app playlist browser: featured YouTube Music charts plus a public Deezer playlist search.
 * Selecting one hands its ordinary playlist URL to the existing in-app resolver, so playback
 * never leaves Auvelis for another music app.
 */
@Composable
internal fun OnlinePlaylistBrowserDialog(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<OnlinePlaylist>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) {
            results = emptyList()
            isSearching = false
            return@LaunchedEffect
        }
        delay(350)
        isSearching = true
        results = OnlinePlaylistCatalog.search(clean)
        isSearching = false
    }

    fun play(playlist: OnlinePlaylist) {
        viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false)
        onDismiss()
    }

    MornyeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.AutoMirrored.Filled.PlaylistPlay,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Play Playlists", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MornyeTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search playlists", fontSize = 12.sp, color = appColors.textMuted) },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = appColors.surfaceBorder,
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = appColors.surfaceCard,
                        unfocusedContainerColor = appColors.surfaceCard
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                when {
                    query.trim().length < 2 -> {
                        Text("Featured", color = appColors.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        OnlinePlaylistCatalog.featured.forEach { playlist ->
                            OnlinePlaylistRow(playlist = playlist, appColors = appColors) { play(playlist) }
                        }
                    }
                    isSearching -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeCircularProgress(modifier = Modifier.size(16.dp), color = appColors.primary, strokeWidth = 2.dp)
                        Text("Searching…", color = appColors.textSecondary, fontSize = 12.sp)
                    }
                    results.isEmpty() -> Text("No playlists found", color = appColors.textSecondary, fontSize = 12.sp)
                    else -> LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(results, key = { it.id }) { playlist ->
                            OnlinePlaylistRow(
                                playlist = playlist,
                                appColors = appColors,
                                modifier = Modifier.animateItem()
                            ) { play(playlist) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            MornyeTextButton(onClick = onDismiss) {
                Text("Close", color = appColors.textSecondary)
            }
        },
        containerColor = appColors.surfaceElevated,
        shape = ObsidianShapes.Dp18
    )
}

@Composable
private fun OnlinePlaylistRow(
    playlist: OnlinePlaylist,
    appColors: AppThemePalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val subtitle = listOfNotNull(
        playlist.provider.takeIf { it.isNotBlank() },
        playlist.trackCount.takeIf { it > 0 }?.let { "$it tracks" },
        playlist.owner.takeIf { it.isNotBlank() }
    ).joinToString(" • ")
    MornyeSurface(
        color = appColors.surfaceCard,
        shape = ObsidianShapes.Dp14,
        modifier = modifier
            .fillMaxWidth()
            .pressSpring(scaleDown = 0.97f)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.MusicNote,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    playlist.title,
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = appColors.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = "Play",
                tint = appColors.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
