package com.anuj.obsidian.ui.screens

import androidx.compose.material3.MaterialTheme
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import com.anuj.obsidian.ui.components.mornye.MornyeActionSheet
import com.anuj.obsidian.ui.components.mornye.MornyeSheetAction
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.repository.RuleField
import com.anuj.obsidian.data.repository.RuleOp
import com.anuj.obsidian.data.repository.SmartPlaylistEngine
import com.anuj.obsidian.data.repository.SmartPlaylistRule
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.DirectoryFolderBrowserSheet
import com.anuj.obsidian.ui.components.LibraryIntegrityDoctorSheet
import com.anuj.obsidian.ui.components.OnlinePlaylistBrowserDialog
import com.anuj.obsidian.ui.components.ObsidianRewindSheet
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ErrorRed
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

private val SAFE_M3U_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryModalsHost(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    showRewindSheet: Boolean,
    onDismissRewind: () -> Unit,
    showFolderTreeSheet: Boolean,
    onDismissFolderTree: () -> Unit,
    showLibraryDoctorSheet: Boolean,
    onDismissLibraryDoctor: () -> Unit,
    showCreatePlaylistDialog: Boolean,
    onDismissCreatePlaylist: () -> Unit,
    showImportPlaylistDialog: Boolean,
    onDismissImportPlaylist: () -> Unit,
    activeOptionsTrack: DownloadedTrack?,
    onDismissOptionsTrack: () -> Unit,
    onViewAlbumFromTrack: (AlbumInfo) -> Unit,
    onViewArtistFromTrack: (ArtistInfo) -> Unit,
    playlistPickerTracks: List<DownloadedTrack>,
    onOpenPlaylistPicker: (List<DownloadedTrack>) -> Unit,
    onDismissPlaylistPicker: () -> Unit,
    isSelectionMode: Boolean,
    onExitSelectionMode: () -> Unit
) {
    val context = LocalContext.current
    if (showRewindSheet) {
        val rewindTracks by viewModel.tracks.collectAsStateWithLifecycle()
        ObsidianRewindSheet(
            libraryTracks = rewindTracks,
            onDismiss = onDismissRewind
        )
    }

    if (showFolderTreeSheet) {
        val folderSheetTracks by viewModel.tracks.collectAsStateWithLifecycle()
        DirectoryFolderBrowserSheet(
            libraryTracks = folderSheetTracks,
            onPlayFolderQueue = { folderTracks, startIndex ->
                val target = folderTracks.getOrNull(startIndex) ?: folderTracks.firstOrNull()
                if (target != null) {
                    viewModel.playTrackFromList(target, folderTracks)
                }
            },
            onDismiss = onDismissFolderTree
        )
    }

    if (showLibraryDoctorSheet) {
        val doctorTracks by viewModel.tracks.collectAsStateWithLifecycle()
        LibraryIntegrityDoctorSheet(
            libraryTracks = doctorTracks,
            onBatchHealTracks = { healedTracks, fetchLyrics ->
                viewModel.batchHealTracksFromDoctor(healedTracks, fetchLyrics)
            },
            onExecuteDuplicatePurge = { plan ->
                viewModel.executeDuplicatePurgePlan(plan)
            },
            onPlayTrack = { track ->
                viewModel.playTrackFromList(track, doctorTracks)
            },
            onDismiss = onDismissLibraryDoctor
        )
    }

    if (showCreatePlaylistDialog) {
        var newPlaylistName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismissCreatePlaylist,
            title = { Text("New Playlist", color = appColors.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("Playlist Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            viewModel.createPlaylist(newPlaylistName.trim())
                            onDismissCreatePlaylist()
                        }
                    }
                ) {
                    Text("Create", color = appColors.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCreatePlaylist) {
                    Text("Cancel", color = appColors.textSecondary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        )
    }

    if (showImportPlaylistDialog) {
        var playlistUrlInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismissImportPlaylist,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Play Whole Playlist", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Paste any playlist URL to play the entire playlist seamlessly.",
                        color = appColors.textSecondary,
                        fontSize = DesignTokens.Type.body
                    )
                    OutlinedTextField(
                        value = playlistUrlInput,
                        onValueChange = { playlistUrlInput = it },
                        placeholder = { Text("https://...", fontSize = DesignTokens.Type.caption, color = appColors.textMuted) },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val clip = runCatching {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        if (clipboard != null && clipboard.hasPrimaryClip()) {
                                            val primary = clipboard.primaryClip
                                            if (primary != null && primary.itemCount > 0) {
                                                primary.getItemAt(0)?.coerceToText(context)?.toString()
                                            } else null
                                        } else null
                                    }.getOrNull()
                                    if (!clip.isNullOrBlank()) playlistUrlInput = clip.trim()
                                }
                            ) {
                                Icon(Icons.Default.ContentPaste, contentDescription = "Paste", tint = appColors.primary, modifier = Modifier.size(18.dp))
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = appColors.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            focusedTextColor = appColors.textPrimary,
                            unfocusedTextColor = appColors.textPrimary,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (playlistUrlInput.isNotBlank()) {
                                viewModel.importAndPlayPlaylistUrl(playlistUrlInput.trim(), shuffle = true)
                                onDismissImportPlaylist()
                            }
                        },
                        enabled = playlistUrlInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            contentColor = appColors.primary
                        )
                    ) {
                        Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Shuffle", fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = {
                            if (playlistUrlInput.isNotBlank()) {
                                viewModel.importAndPlayPlaylistUrl(playlistUrlInput.trim(), shuffle = false)
                                onDismissImportPlaylist()
                            }
                        },
                        enabled = playlistUrlInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        )
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Play All", fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissImportPlaylist) {
                    Text("Cancel", color = appColors.textSecondary)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            shape = ObsidianShapes.Dp18
        )
    }

    activeOptionsTrack?.let { track ->
        MornyeActionSheet(
            visible = true,
            onDismiss = onDismissOptionsTrack,
            title = track.title,
            subtitle = "${track.artist} • ${track.album}",
            artworkModel = track,
            actions = listOf(
                MornyeSheetAction(
                    label = "Play Next",
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    onClick = {
                        viewModel.playNext(track)
                        Toast.makeText(context, "Playing next", Toast.LENGTH_SHORT).show()
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "Add to Queue",
                    icon = Icons.Default.Add,
                    onClick = {
                        viewModel.addToQueue(track)
                        Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "Add to Playlist...",
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    onClick = {
                        onDismissOptionsTrack()
                        onOpenPlaylistPicker(listOf(track))
                    }
                ),
                MornyeSheetAction(
                    label = "Share Song",
                    icon = Icons.Default.Share,
                    onClick = {
                        com.anuj.obsidian.util.TrackShareHelper.shareTrack(context, track)
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "Start Song Radio",
                    icon = Icons.Default.GraphicEq,
                    onClick = {
                        viewModel.playTrackRadio(track)
                        Toast.makeText(context, "Starting ${track.title} Radio", Toast.LENGTH_SHORT).show()
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = if (track.isFavorite) "Remove from Favorites" else "Add to Favorites",
                    icon = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    onClick = {
                        viewModel.toggleFavorite(track)
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "View Album (${track.album})",
                    icon = Icons.Default.Album,
                    onClick = {
                        val cachedAlbum = viewModel.libraryAlbums.value.firstOrNull {
                            it.title.equals(track.album.ifBlank { "Unknown Album" }, ignoreCase = true)
                        }
                        val resolvedAlbum = cachedAlbum ?: run {
                            val albumTracks = viewModel.tracks.value.filter { it.album.equals(track.album, ignoreCase = true) }
                            AlbumInfo(
                                title = track.album.ifBlank { "Unknown Album" },
                                artist = track.artist,
                                coverArtUrl = track.albumArtUrl,
                                year = track.releaseDate.ifBlank { "2024" },
                                tracks = albumTracks.ifEmpty { listOf(track) }
                            )
                        }
                        onViewAlbumFromTrack(resolvedAlbum)
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "View Artist (${track.artist})",
                    icon = Icons.Default.Person,
                    onClick = {
                        val cachedArtist = viewModel.libraryArtists.value.firstOrNull {
                            it.name.equals(track.artist.ifBlank { "Unknown Artist" }, ignoreCase = true)
                        }
                        val resolvedArtist = cachedArtist ?: run {
                            val artistTracks = viewModel.tracks.value.filter { it.artist.equals(track.artist, ignoreCase = true) }
                            val distinctAlbums = HashSet<String>(minOf(artistTracks.size, 8))
                            for (t in artistTracks) distinctAlbums.add(t.album)
                            ArtistInfo(
                                name = track.artist.ifBlank { "Unknown Artist" },
                                albumCount = distinctAlbums.size.coerceAtLeast(1),
                                tracks = artistTracks.ifEmpty { listOf(track) }
                            )
                        }
                        onViewArtistFromTrack(resolvedArtist)
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "Edit Tags & Metadata",
                    icon = Icons.Default.Edit,
                    onClick = {
                        viewModel.openTagInspector(track)
                        onDismissOptionsTrack()
                    }
                ),
                MornyeSheetAction(
                    label = "Delete Track",
                    icon = Icons.Default.Delete,
                    destructive = true,
                    onClick = {
                        viewModel.deleteTrack(track)
                        Toast.makeText(context, "Track deleted", Toast.LENGTH_SHORT).show()
                        onDismissOptionsTrack()
                    }
                )
            )
        )
    }

    if (playlistPickerTracks.isNotEmpty()) {
        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
        val targetTracks = playlistPickerTracks
        val firstTrack = targetTracks.first()
        var inlineNewPlaylistName by remember(targetTracks) { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = onDismissPlaylistPicker,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(
                    text = if (targetTracks.size == 1) "Add to Playlist" else "Add ${targetTracks.size} Tracks to Playlist",
                    color = appColors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (targetTracks.size == 1) {
                        "${firstTrack.title} • ${firstTrack.artist}"
                    } else {
                        "Pick an existing playlist or create a new one"
                    },
                    color = appColors.textSecondary,
                    fontSize = DesignTokens.Type.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp, bottom = 12.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inlineNewPlaylistName,
                        onValueChange = { inlineNewPlaylistName = it },
                        placeholder = { Text("New playlist name...", color = appColors.textMuted, fontSize = DesignTokens.Type.body) },
                        singleLine = true,
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = inlineNewPlaylistName.trim()
                            if (clean.isNotBlank()) {
                                viewModel.createPlaylistAndAddTracks(clean, targetTracks)
                                onDismissPlaylistPicker()
                                if (isSelectionMode) {
                                    onExitSelectionMode()
                                }
                            }
                        },
                        enabled = inlineNewPlaylistName.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.defaultMinSize(minHeight = 52.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Create", fontWeight = FontWeight.Bold, fontSize = DesignTokens.Type.body)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (playlists.isEmpty()) {
                    Text(
                        text = "No playlists yet. Type a name above to create your first one.",
                        color = appColors.textMuted,
                        fontSize = DesignTokens.Type.body,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Surface(
                        shape = ObsidianShapes.Dp16,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val pickerPlaylistKeys = remember(playlists) {
                            val seen = HashMap<Long, Int>(playlists.size.coerceAtLeast(8))
                            playlists.map { pl ->
                                val count = seen[pl.id] ?: 0
                                seen[pl.id] = count + 1
                                if (count == 0) "pl_${pl.id}" else "pl_${pl.id}_dup_$count"
                            }
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            itemsIndexed(
                                items = playlists,
                                key = { idx, pl -> pickerPlaylistKeys.getOrElse(idx) { "pl_${pl.id}_$idx" } },
                                contentType = { _, _ -> "playlist_picker_row" }
                            ) { _, pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable {
                                            val validIds = targetTracks.mapNotNull { it.id.takeIf { id -> id > 0L } }.distinct()
                                            if (validIds.isNotEmpty()) {
                                                viewModel.addTracksToPlaylist(pl.id, validIds)
                                                val msg = if (validIds.size == 1) {
                                                    "Added to \"${pl.name}\""
                                                } else {
                                                    "Added ${validIds.size} tracks to \"${pl.name}\""
                                                }
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }
                                            onDismissPlaylistPicker()
                                            if (isSelectionMode) {
                                                onExitSelectionMode()
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = pl.name,
                                        color = appColors.textPrimary,
                                        fontSize = DesignTokens.Type.headline,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Add",
                                        tint = appColors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }
}

private val M3U_IMPORT_MIME_TYPES = arrayOf("audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls", "text/plain", "*/*")

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryPlaylistsTab(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    isReducedMotion: Boolean,
    selectedPlaylist: Playlist?,
    onSelectPlaylist: (Playlist?) -> Unit,
    onOpenCreatePlaylistDialog: () -> Unit,
    onOpenImportPlaylistDialog: () -> Unit
) {
    val context = LocalContext.current
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val smartPlaylists by viewModel.smartPlaylists.collectAsStateWithLifecycle()
    val hasSmartPlaylists = smartPlaylists.isNotEmpty()
    val allLibraryTracks by remember(viewModel, hasSmartPlaylists) {
        if (!hasSmartPlaylists) {
            kotlinx.coroutines.flow.flowOf(emptyList())
        } else {
            viewModel.tracks
        }
    }.collectAsStateWithLifecycle(
        initialValue = if (hasSmartPlaylists) viewModel.tracks.value else emptyList()
    )
    var showCreateSmartPlaylistDialog by remember { mutableStateOf(false) }
    var playlistToExport by remember { mutableStateOf<Playlist?>(null) }
    var playlistPendingDelete by remember { mutableStateOf<Playlist?>(null) }
    var smartPlaylistPendingDelete by remember {
        mutableStateOf<com.anuj.obsidian.data.model.SmartPlaylistEntity?>(null)
    }

    playlistPendingDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = { playlistPendingDelete = null },
            title = { Text("Delete playlist?", fontWeight = FontWeight.Bold) },
            text = { Text("\"${pending.name}\" will be permanently deleted. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    playlistPendingDelete = null
                    viewModel.deletePlaylist(pending)
                }) {
                    Text("Delete", color = ErrorRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPendingDelete = null }) { Text("Cancel") }
            }
        )
    }
    smartPlaylistPendingDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = { smartPlaylistPendingDelete = null },
            title = { Text("Delete smart playlist?", fontWeight = FontWeight.Bold) },
            text = { Text("\"${pending.name}\" will be permanently deleted. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    smartPlaylistPendingDelete = null
                    viewModel.deleteSmartPlaylist(pending)
                }) {
                    Text("Delete", color = ErrorRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { smartPlaylistPendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    val m3uImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val hint = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            viewModel.importExternalPlaylistFromUri(
                uri = uri,
                playlistNameHint = hint,
                onResult = { msg: String ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    val m3uExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val pl = playlistToExport
        if (uri != null && pl != null) {
            viewModel.exportPlaylistToUri(
                playlist = pl,
                uri = uri,
                asPls = false,
                onResult = { msg: String ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            )
        }
        playlistToExport = null
    }

    if (showCreateSmartPlaylistDialog) {
        var spName by remember { mutableStateOf("") }
        var selectedPresetIdx by remember { mutableStateOf(0) }
        val presets = remember {
            listOf(
                "Hi-Res Lossless (≥48 kHz)" to listOf(
                    SmartPlaylistRule(RuleField.SAMPLE_RATE, RuleOp.GREATER_THAN, "48")
                ),
                "High Tempo Workout (≥122 BPM)" to listOf(
                    SmartPlaylistRule(RuleField.BPM, RuleOp.GREATER_THAN, "122")
                ),
                "Loved Favorites" to listOf(
                    SmartPlaylistRule(RuleField.FAVORITE, RuleOp.IS_TRUE, "true")
                )
            )
        }
        AlertDialog(
            onDismissRequest = { showCreateSmartPlaylistDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            title = {
                Text("Create Rule-Based Smart Playlist", color = appColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = spName,
                        onValueChange = { spName = it },
                        label = { Text("Smart Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Select Rule Template:", color = appColors.textSecondary, fontSize = DesignTokens.Type.caption, fontWeight = FontWeight.SemiBold)
                    presets.forEachIndexed { idx, presetPair ->
                        val label = presetPair.first
                        Surface(
                            color = if (selectedPresetIdx == idx) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            shape = ObsidianShapes.Dp10,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedPresetIdx = idx
                                    if (spName.isBlank()) spName = label
                                }
                        ) {
                            Text(
                                text = label,
                                color = if (selectedPresetIdx == idx) appColors.primary else appColors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = DesignTokens.Type.body,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chosen = presets.getOrElse(selectedPresetIdx) { presets[0] }
                        viewModel.createSmartPlaylist(
                            name = spName.ifBlank { chosen.first },
                            description = chosen.first,
                            matchAll = true,
                            rules = chosen.second,
                            sortBy = "RECENT"
                        )
                        showCreateSmartPlaylistDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = appColors.primary, contentColor = appColors.onPrimary)
                ) {
                    Text("Create", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateSmartPlaylistDialog = false }) {
                    Text("Cancel", color = appColors.textSecondary)
                }
            }
        )
    }

    AnimatedContent(
        targetState = selectedPlaylist,
        transitionSpec = {
            if (isReducedMotion) {
                ObsidianMotion.Sheets.ReducedFadeIn
                    .togetherWith(ObsidianMotion.Sheets.ReducedFadeOut)
            } else if (targetState != null) {
                (slideInHorizontally(MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                    fadeIn(ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                    (slideOutHorizontally(MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                        fadeOut(ObsidianMotion.PlayerFadeExitSpring))
            } else {
                (slideInHorizontally(MotionSpec.SpringSmoothIntOffset) { -it / 8 } +
                    fadeIn(ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                    (slideOutHorizontally(MotionSpec.SpringSmoothIntOffset) { it / 5 } +
                        fadeOut(ObsidianMotion.PlayerFadeExitSpring))
            }
        },
        label = "playlistDetailDrillDown"
    ) { currentPlaylist ->
        if (currentPlaylist != null) {
            val handleBack = remember(onSelectPlaylist) { { onSelectPlaylist(null) } }
            PlaylistDetailView(
                playlist = currentPlaylist,
                onBack = handleBack,
                viewModel = viewModel
            )
        } else {
            val handleOpenSmartDialog = remember { { showCreateSmartPlaylistDialog = true } }
            val handleLaunchM3uImport = remember(m3uImportLauncher) {
                { m3uImportLauncher.launch(M3U_IMPORT_MIME_TYPES) }
            }
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(top = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpenCreatePlaylistDialog,
                        modifier = Modifier.weight(1f),
                        shape = ObsidianShapes.Dp16,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        )
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New Playlist", fontWeight = FontWeight.Bold, fontSize = DesignTokens.Type.caption)
                    }

                    Button(
                        onClick = handleOpenSmartDialog,
                        modifier = Modifier.weight(1f),
                        shape = ObsidianShapes.Dp16,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            contentColor = appColors.primary
                        )
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("+ Smart Rules", fontWeight = FontWeight.Bold, fontSize = DesignTokens.Type.caption)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = handleLaunchM3uImport,
                        modifier = Modifier.weight(1f),
                        shape = ObsidianShapes.Dp14,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            contentColor = appColors.textPrimary
                        )
                    ) {
                        Text("Import .M3U / .PLS", fontWeight = FontWeight.SemiBold, fontSize = DesignTokens.Type.caption)
                    }

                    Button(
                        onClick = onOpenImportPlaylistDialog,
                        modifier = Modifier.weight(1f),
                        shape = ObsidianShapes.Dp14,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            contentColor = appColors.primary
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Stream URL", fontWeight = FontWeight.SemiBold, fontSize = DesignTokens.Type.caption)
                    }
                }

                var showOnlinePlaylistBrowser by remember { mutableStateOf(false) }
                TextButton(
                    onClick = { showOnlinePlaylistBrowser = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Browse Online Playlists", color = appColors.primary, fontWeight = FontWeight.SemiBold, fontSize = DesignTokens.Type.caption)
                }
                if (showOnlinePlaylistBrowser) {
                    OnlinePlaylistBrowserDialog(
                        viewModel = viewModel,
                        appColors = appColors,
                        onDismiss = { showOnlinePlaylistBrowser = false }
                    )
                }

                val playlistListPrefetch = remember {
                    LazyListPrefetchStrategy(nestedPrefetchItemCount = 2)
                }
                val playlistListState = rememberLazyListState(prefetchStrategy = playlistListPrefetch)
                LaunchedEffect(playlistListState) {
                    snapshotFlow { playlistListState.isScrollInProgress }
                        .distinctUntilChanged()
                        .collect { scrolling ->
                            DevicePerformanceManager.setListScrolling(playlistListState, scrolling)
                        }
                }
                DisposableEffect(Unit) {
                    onDispose {
                        DevicePerformanceManager.setListScrolling(playlistListState, false)
                    }
                }
                val smartPlaylistCounts by produceState(
                    initialValue = emptyMap<Long, Int>(),
                    smartPlaylists,
                    allLibraryTracks
                ) {
                    value = withContext(Dispatchers.Default) {
                        smartPlaylists.associate { sp ->
                            sp.id to SmartPlaylistEngine.evaluate(sp, allLibraryTracks).size
                        }
                    }
                }
                val totalPlaylistCount = smartPlaylists.size + playlists.size
                val playlistMaxLazyIndex = remember(smartPlaylists.size, playlists.size) {
                    val hasSmart = smartPlaylists.isNotEmpty()
                    val userStart = if (hasSmart) 2 + smartPlaylists.size else 1
                    if (playlists.isNotEmpty()) {
                        userStart + playlists.lastIndex
                    } else if (hasSmart) {
                        smartPlaylists.size
                    } else {
                        0
                    }
                }
                val userPlaylistRowKeys = remember(playlists) {
                    val seen = HashMap<Long, Int>(playlists.size.coerceAtLeast(8))
                    playlists.map { pl ->
                        val count = seen[pl.id] ?: 0
                        seen[pl.id] = count + 1
                        if (count == 0) "user_pl_${pl.id}" else "user_pl_${pl.id}_dup_$count"
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    LazyColumn(
                        state = playlistListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            end = if (totalPlaylistCount >= 8) 24.dp else 12.dp,
                            bottom = 120.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                    if (smartPlaylists.isNotEmpty()) {
                        item(key = "smart_playlists_header", contentType = "section_header") {
                            Text(
                                text = "Smart Playlists",
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.3).sp,
                                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp, start = 4.dp)
                            )
                        }
                        itemsIndexed(
                            items = smartPlaylists,
                            key = { _, sp -> "smart_${sp.id}" },
                            contentType = { _, _ -> "smart_playlist_card" }
                        ) { _, sp ->
                            val matchingCount = smartPlaylistCounts[sp.id] ?: 0
                            val onPlaySmart = remember(viewModel, sp) { { viewModel.playSmartPlaylist(sp, shuffle = false) } }
                            val onShuffleSmart = remember(viewModel, sp) { { viewModel.playSmartPlaylist(sp, shuffle = true) } }
                            val onDeleteSmart = remember(viewModel, sp) { { smartPlaylistPendingDelete = sp } }
                            Surface(
                                modifier = Modifier
                                    .then(
                                        if (isReducedMotion || smartPlaylists.size > 32) Modifier
                                        else Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = null,
                                            placementSpec = MotionSpec.SpringSmoothIntOffset
                                        )
                                    )
                                    .fillMaxWidth()
                                    .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp14)
                                    .clickable(onClick = onPlaySmart),
                                shape = ObsidianShapes.Dp14,
                                color = Color.Transparent
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = sp.name,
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
                                            text = "$matchingCount matching tracks • Tap to play",
                                            color = appColors.textSecondary,
                                            fontSize = DesignTokens.Type.body,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = onShuffleSmart) {
                                            Icon(
                                                imageVector = Icons.Default.Shuffle,
                                                contentDescription = "Shuffle Smart Playlist",
                                                tint = appColors.primary
                                            )
                                        }
                                        IconButton(onClick = onDeleteSmart) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete Smart Playlist",
                                                tint = ErrorRed
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "user_playlists_header", contentType = "section_header") {
                        Text(
                            text = "User Playlists",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.3).sp,
                            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp, start = 4.dp)
                        )
                    }

                    itemsIndexed(
                        items = playlists,
                        key = { idx, playlist -> userPlaylistRowKeys.getOrElse(idx) { "user_pl_${playlist.id}_$idx" } },
                        contentType = { _, _ -> "library_playlist_card" }
                    ) { _, playlist ->
                        Surface(
                            modifier = Modifier
                                .then(
                                    if (isReducedMotion || playlists.size > 32) Modifier
                                    else Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = MotionSpec.SpringSmoothIntOffset
                                    )
                                )
                                .fillMaxWidth()
                                .pressSpring(scaleDown = 0.97f, shape = ObsidianShapes.Dp14)
                                .clickable { onSelectPlaylist(playlist) },
                            shape = ObsidianShapes.Dp14,
                            color = Color.Transparent
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        color = appColors.textPrimary,
                                        fontFamily = ObsidianTheme.displayFont,
                                        fontSize = DesignTokens.Type.headline,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (playlist.description.isNotBlank()) {
                                        Text(
                                            text = playlist.description,
                                            color = appColors.textSecondary,
                                            fontSize = DesignTokens.Type.body,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = {
                                            playlistToExport = playlist
                                            val safeName = playlist.name.replace(SAFE_M3U_FILENAME_REGEX, "_")
                                            m3uExportLauncher.launch("$safeName.m3u8")
                                        }
                                    ) {
                                        Text("M3U8", color = appColors.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                    IconButton(onClick = { playlistPendingDelete = playlist }) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete Playlist",
                                            tint = ErrorRed
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                    ObsidianVerticalFastScroller(
                        listState = playlistListState,
                        itemCount = totalPlaylistCount,
                        headerOffset = 1,
                        maxDataLazyIndex = playlistMaxLazyIndex,
                        proportionalLabelAt = { idx -> "#${idx + 1}" },
                        bottomClearance = 148.dp,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }
        }
    }
}
