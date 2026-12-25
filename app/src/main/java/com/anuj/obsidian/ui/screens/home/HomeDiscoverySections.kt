package com.anuj.obsidian.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.window.Dialog
import com.anuj.obsidian.data.repository.discovery.DailyMixCollection
import com.anuj.obsidian.ui.components.mornye.MornyeSquircleArtwork
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private val TopPickFavGradient = Brush.verticalGradient(
    colors = listOf(Color(0xFF7C65E6), Color(0xFF5A45C2), Color(0xFF2E1E73))
)
private val TopPickPopGradient = Brush.verticalGradient(
    colors = listOf(Color(0xFF2B998A), Color(0xFF1C6E63), Color(0xFF0C3630))
)
private val TopPickLosslessGradient = Brush.verticalGradient(
    colors = listOf(Color(0xFFE0244E), Color(0xFF9E1536), Color(0xFF450818))
)
private val TopPickPosterBorder = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.10f))

private val EmptyTopPicksSummary = TopPicksSummary(
    favArtistsPreview = "Your Top Tracks, Favorites and more",
    localDiscoveryArtists = emptyList(),
    losslessArtistsPreview = "24-bit Studio Master & Hi-Res Selection"
)

@Immutable
private data class TopPicksSummary(
    val favArtistsPreview: String,
    val localDiscoveryArtists: List<String>,
    val losslessArtistsPreview: String
)

private fun computeTopPicksSummary(allLocalTracks: List<DownloadedTrack>): TopPicksSummary {
    val favArtists = LinkedHashSet<String>(4)
    val generalArtists = LinkedHashSet<String>(6)
    val losslessArtists = LinkedHashSet<String>(4)
    var hasFav = false
    var hasLossless = false

    for (track in allLocalTracks) {
        val artist = track.artist.trim()
        val validArtist = artist.isNotBlank() && !artist.equals("Unknown Artist", ignoreCase = true)
        if (validArtist && generalArtists.size < 4) {
            generalArtists.add(artist)
        }
        if (track.isFavorite) {
            hasFav = true
            if (validArtist && favArtists.size < 2) favArtists.add(artist)
        }
        val path = track.localFilePath
        if (path.endsWith(".flac", ignoreCase = true) ||
            path.endsWith(".wav", ignoreCase = true) ||
            path.endsWith(".m4a", ignoreCase = true)
        ) {
            hasLossless = true
            if (validArtist && losslessArtists.size < 2) losslessArtists.add(artist)
        }
        if (generalArtists.size >= 4 && favArtists.size >= 2 && losslessArtists.size >= 2) {
            break
        }
    }

    val fallbackGeneral = generalArtists.take(2)
    val favList = if (hasFav && favArtists.isNotEmpty()) favArtists.toList() else fallbackGeneral
    val favPreview = if (favList.isNotEmpty()) {
        "${favList.joinToString(", ")} and more"
    } else {
        "Your Top Tracks, Favorites and more"
    }

    val losslessList = if (hasLossless && losslessArtists.isNotEmpty()) losslessArtists.toList() else fallbackGeneral
    val losslessPreview = if (losslessList.isNotEmpty()) {
        "${losslessList.joinToString(", ")} and more"
    } else {
        "24-bit Studio Master & Hi-Res Selection"
    }

    return TopPicksSummary(
        favArtistsPreview = favPreview,
        localDiscoveryArtists = generalArtists.drop(2).take(2),
        losslessArtistsPreview = losslessPreview
    )
}

@Composable
internal fun HomePlayPlaylistUrlDialog(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var playlistInputUrl by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Play Whole Playlist",
                    color = appColors.textPrimary,
                    fontSize = 17.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Paste any playlist URL to stream the full playlist seamlessly.",
                    color = appColors.textSecondary,
                    fontSize = 13.sp
                )
                OutlinedTextField(
                    value = playlistInputUrl,
                    onValueChange = { playlistInputUrl = it },
                    placeholder = { Text("https://...", fontSize = 11.5.sp, color = appColors.textMuted) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val clip = runCatching {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    if (clipboard?.hasPrimaryClip() == true && (clipboard.primaryClip?.itemCount ?: 0) > 0) {
                                        clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                                    } else null
                                }.getOrNull()
                                if (!clip.isNullOrBlank()) playlistInputUrl = clip.trim()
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
                        if (playlistInputUrl.isNotBlank()) {
                            viewModel.importAndPlayPlaylistUrl(playlistInputUrl.trim(), shuffle = true)
                            onDismiss()
                        }
                    },
                    enabled = playlistInputUrl.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        contentColor = appColors.primary
                    )
                ) {
                    Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Shuffle", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = {
                        if (playlistInputUrl.isNotBlank()) {
                            viewModel.importAndPlayPlaylistUrl(playlistInputUrl.trim(), shuffle = false)
                            onDismiss()
                        }
                    },
                    enabled = playlistInputUrl.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = appColors.primary,
                        contentColor = appColors.onPrimary
                    )
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Play All", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        shape = ObsidianShapes.Dp18
    )
}

@Composable
internal fun HomeTopPicksSection(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val summary by remember(viewModel) {
        viewModel.coalescedTracksFlow
            .map { computeTopPicksSummary(it) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = EmptyTopPicksSummary)

    val trendingArtists by remember(viewModel) {
        viewModel.trendingInIndia
            .map { items ->
                items.asSequence()
                    .map { it.artist.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(2)
                    .toList()
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val discoveryArtistsPreview = remember(summary.localDiscoveryArtists, trendingArtists) {
        val picks = if (summary.localDiscoveryArtists.isNotEmpty()) {
            summary.localDiscoveryArtists
        } else {
            trendingArtists
        }
        if (picks.isNotEmpty()) {
            "${picks.joinToString(", ")} and more"
        } else {
            "Curated Pop, Chill & Fresh Additions"
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        HomeSectionTitle(
            text = "Top Picks for You",
            modifier = Modifier.padding(top = 22.dp, bottom = 12.dp)
        )

        val onFavoritesMixClick = remember(viewModel) {
            {
                val allLocal = viewModel.tracks.value
                val favs = allLocal.filter { it.isFavorite }
                val targetPool = if (favs.isNotEmpty()) favs else allLocal
                if (targetPool.isNotEmpty()) {
                    viewModel.playTrackFromList(
                        track = null,
                        list = targetPool,
                        forceShuffle = true
                    )
                } else {
                    viewModel.setTab(AppTab.LIBRARY)
                }
            }
        }
        val onPopChillMixClick = remember(viewModel) {
            {
                val allLocal = viewModel.tracks.value
                if (allLocal.isNotEmpty()) {
                    viewModel.playTrackFromList(
                        track = null,
                        list = allLocal,
                        forceShuffle = true
                    )
                } else {
                    val indiaTop = viewModel.trendingInIndia.value
                    if (indiaTop.isNotEmpty()) {
                        viewModel.playSearchResult(indiaTop.first())
                    }
                }
            }
        }
        val onStudioHiResMixClick = remember(viewModel) {
            {
                val allLocal = viewModel.tracks.value
                val lossless = allLocal.filter {
                    it.localFilePath.endsWith(".flac", ignoreCase = true) ||
                        it.localFilePath.endsWith(".wav", ignoreCase = true) ||
                        it.localFilePath.endsWith(".m4a", ignoreCase = true)
                }
                val pool = if (lossless.isNotEmpty()) lossless else allLocal
                if (pool.isNotEmpty()) {
                    viewModel.playTrackFromList(
                        track = null,
                        list = pool,
                        forceShuffle = true
                    )
                } else {
                    viewModel.setTab(AppTab.LIBRARY)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            TopPickPosterCard(
                title = "Favorites\nMix",
                subtitle = summary.favArtistsPreview,
                gradient = TopPickFavGradient,
                titleSize = 28f,
                titleLineHeight = 32f,
                onClick = onFavoritesMixClick
            )

            TopPickPosterCard(
                title = "Pop & Chill\nMix",
                subtitle = discoveryArtistsPreview,
                gradient = TopPickPopGradient,
                titleSize = 28f,
                titleLineHeight = 32f,
                onClick = onPopChillMixClick
            )

            TopPickPosterCard(
                title = "Studio Hi-Res\nMix",
                subtitle = summary.losslessArtistsPreview,
                gradient = TopPickLosslessGradient,
                titleSize = 27f,
                titleLineHeight = 31f,
                onClick = onStudioHiResMixClick
            )
        }
    }
}

@Composable
private fun TopPickPosterCard(
    title: String,
    subtitle: String,
    gradient: Brush,
    titleSize: Float,
    titleLineHeight: Float,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = ObsidianShapes.Dp24,
        color = Color.Transparent,
        border = TopPickPosterBorder,
        shadowElevation = 0.dp,
        modifier = Modifier
            .width(232.dp)
            .height(292.dp)
            .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp24)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(ObsidianShapes.Dp24)
                .background(brush = gradient)
                .drawWithCache {
                    // Cached per size: a top-left sheen plus a bottom scrim that keeps the
                    // title/subtitle readable over any poster gradient. Translucent only.
                    val topLeftHighlight = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                        center = Offset.Zero,
                        radius = size.minDimension * 0.9f
                    )
                    val bottomScrim = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to Color.Transparent,
                            0.55f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.55f)
                        )
                    )
                    onDrawBehind {
                        drawRect(brush = topLeftHighlight)
                        drawRect(brush = bottomScrim)
                    }
                }
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.padding(18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Auvelis",
                            color = Color.White.copy(alpha = 0.90f),
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.2.sp
                        )
                    }
                }

                Text(
                    text = title,
                    color = Color.White,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = titleSize.sp,
                    lineHeight = titleLineHeight.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.6).sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    softWrap = false,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Made for You",
                            color = Color.White.copy(alpha = 0.85f),
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = subtitle,
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White, CircleShape)
                            .clickable(onClick = onClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play Mix",
                            tint = Color.Black,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeQuickBentoGrid(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val downloadedTracksCount by remember(viewModel) {
        viewModel.tracks.map { it.size }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.tracks.value.size)
    val playFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) viewModel.playPickedAudioFiles(uris)
    }

    val onShuffleAllClick = remember(viewModel) {
        {
            val allLocal = viewModel.tracks.value
            if (allLocal.isNotEmpty()) {
                viewModel.playTrackFromList(
                    track = null,
                    list = allLocal,
                    forceShuffle = true
                )
            } else {
                viewModel.setTab(AppTab.LIBRARY)
            }
        }
    }
    val onFavoritesClick = remember(viewModel) {
        {
            val allLocal = viewModel.tracks.value
            val favs = allLocal.filter { it.isFavorite }
            if (favs.isNotEmpty()) {
                viewModel.playTrackFromList(
                    track = favs.first(),
                    list = favs,
                    forceShuffle = false
                )
            } else if (viewModel.recommendedForYou.value.isNotEmpty()) {
                viewModel.playRecommendedMix()
            } else {
                viewModel.setTab(AppTab.LIBRARY)
            }
        }
    }
    val onFoldersClick = remember(viewModel) { { viewModel.setTab(AppTab.FOLDER_EXPLORER) } }
    val shuffleCardBorder = remember(appColors.primary) { appColors.primary.copy(alpha = 0.28f) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = onShuffleAllClick,
                shape = ObsidianShapes.Dp20,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 76.dp)
                    .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
                    .testTag("home_bento_shuffle_library")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp13,
                        color = appColors.primary,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Shuffle,
                                contentDescription = "Shuffle Library",
                                tint = appColors.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Shuffle All",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (downloadedTracksCount > 0) "$downloadedTracksCount tracks" else "Open Library",
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Surface(
                onClick = onFavoritesClick,
                shape = ObsidianShapes.Dp20,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 76.dp)
                    .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
                    .testTag("home_bento_favorites")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp13,
                        color = appColors.secondary.copy(alpha = 0.18f),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play Favorites Mix",
                                tint = appColors.secondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Favorites",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Instant Mix",
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = onFoldersClick,
                shape = ObsidianShapes.Dp20,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 76.dp)
                    .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
                    .testTag("home_bento_folders")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp13,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = "Offline Folders",
                                tint = appColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Folders",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Local Storage",
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Surface(
                onClick = { playFilesLauncher.launch(arrayOf("audio/*")) },
                shape = ObsidianShapes.Dp20,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 76.dp)
                    .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
                    .testTag("home_bento_play_files")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp13,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.LibraryMusic,
                                contentDescription = "Play audio files",
                                tint = appColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Play Files",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Any format, no import",
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeMadeForYouSection(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    // Each recommendation carousel collects ONLY its own StateFlow inside an isolated slot so
    // playback history updates (Recently Played) never recompose Daily Mix, On Repeat, etc.
    val onPlayRecommendedMix = remember(viewModel) { { viewModel.playRecommendedMix() } }
    val onPlayRecommendedTrack = remember(viewModel) {
        { track: DownloadedTrack, _: List<DownloadedTrack> -> viewModel.playRecommendedMix(track) }
    }
    val onPlayListTrack = remember(viewModel) {
        { track: DownloadedTrack, list: List<DownloadedTrack> -> viewModel.playTrackFromList(track, list) }
    }
    val onStartRadio = remember(viewModel) {
        { track: DownloadedTrack -> viewModel.playTrackRadio(track) }
    }
    val onNotInterested = remember(viewModel) {
        { track: DownloadedTrack -> viewModel.markTrackNotInterested(track) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.FlashOn,
                    contentDescription = null,
                    tint = appColors.primary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                HomeSectionTitle(text = "Made For You")
            }
            HomeSongRadioHeaderPill(viewModel = viewModel, appColors = appColors)
        }

        Spacer(modifier = Modifier.height(10.dp))

        HomeRecommendedForYouSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayRecommendedMix = onPlayRecommendedMix,
            onPlayRecommendedTrack = onPlayRecommendedTrack,
            onStartRadio = onStartRadio,
            onNotInterested = onNotInterested
        )

        Spacer(modifier = Modifier.height(14.dp))

        HomeDailyMixSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayListTrack = onPlayListTrack
        )

        HomeBecauseYouListenSlots(
            viewModel = viewModel,
            appColors = appColors,
            onStartRadio = onStartRadio,
            onNotInterested = onNotInterested
        )

        HomeHiddenGemsSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayListTrack = onPlayListTrack,
            onStartRadio = onStartRadio,
            onNotInterested = onNotInterested
        )

        Spacer(modifier = Modifier.height(14.dp))

        HomeRecentlyPlayedSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayListTrack = onPlayListTrack,
            onStartRadio = onStartRadio
        )

        Spacer(modifier = Modifier.height(14.dp))

        HomeOnRepeatSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayListTrack = onPlayListTrack,
            onStartRadio = onStartRadio
        )

        Spacer(modifier = Modifier.height(14.dp))

        HomeForgottenFavoritesSlot(
            viewModel = viewModel,
            appColors = appColors,
            onPlayListTrack = onPlayListTrack,
            onStartRadio = onStartRadio
        )
    }
}

@Composable
internal fun HomeSongRadioHeaderPill(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    val activeTrack by remember(viewModel) {
        viewModel.playerState.map { it.currentTrack }.distinctUntilChanged { a, b -> a?.id == b?.id && a?.title == b?.title }
    }.collectAsStateWithLifecycle(initialValue = viewModel.playerState.value.currentTrack)

    val seed = activeTrack ?: return
    val pillBg = remember(appColors.primary) { appColors.primary.copy(alpha = 0.14f) }
    val pillBorder = remember(appColors.primary) { BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)) }
    val onStartSeedRadio = remember(viewModel, seed) { { viewModel.playTrackRadio(seed) } }
    Surface(
        onClick = onStartSeedRadio,
        shape = ObsidianShapes.Dp12,
        color = pillBg,
        border = pillBorder,
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .pressSpring(scaleDown = 0.94f, shape = ObsidianShapes.Dp12)
            .testTag("home_current_song_radio_btn")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Radio,
                contentDescription = "Start Song Radio",
                tint = appColors.primary,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = "Song Radio",
                color = appColors.primary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun HomeRecommendedForYouSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayRecommendedMix: () -> Unit,
    onPlayRecommendedTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit,
    onStartRadio: (DownloadedTrack) -> Unit,
    onNotInterested: (DownloadedTrack) -> Unit
) {
    val recommendedForYouTracks by viewModel.recommendedForYou.collectAsStateWithLifecycle()
    val recommendationSubtitle by viewModel.recommendationSubtitle.collectAsStateWithLifecycle()
    ForYouSubsectionRow(
        title = "Discover for You",
        subtitle = recommendationSubtitle,
        tracks = recommendedForYouTracks,
        emptyText = "Play songs to unlock personalized recommendations.",
        appColors = appColors,
        actionLabel = if (recommendedForYouTracks.isNotEmpty()) "Play Mix" else null,
        onActionClick = if (recommendedForYouTracks.isNotEmpty()) onPlayRecommendedMix else null,
        actionTestTag = "home_play_recommended_mix",
        onStartRadio = onStartRadio,
        onNotInterested = onNotInterested,
        onTrackClick = onPlayRecommendedTrack
    )
}

@Composable
internal fun HomeRecentlyPlayedSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayListTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit,
    onStartRadio: (DownloadedTrack) -> Unit
) {
    val recentlyPlayedTracks by viewModel.recentlyPlayedPersistent.collectAsStateWithLifecycle()
    ForYouSubsectionRow(
        title = "Recently Played",
        subtitle = "Your recent local & streamed tracks saved across sessions",
        tracks = recentlyPlayedTracks,
        emptyText = "Songs you play will stay saved here.",
        appColors = appColors,
        onStartRadio = onStartRadio,
        onTrackClick = onPlayListTrack
    )
}

@Composable
internal fun HomeDailyMixSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayListTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit
) {
    val dailyMixes by remember(viewModel) {
        viewModel.personalizedDiscoveryBundle.map { it.dailyMixes }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.personalizedDiscoveryBundle.value.dailyMixes)
    val inspectedMix = remember { mutableStateOf<DailyMixCollection?>(null) }

    if (dailyMixes.isNotEmpty()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HomeSectionTitle(text = "Your Daily Mixes")
            Text(
                text = "Dynamic mixes clustered from your artists, albums & listening sessions",
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_daily_mixes_row")
            ) {
                items(
                    items = dailyMixes,
                    key = { it.id },
                    contentType = { "daily_mix_card" }
                ) { mix ->
                    val accent = when (mix.accentIndex % 4) {
                        0 -> appColors.primary
                        1 -> appColors.secondary
                        2 -> appColors.tertiary
                        else -> appColors.goldAccent
                    }
                    val cardBaseColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                    val cardBorder = remember(accent) { BorderStroke(0.75.dp, accent.copy(alpha = 0.30f)) }
                    val cardGradient = remember(accent, cardBaseColor) {
                        Brush.verticalGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.16f),
                                cardBaseColor
                            )
                        )
                    }
                    val accentBadgeBg = remember(accent) { accent.copy(alpha = 0.20f) }
                    val onMixClick = remember(mix) { { inspectedMix.value = mix } }
                    Surface(
                        onClick = onMixClick,
                        shape = ObsidianShapes.Dp20,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                        border = cardBorder,
                        modifier = Modifier
                            .width(172.dp)
                            .defaultMinSize(minHeight = 112.dp)
                            .pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp20)
                            .testTag("home_daily_mix_card_${mix.id}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cardGradient)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = ObsidianShapes.Dp8,
                                    color = accentBadgeBg
                                ) {
                                    Text(
                                        text = "${mix.tracks.size} TRACKS",
                                        color = accent,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = accentBadgeBg,
                                    modifier = Modifier.size(30.dp).clickable { viewModel.playDailyMix(mix) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Play ${mix.title}",
                                            tint = accent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = mix.title,
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = mix.subtitle,
                                color = appColors.textSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    } else {
        val dailyMixTracks by viewModel.dailyMixSmartPlaylist.collectAsStateWithLifecycle()
        ForYouSubsectionRow(
            title = "Daily Mix",
            subtitle = "Updated daily based on your listening history",
            tracks = dailyMixTracks,
            emptyText = "Keep listening to build your Daily Mix!",
            appColors = appColors,
            onTrackClick = onPlayListTrack
        )
    }
    val currentInspectedMix = inspectedMix.value
    if (currentInspectedMix != null) {
        DailyMixInspectSheet(
            mix = currentInspectedMix,
            appColors = appColors,
            onDismiss = { inspectedMix.value = null },
            onPlayAll = {
                inspectedMix.value = null
                viewModel.playDailyMix(currentInspectedMix)
            },
            onTrackClick = { index ->
                inspectedMix.value = null
                viewModel.playDailyMix(currentInspectedMix, startIndex = index)
            }
        )
    }

}


private fun dailyMixDurationLabel(totalSeconds: Int): String {
    if (totalSeconds <= 0) return ""
    val mins = totalSeconds / 60
    val secs = (totalSeconds % 60).toString().padStart(2, '0')
    return "$mins:$secs"
}

@Composable
private fun DailyMixInspectSheet(
    mix: DailyMixCollection,
    appColors: AppThemePalette,
    onDismiss: () -> Unit,
    onPlayAll: () -> Unit,
    onTrackClick: (Int) -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = ObsidianShapes.Dp20,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(
                0.75.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = DesignTokens.Alpha.hairline)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 430.dp)
                .heightIn(max = 560.dp)
                .testTag("daily_mix_inspect_sheet")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mix.title,
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = mix.subtitle,
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${mix.tracks.size} TRACKS",
                            color = appColors.textMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("daily_mix_inspect_close")) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    onClick = onPlayAll,
                    shape = ObsidianShapes.Dp12,
                    color = appColors.primary.copy(alpha = 0.90f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("daily_mix_inspect_play_all")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Play All",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                LazyColumn {
                    itemsIndexed(
                        items = mix.tracks,
                        key = { index, track -> "${track.id}_$index" },
                        contentType = { _, _ -> "daily_mix_inspect_row" }
                    ) { index, track ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onTrackClick(index) }
                                .padding(vertical = 6.dp)
                                .testTag("daily_mix_inspect_row_$index")
                        ) {
                            MornyeSquircleArtwork(
                                model = track,
                                modifier = Modifier.size(40.dp),
                                radius = 10.dp,
                                decodeSizePx = 120
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title.ifBlank { "Untitled Track" },
                                    color = appColors.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist.ifBlank { "Unknown Artist" },
                                    color = appColors.textSecondary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val durationLabel = dailyMixDurationLabel(track.durationSeconds)
                            if (durationLabel.isNotEmpty()) {
                                Text(
                                    text = durationLabel,
                                    color = appColors.textMuted,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(start = 8.dp)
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
internal fun HomeBecauseYouListenSlots(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onStartRadio: (DownloadedTrack) -> Unit,
    onNotInterested: (DownloadedTrack) -> Unit
) {
    val shelves by remember(viewModel) {
        viewModel.personalizedDiscoveryBundle.map { it.becauseYouListenTo }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.personalizedDiscoveryBundle.value.becauseYouListenTo)

    // Column wrapper is load-bearing: Discover hosts this slot inside a Box
    // (placement-animation wrapper), where bare sibling rows would stack and
    // overlap instead of flowing vertically shelf after shelf.
    Column {
        for (shelf in shelves) {
            key(shelf.id) {
                val onPlayShelf = remember(viewModel, shelf) { { viewModel.playBecauseShelf(shelf) } }
                val onPlayShelfTrack = remember(viewModel, shelf) {
                    { track: DownloadedTrack, _: List<DownloadedTrack> -> viewModel.playBecauseShelf(shelf, track) }
                }
                Spacer(modifier = Modifier.height(14.dp))
                ForYouSubsectionRow(
                    title = shelf.title,
                    subtitle = shelf.subtitle,
                    tracks = shelf.tracks,
                    emptyText = "Listen more to expand this shelf.",
                    appColors = appColors,
                    actionLabel = "Play",
                    onActionClick = onPlayShelf,
                    actionTestTag = "home_because_play_${shelf.id}",
                    onStartRadio = onStartRadio,
                    onNotInterested = onNotInterested,
                    onTrackClick = onPlayShelfTrack
                )
            }
        }
    }
}

@Composable
internal fun HomeHiddenGemsSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayListTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit,
    onStartRadio: (DownloadedTrack) -> Unit,
    onNotInterested: (DownloadedTrack) -> Unit
) {
    val hiddenGems by remember(viewModel) {
        viewModel.personalizedDiscoveryBundle
            .map { bundle -> bundle.hiddenGems.map { it.track } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.personalizedDiscoveryBundle.value.hiddenGems.map { it.track })

    if (hiddenGems.isEmpty()) return
    val onPlayHiddenGems = remember(viewModel, hiddenGems) {
        { viewModel.playTrackFromList(hiddenGems.firstOrNull(), hiddenGems) }
    }
    Spacer(modifier = Modifier.height(14.dp))
    ForYouSubsectionRow(
        title = "Hidden Gems",
        subtitle = "Lesser-played matches tailored to your taste",
        tracks = hiddenGems,
        emptyText = "Hidden gems appear as your library grows.",
        appColors = appColors,
        actionLabel = "Play Gems",
        onActionClick = onPlayHiddenGems,
        actionTestTag = "home_play_hidden_gems",
        onStartRadio = onStartRadio,
        onNotInterested = onNotInterested,
        onTrackClick = onPlayListTrack
    )
}

@Composable
internal fun HomeOnRepeatSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayListTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit,
    onStartRadio: (DownloadedTrack) -> Unit
) {
    val onRepeatTracks by viewModel.onRepeatSmartPlaylist.collectAsStateWithLifecycle()
    ForYouSubsectionRow(
        title = "On Repeat",
        subtitle = "Most played tracks in the last 7 days",
        tracks = onRepeatTracks,
        emptyText = "Tracks you play often will appear here.",
        appColors = appColors,
        onStartRadio = onStartRadio,
        onTrackClick = onPlayListTrack
    )
}

@Composable
internal fun HomeForgottenFavoritesSlot(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    onPlayListTrack: (DownloadedTrack, List<DownloadedTrack>) -> Unit,
    onStartRadio: (DownloadedTrack) -> Unit
) {
    val forgottenFavoritesTracks by viewModel.forgottenFavoritesSmartPlaylist.collectAsStateWithLifecycle()
    ForYouSubsectionRow(
        title = "Forgotten Favorites",
        subtitle = "High play count, unplayed in 60+ days",
        tracks = forgottenFavoritesTracks,
        emptyText = "Rediscover old favorites as your history grows.",
        appColors = appColors,
        onStartRadio = onStartRadio,
        onTrackClick = onPlayListTrack
    )
}
