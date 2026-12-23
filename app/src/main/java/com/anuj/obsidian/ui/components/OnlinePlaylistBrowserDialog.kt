package com.anuj.obsidian.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.data.remote.OnlinePlaylist
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import kotlinx.coroutines.delay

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

    AlertDialog(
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
                Text("Play Playlists", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search playlists", fontSize = DesignTokens.Type.caption, color = appColors.textMuted) },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp))
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                when {
                    query.trim().length < 2 -> {
                        Text("Featured", color = appColors.textSecondary, fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.SemiBold)
                        OnlinePlaylistCatalog.featured.forEach { playlist ->
                            OnlinePlaylistRow(playlist = playlist, appColors = appColors) { play(playlist) }
                        }
                    }
                    isSearching -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ObsidianLoadingSpinner(size = 16.dp, color = appColors.primary, strokeWidth = 2.dp)
                        Text("Searching…", color = appColors.textSecondary, fontSize = DesignTokens.Type.caption)
                    }
                    results.isEmpty() -> Text("No playlists found", color = appColors.textSecondary, fontSize = DesignTokens.Type.caption)
                    else -> LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(results, key = { it.id }) { playlist ->
                            OnlinePlaylistRow(playlist = playlist, appColors = appColors) { play(playlist) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = appColors.textSecondary)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        shape = ObsidianShapes.Dialog
    )
}

@Composable
private fun OnlinePlaylistRow(
    playlist: OnlinePlaylist,
    appColors: AppThemePalette,
    onClick: () -> Unit
) {
    val subtitle = listOfNotNull(
        playlist.provider.takeIf { it.isNotBlank() },
        playlist.trackCount.takeIf { it > 0 }?.let { "$it tracks" },
        playlist.owner.takeIf { it.isNotBlank() }
    ).joinToString(" • ")
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.48f),
        shape = ObsidianShapes.Dp14,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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
                    fontSize = DesignTokens.Type.body,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.caption,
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
