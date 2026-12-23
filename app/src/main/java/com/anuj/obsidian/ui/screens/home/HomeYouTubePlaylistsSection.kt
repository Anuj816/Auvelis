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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.remote.OnlinePlaylistCatalog
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpPlaylistInfo
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme

private data class YtBrowseCategory(val label: String, val query: String?)

private val YtBrowseCategories = listOf(
    YtBrowseCategory("Charts", null),
    YtBrowseCategory("Top Hits", "top hits 2026"),
    YtBrowseCategory("Bollywood", "bollywood hits"),
    YtBrowseCategory("Lofi", "lofi beats"),
    YtBrowseCategory("Rock", "classic rock anthems"),
    YtBrowseCategory("EDM", "edm dance mix"),
    YtBrowseCategory("Chill", "chill vibes"),
    YtBrowseCategory("Workout", "workout mix"),
    YtBrowseCategory("Jazz", "jazz essentials")
)

/**
 * Browse public YouTube playlists straight from Home - no link pasting needed.
 * The Charts tab is instant (bundled); other tabs search on tap and open the
 * existing playlist browser, which owns playback only when the user asks for it.
 */
@Composable
internal fun HomeYouTubePlaylistsSection(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette
) {
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    var albumsMode by rememberSaveable { mutableStateOf(false) }
    val category = YtBrowseCategories.getOrElse(selectedIndex) { YtBrowseCategories[0] }
    var results by remember { mutableStateOf<List<YtDlpPlaylistInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val searchCache = remember { mutableMapOf<String, List<YtDlpPlaylistInfo>>() }
    val context = LocalContext.current

    LaunchedEffect(category.query, albumsMode) {
        val query = category.query ?: run {
            results = emptyList()
            errorMessage = null
            isLoading = false
            return@LaunchedEffect
        }
        val cacheKey = (if (albumsMode) "albums|" else "playlists|") + query
        searchCache[cacheKey]?.let { cached ->
            results = cached
            errorMessage = null
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        errorMessage = null
        val engine = if (ObsidianApplication.isInitialized) {
            runCatching {
                ChaquopyYtDlpEngine.getInstance(ObsidianApplication.instance)
            }.getOrNull()
        } else {
            null
        }
        if (engine == null) {
            errorMessage = "YouTube browsing is unavailable right now"
            isLoading = false
            return@LaunchedEffect
        }
        val response = if (albumsMode) engine.searchAlbums(query, limit = 20) else engine.searchPlaylists(query, limit = 20)
        if (response.ok) {
            results = response.playlists
            if (response.playlists.isNotEmpty()) {
                searchCache[cacheKey] = response.playlists
            } else {
                errorMessage = if (albumsMode) "No albums found" else "No playlists found"
            }
        } else {
            errorMessage = response.errorMessage.ifBlank {
                if (albumsMode) "Could not load albums" else "Could not load playlists"
            }
        }
        isLoading = false
    }

    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(modifier = Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = appColors.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            HomeSectionTitle(text = if (albumsMode) "YouTube Albums" else "YouTube Playlists")
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Browse without a link",
                color = appColors.textMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 16.dp)
        ) {
            items(YtBrowseCategories, key = { it.label }) { item ->
                YtBrowseChip(
                    label = item.label,
                    selected = item.label == category.label,
                    appColors = appColors,
                    onClick = { selectedIndex = YtBrowseCategories.indexOf(item).coerceAtLeast(0) }
                )
            }
            item(key = "yt_browse_albums_toggle") {
                YtBrowseChip(
                    label = "Albums",
                    selected = albumsMode,
                    appColors = appColors,
                    onClick = {
                        albumsMode = !albumsMode
                        // Charts has no album equivalent; land on a searchable tab.
                        if (albumsMode && category.query == null) selectedIndex = 1
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when {
            category.query == null -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(end = 24.dp)
                ) {
                    items(OnlinePlaylistCatalog.featured, key = { "yt_chart_${it.id}" }) { playlist ->
                        YtPlaylistBrowseCard(
                            title = playlist.title,
                            subtitle = listOf(playlist.provider, playlist.owner)
                                .filter { it.isNotBlank() }
                                .joinToString(" • "),
                            thumbnailUrl = "",
                            appColors = appColors,
                            onClick = { viewModel.importAndPlayPlaylistUrl(playlist.playUrl, shuffle = false) }
                        )
                    }
                }
            }
            isLoading && results.isEmpty() -> {
                Row(
                    modifier = Modifier.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ObsidianLoadingSpinner(size = 14.dp, color = appColors.primary, strokeWidth = 1.8.dp)
                    Text(
                        text = if (albumsMode) "Finding albums…" else "Finding playlists…",
                        color = appColors.textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
            errorMessage != null && results.isEmpty() -> {
                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.padding(vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudOff,
                            contentDescription = null,
                            tint = appColors.textMuted,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = errorMessage.orEmpty(),
                            color = appColors.textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            else -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(end = 24.dp)
                ) {
                    items(results, key = { (if (albumsMode) "ytalbum_" else "ytpl_") + it.playlistId }) { playlist ->
                        YtPlaylistBrowseCard(
                            title = playlist.title,
                            subtitle = listOfNotNull(
                                playlist.channel.takeIf { it.isNotBlank() },
                                playlist.trackCount.takeIf { it > 0 }?.let { "$it tracks" }
                            ).joinToString(" • ").ifBlank { if (albumsMode) "YouTube album" else "YouTube playlist" },
                            thumbnailUrl = playlist.thumbnailUrl,
                            appColors = appColors,
                            onClick = {
                                viewModel.importAndPlayPlaylistUrl(playlist.webpageUrl, shuffle = false)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YtBrowseChip(
    label: String,
    selected: Boolean,
    appColors: AppThemePalette,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = if (selected) {
            appColors.primary.copy(alpha = 0.16f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        },
        border = BorderStroke(
            0.75.dp,
            if (selected) appColors.primary.copy(alpha = 0.30f) else Color.White.copy(alpha = DesignTokens.Alpha.hairline)
        ),
        modifier = Modifier
            .pressSpring(scaleDown = 0.94f, shape = CircleShape)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = if (selected) appColors.primary else appColors.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun YtPlaylistBrowseCard(
    title: String,
    subtitle: String,
    thumbnailUrl: String,
    appColors: AppThemePalette,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(DesignTokens.Radius.card)
    Surface(
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline)),
        modifier = Modifier
            .width(216.dp)
            .pressSpring(scaleDown = 0.96f, shape = cardShape)
            .clickable(onClick = onClick)
    ) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(DesignTokens.Radius.chip))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = null,
                    tint = appColors.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
                if (thumbnailUrl.isNotBlank()) {
                    val request = remember(thumbnailUrl) {
                        ImageRequest.Builder(context)
                            .data(thumbnailUrl)
                            .memoryCacheKey("home_ytpl_$thumbnailUrl")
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
