package com.anuj.obsidian.ui.screens

import androidx.compose.material3.MaterialTheme
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.CircleShape
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.DesignTokens
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.anuj.obsidian.ui.animation.bounceClickable
import com.anuj.obsidian.ui.animation.circularBounceClickable
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.components.HomeChartSkeleton
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.TrackListSkeleton
import com.anuj.obsidian.ui.components.ObsidianEmptyState
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.components.ObsidianPullToRefreshIndicator
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.data.model.DownloadedTrack
import androidx.compose.ui.graphics.Brush
import com.anuj.obsidian.ui.theme.AppThemePalette
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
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
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.Playlist
import com.anuj.obsidian.data.model.PlaylistOnlineTrack
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.QualityBadge
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.Locale

enum class HomeSearchScope(val label: String) {
    ALL("All"),
    TRACKS("Tracks"),
    ALBUM("Albums"),
    ARTIST("Artists"),
    DOWNLOADED("Downloaded")
}

private val HomeRefreshChipShape = ObsidianShapes.Dp12
private val HomeChartActionBtnShape = ObsidianShapes.Dp6
private val HomeSearchInputShape = ObsidianShapes.Dp26

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: ObsidianViewModel,
    modifier: Modifier = Modifier,
    isActivePage: Boolean = true
) {
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val homeListPrefetch = remember {
        val tier = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(null)
        val nestedCount = if (tier <= com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW) 1 else 2
        androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = nestedCount)
    }
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val homeListState = androidx.compose.foundation.lazy.rememberLazyListState(
        prefetchStrategy = homeListPrefetch
    )
    if (!isActivePage) {
        Box(modifier = modifier.fillMaxSize())
        return
    }
    val appColors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()
    val query by viewModel.urlOrSearchQuery.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val selectedChartId by viewModel.selectedChartId.collectAsStateWithLifecycle()
    val trendingCharts by viewModel.trendingCharts.collectAsStateWithLifecycle()
    val isChartsLoading by viewModel.isChartsLoading.collectAsStateWithLifecycle()
    val isRefreshingHome by viewModel.isRefreshingHome.collectAsStateWithLifecycle()
    var selectedSearchScope by remember { mutableStateOf(HomeSearchScope.ALL) }
    var showPlayPlaylistUrlDialog by remember { mutableStateOf(false) }
    var showOnlineTrackPlaylistPicker by remember { mutableStateOf(false) }
    var onlineTrackToAddToPlaylist by remember { mutableStateOf<PlaylistOnlineTrack?>(null) }

    val downloadedLookupState: State<Map<String, DownloadedTrack>> =
        viewModel.downloadedTrackLookup.collectAsStateWithLifecycle()
    val downloadedIndexState: State<com.anuj.obsidian.util.DownloadedTrackIndex> =
        viewModel.downloadedTrackIndex.collectAsStateWithLifecycle()

    val downloadedScopeSnapshot = if (selectedSearchScope == HomeSearchScope.DOWNLOADED && searchResults.isNotEmpty()) {
        downloadedLookupState.value
    } else {
        emptyMap()
    }
    val downloadedScopeTitles = remember(downloadedScopeSnapshot, selectedSearchScope) {
        if (selectedSearchScope != HomeSearchScope.DOWNLOADED || downloadedScopeSnapshot.isEmpty()) {
            emptySet()
        } else {
            HashSet<String>(downloadedScopeSnapshot.size).apply {
                for (track in downloadedScopeSnapshot.values) {
                    add(track.title.trim().lowercase(Locale.ROOT))
                }
            }
        }
    }

    val scopedSearchResults = remember(searchResults, selectedSearchScope, query, downloadedScopeSnapshot, downloadedScopeTitles) {
        when (selectedSearchScope) {
            HomeSearchScope.ALL -> searchResults
            HomeSearchScope.TRACKS -> searchResults
            HomeSearchScope.DOWNLOADED -> searchResults.filter { item ->
                val lowerTitle = item.title.trim().lowercase(Locale.ROOT)
                downloadedScopeSnapshot.containsKey("$lowerTitle::${item.artist.trim().lowercase(Locale.ROOT)}") ||
                    downloadedScopeTitles.contains(lowerTitle)
            }
            HomeSearchScope.ARTIST -> searchResults.filter { item ->
                if (query.isBlank()) true else item.artist.contains(query.trim(), ignoreCase = true)
            }
            HomeSearchScope.ALBUM -> searchResults.filter { item ->
                if (query.isBlank()) true else item.album.contains(query.trim(), ignoreCase = true)
            }
        }
    }

    val context = LocalContext.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val onPlayDiscoveryItem = remember(viewModel, keyboardController, focusManager) {
        { item: SearchResultItem ->
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
            viewModel.playSearchResult(item, openFullPlayer = true)
        }
    }
    val onAddToQueueDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            viewModel.addSearchResultToQueue(item)
            android.widget.Toast.makeText(context, "Added '${item.title}' to Queue", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val onStartArtistRadioDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            viewModel.startArtistRadio(item.artist, item.title)
            android.widget.Toast.makeText(context, "Starting Artist Radio for ${item.artist}...", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val onDownloadDiscoveryItem = remember(viewModel) {
        { item: SearchResultItem -> viewModel.downloadSingle(item) }
    }
    val onAddToPlaylistDiscoveryItem = remember(viewModel, context) {
        { item: SearchResultItem ->
            val onlineTrack = PlaylistOnlineTrack(
                playlistId = 0L,
                identityKey = "${item.provider}:${item.id}",
                title = item.title,
                artist = item.artist,
                album = item.album,
                durationSeconds = item.durationSeconds,
                albumArtUrl = item.coverUrl,
                provider = item.provider,
                searchId = item.id,
                isrc = item.isrc,
                artistId = item.artistId,
                trackNumber = item.trackNumber,
                orderIndex = 0
            )
            onlineTrackToAddToPlaylist = onlineTrack
            showOnlineTrackPlaylistPicker = true
        }
    }
    val onClearSearch = remember(viewModel) { { viewModel.clearSearch() } }
    val onRefreshHomeData = remember(viewModel) { { viewModel.refreshHomeData(); Unit } }
    val currentChart = remember(trendingCharts, selectedChartId) {
        trendingCharts.find { it.id == selectedChartId } ?: trendingCharts.firstOrNull()
    }
    val chartLastUpdatedAt by viewModel.chartLastUpdatedAt.collectAsStateWithLifecycle()
    val currentChartUpdatedAtMs = currentChart?.let { chartLastUpdatedAt[it.id] } ?: 0L
    var freshnessNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(currentChartUpdatedAtMs) {
        if (currentChartUpdatedAtMs > 0L) {
            while (true) {
                freshnessNowMs = System.currentTimeMillis()
                delay(60_000L)
            }
        }
    }
    val scopedSearchKeys = remember(scopedSearchResults) {
        buildUniqueHomeLazyKeys(scopedSearchResults) { "sr_${it.provider}_${it.id}" }
    }
    val chartTrackKeys = remember(currentChart) {
        val tracks = currentChart?.tracks.orEmpty()
        buildUniqueHomeLazyKeys(tracks) { "ct_${it.provider}_${it.id}" }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(isActivePage) {
        if (isActivePage) {
            viewModel.refreshHomeDiscovery(forceRefresh = false)
        }
    }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshHomeDiscovery(forceRefresh = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(homeListState, false)
        }
    }
    androidx.compose.runtime.LaunchedEffect(homeListState) {
        androidx.compose.runtime.snapshotFlow { homeListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(homeListState, scrolling)
            }
    }

    if (showPlayPlaylistUrlDialog) {
        HomePlayPlaylistUrlDialog(
            viewModel = viewModel,
            appColors = appColors,
            onDismiss = { showPlayPlaylistUrlDialog = false }
        )
    }

    if (showOnlineTrackPlaylistPicker && onlineTrackToAddToPlaylist != null) {
        val track = onlineTrackToAddToPlaylist!!
        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
        var newPlaylistName by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = {
                showOnlineTrackPlaylistPicker = false
                onlineTrackToAddToPlaylist = null
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "Add to Playlist",
                    color = appColors.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = track.title,
                    color = appColors.textSecondary,
                    fontSize = 13.sp,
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
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        placeholder = { Text("New playlist name...", color = appColors.textMuted, fontSize = 13.sp) },
                        singleLine = true,
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = newPlaylistName.trim()
                            if (clean.isNotBlank()) {
                                viewModel.createPlaylistAndAddOnlineTracks(clean, listOf(track))
                                showOnlineTrackPlaylistPicker = false
                                onlineTrackToAddToPlaylist = null
                                android.widget.Toast.makeText(context, "Created \"$clean\"", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = newPlaylistName.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        ),
                        shape = ObsidianShapes.Dp14,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Create", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (playlists.isEmpty()) {
                    Text(
                        text = "No playlists yet. Create one above.",
                        color = appColors.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Surface(
                        shape = ObsidianShapes.Dp16,
                        color = Color.Transparent,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            itemsIndexed(
                                items = playlists,
                                key = { idx, pl -> "pl_${pl.id}_$idx" }
                            ) { _, pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .pressSpring(scaleDown = 0.98f)
                                        .clickable {
                                            viewModel.addOnlineTrackToPlaylist(pl.id, track)
                                            showOnlineTrackPlaylistPicker = false
                                            onlineTrackToAddToPlaylist = null
                                            android.widget.Toast.makeText(context, "Added to \"${pl.name}\"", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = pl.name,
                                            color = appColors.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Playlist",
                                            color = appColors.textSecondary,
                                            fontSize = 11.5.sp,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Icon(
                                        imageVector = Icons.Default.NavigateNext,
                                        contentDescription = null,
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    PullToRefreshBox(
        state = pullToRefreshState,
        isRefreshing = isRefreshingHome,
        onRefresh = onRefreshHomeData,
        indicator = {
            ObsidianPullToRefreshIndicator(
                state = pullToRefreshState,
                isRefreshing = isRefreshingHome
            )
        },
        modifier = modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = homeListState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
        item(key = "home_top_spacer", contentType = "spacer") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(4.dp))
                HomeOfflineBannerSlot(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }
        }

        // Search / Paste URL Input Field
        item(key = "home_search_header", contentType = "search_header") {
            val colorScheme = androidx.compose.material3.MaterialTheme.colorScheme
            val unfocusedBorderColor = remember(colorScheme.outlineVariant) {
                colorScheme.outlineVariant.copy(alpha = 0.55f)
            }
            val handleQueryChange = remember(viewModel) { { next: String -> viewModel.onQueryChange(next) } }
            val handleOpenRecognition = remember(viewModel) { { viewModel.showSongRecognition(true) } }
            val handlePasteClipboard = remember(context, viewModel) {
                {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = try {
                        if (clipboard?.hasPrimaryClip() == true && (clipboard.primaryClip?.itemCount ?: 0) > 0) {
                            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                        } else null
                    } catch (e: Exception) {
                        com.anuj.obsidian.ObsidianCrashLogger.logException(e, "HomeScreen.HomeScreen - attempt")
                        null
                    }
                    if (!clip.isNullOrBlank()) {
                        viewModel.onQueryChange(clip)
                        viewModel.executeSearch()
                    }
                }
            }
            val handleExecuteSearch = remember(keyboardController, focusManager, viewModel) {
                {
                    keyboardController?.hide()
                    focusManager.clearFocus(force = true)
                    viewModel.executeSearch()
                }
            }
            val handleSelectSuggestion = remember(keyboardController, focusManager, viewModel) {
                { suggestion: String ->
                    keyboardController?.hide()
                    focusManager.clearFocus(force = true)
                    viewModel.applyHistoryQuery(suggestion)
                }
            }
            val handleSelectScope = remember { { scope: HomeSearchScope -> selectedSearchScope = scope } }
            val searchKeyboardOptions = remember { KeyboardOptions(imeAction = ImeAction.Search) }
            val searchKeyboardActions = remember(handleExecuteSearch) {
                KeyboardActions(onSearch = { handleExecuteSearch() })
            }

            Column(modifier = Modifier.homeSectionEntrance(0)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ObsidianShapes.Dp28)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong))
                        .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        .pressSpring(scaleDown = 0.98f, shape = ObsidianShapes.Dp28)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = handleQueryChange,
                        placeholder = {
                            Text(
                                text = "Search songs or artists...",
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
                                tint = appColors.primaryLight,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        // The M3 text field lays out only ONE measurable in this slot: all
                        // action buttons must stay inside this Row or they are silently dropped
                        // (only the last sibling was rendered, crammed over the hint text).
                        trailingIcon = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                if (query.isNotBlank()) {
                                    IconButton(
                                        onClick = onClearSearch,
                                        modifier = Modifier.size(width = 36.dp, height = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Clear,
                                            contentDescription = "Clear input",
                                            tint = appColors.textSecondary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = handleOpenRecognition,
                                    modifier = Modifier
                                        .size(width = 36.dp, height = 48.dp)
                                        .testTag("home_song_recognition_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = "Recognize Playing Music",
                                        tint = appColors.primaryLight,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = handlePasteClipboard,
                                    modifier = Modifier
                                        .size(width = 36.dp, height = 48.dp)
                                        .testTag("paste_clipboard_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentPaste,
                                        contentDescription = "Paste from clipboard",
                                        tint = appColors.primaryLight,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                    keyboardOptions = searchKeyboardOptions,
                    keyboardActions = searchKeyboardActions,
                    singleLine = true,
                    shape = HomeSearchInputShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = appColors.primary,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("url_search_input")
                ) // Close Box
            }
            HomeAutocompleteSuggestionsSlot(
                    viewModel = viewModel,
                    query = query,
                    appColors = appColors,
                    onSelectSuggestion = handleSelectSuggestion
                )

                // Search Scoping Filter Chips (isolated slot subscribes to track count only when visible)
                HomeSearchScopeChipsSlot(
                    viewModel = viewModel,
                    visible = query.isNotBlank() || searchResults.isNotEmpty(),
                    searchResults = searchResults,
                    selectedSearchScope = selectedSearchScope,
                    onSelectScope = handleSelectScope,
                    appColors = appColors
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Quick Action Buttons Row — Theme-Aware M3 Tonal Pill Capsules
                val quickActionShape = ObsidianShapes.Dp22
                val secondaryActionColors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    contentColor = appColors.textPrimary
                )
                val secondaryActionBorder = remember(colorScheme.outlineVariant) {
                    BorderStroke(0.75.dp, colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                if (searchResults.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("search_results_action_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                viewModel.playWholePlaylist(scopedSearchResults, shuffle = false)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("play_whole_playlist_btn")
                        ) {
                            Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Play All", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                viewModel.playWholePlaylist(scopedSearchResults, shuffle = true)
                            },
                            colors = secondaryActionColors,
                            border = secondaryActionBorder,
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("shuffle_playlist_btn")
                        ) {
                            Icon(imageVector = Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Shuffle", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                viewModel.queueAlbum(scopedSearchResults)
                                android.widget.Toast.makeText(context, "Added ${scopedSearchResults.size} track(s) to Queue", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            colors = secondaryActionColors,
                            border = secondaryActionBorder,
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("queue_all_btn")
                        ) {
                            Icon(imageVector = Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = appColors.textPrimary, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Queue", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                scopedSearchResults.forEach { viewModel.downloadSingle(it) }
                                android.widget.Toast.makeText(context, "Started ${scopedSearchResults.size} download(s)", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            colors = secondaryActionColors,
                            border = secondaryActionBorder,
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("download_all_btn")
                        ) {
                            Icon(imageVector = Icons.Default.ArrowDownward, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Save", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus(force = true)
                                viewModel.executeSearch()
                            },
                            colors = secondaryActionColors,
                            border = secondaryActionBorder,
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("scrape_search_btn")
                        ) {
                            if (isSearching) {
                                ObsidianLoadingSpinner(
                                    size = 15.dp,
                                    color = appColors.primary,
                                    strokeWidth = 2.dp,
                                    trackColor = appColors.textSecondary.copy(alpha = 0.25f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Extracting...", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            } else {
                                Icon(imageVector = Icons.Default.FlashOn, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Search", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus(force = true)
                                viewModel.executeSearch()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1.1f)
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("scrape_search_btn")
                        ) {
                            if (isSearching) {
                                ObsidianLoadingSpinner(
                                    size = 16.dp,
                                    color = appColors.onPrimary,
                                    strokeWidth = 2.dp,
                                    trackColor = appColors.onPrimary.copy(alpha = 0.25f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Extracting...", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            } else {
                                Icon(imageVector = Icons.Default.FlashOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Search", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        Button(
                            onClick = { showPlayPlaylistUrlDialog = true },
                            colors = secondaryActionColors,
                            border = secondaryActionBorder,
                            shape = quickActionShape,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .pressSpring(scaleDown = 0.95f)
                                .testTag("open_playlist_dialog_quick_btn")
                        ) {
                            Icon(imageVector = Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Playlist Link", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // Top Picks for You — Tall Rounded Gradient Poster Cards (Cupertino Apple Music iOS 18 style)
        if (searchResults.isEmpty() && !isSearching && query.isBlank()) {
            item(key = "home_top_picks_for_you", contentType = "top_picks_for_you") {
                Box(modifier = Modifier.homeSectionEntrance(1)) {
                    HomeTopPicksSection(
                        viewModel = viewModel,
                        appColors = appColors
                    )
                }
            }
        }

        // Expressive Editorial 2x2 Quick-Access Bento Grid (Home Idle State)
        if (searchResults.isEmpty() && !isSearching && query.isBlank()) {
            item(key = "home_quick_bento_grid", contentType = "quick_bento_grid") {
                Box(modifier = Modifier.homeSectionEntrance(2)) {
                    HomeQuickBentoGrid(
                        viewModel = viewModel,
                        appColors = appColors
                    )
                }
            }
        }

        // Search Results Section
        if (isSearching) {
            item(key = "home_searching_skeleton", contentType = "skeleton") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "SEARCHING REAL-TIME...",
                        color = appColors.primary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    TrackListSkeleton(count = 5)
                }
            }
        } else if (query.isNotBlank() && scopedSearchResults.isEmpty()) {
            item(key = "home_search_empty", contentType = "empty_state") {
                ObsidianEmptyState(
                    icon = Icons.Default.SearchOff,
                    title = "No Tracks Found",
                    subtitle = "No results found for \"$query\". Try checking the spelling, artist name, or paste a track link.",
                    actionLabel = "Clear Search",
                    actionIcon = Icons.Default.Clear,
                    onActionClick = onClearSearch,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        } else if (scopedSearchResults.isNotEmpty()) {
            item(key = "home_search_results_header", contentType = "section_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HomeSectionTitle(
                            text = if (selectedSearchScope == HomeSearchScope.ALL) "Search Results" else "${selectedSearchScope.label} Results"
                        )
                        Text(
                            text = "${scopedSearchResults.size}",
                            color = appColors.textMuted,
                            fontFamily = ObsidianTheme.monoFont,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    val clearChipShape = ObsidianShapes.Dp10
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .pressSpring(scaleDown = 0.94f, shape = clearChipShape)
                            .clickable(onClick = onClearSearch)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Clear",
                            color = appColors.primaryLight,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            itemsIndexed(
                items = scopedSearchResults,
                key = { index, _ -> scopedSearchKeys.getOrElse(index) { "sr_fallback_$index" } },
                contentType = { _, _ -> "search_result" }
            ) { index, item ->
                HomeSearchResultItemRow(
                    item = item,
                    rank = null,
                    downloadedIndexState = downloadedIndexState,
                    onPlayItem = onPlayDiscoveryItem,
                    onAddToQueueItem = onAddToQueueDiscoveryItem,
                    onStartArtistRadioItem = onStartArtistRadioDiscoveryItem,
                    onDownloadItem = onDownloadDiscoveryItem,
                    onAddToPlaylistItem = onAddToPlaylistDiscoveryItem
                )
            }
        }

        
        // Discovery content & Recent Searches (each feed collects its own StateFlow inside its own slot)
        if (searchResults.isEmpty() && !isSearching) {
            // Trending in India (Live synced from Apple Music India RSS & JioSaavn India charts)
            item(key = "discovery_trending_india", contentType = "carousel") {
                Column(modifier = Modifier.fillMaxWidth().homeSectionEntrance(3)) {
                    HomeRecentSearchesSlot(
                        viewModel = viewModel,
                        appColors = appColors
                    )
                    HomeDiscoveryCarouselSlot(
                        itemsFlow = viewModel.trendingInIndia,
                        title = "Trending in India 🇮🇳",
                        subtitle = "Live Bollywood, Punjabi & Indian Top Hits",
                        badgeText = if (isRefreshingHome) "SYNCING..." else "INDIA LIVE",
                        isRefreshingHome = isRefreshingHome,
                        appColors = appColors,
                        onPlayItem = onPlayDiscoveryItem,
                        onDownloadItem = onDownloadDiscoveryItem
                    )
                }
            }

            // Featured This Week (Picked dynamically from online lists)
            item(key = "discovery_featured_week", contentType = "carousel") {
                Box(modifier = Modifier.homeSectionEntrance(4)) {
                    HomeDiscoveryCarouselSlot(
                        itemsFlow = viewModel.featuredThisWeek,
                        title = "Featured This Week",
                        subtitle = "Live new releases & global highlights",
                        badgeText = if (isRefreshingHome) "SYNCING..." else "LIVE",
                        isRefreshingHome = isRefreshingHome,
                        appColors = appColors,
                        onPlayItem = onPlayDiscoveryItem,
                        onDownloadItem = onDownloadDiscoveryItem
                    )
                }
            }
        }
        
        // If search results are empty & not currently searching, display FOR YOU section
        if (searchResults.isEmpty() && !isSearching) {
            item(key = "home_made_for_you_section", contentType = "for_you_section") {
                HomeMadeForYouSection(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }
        }

        // Playlists & Albums shelf with its own Top / Mine / Albums selector
        if (searchResults.isEmpty() && !isSearching && query.isBlank()) {
            item(key = "home_playlist_album_hub", contentType = "playlist_album_hub") {
                HomePlaylistAlbumHub(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }
            item(key = "home_youtube_playlists", contentType = "youtube_playlists") {
                HomeYouTubePlaylistsSection(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }
        }

        // If search results are empty & not currently searching, display TRENDING CHARTS section
        if (searchResults.isEmpty() && !isSearching) {
            if (isChartsLoading && trendingCharts.isEmpty()) {
                item(key = "home_charts_skeleton", contentType = "skeleton") {
                    HomeChartSkeleton()
                }
            } else {
                // Trending Charts — Premium Spotify-style hero header
                item(key = "home_charts_header", contentType = "charts_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.BottomStart
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.TrendingUp,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    HomeSectionTitle(text = "Trending Charts")
                                }
                                Surface(
                                    shape = HomeRefreshChipShape,
                                    color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                    tonalElevation = 0.dp,
                                    border = BorderStroke(
                                        0.75.dp,
                                        androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    ),
                                    modifier = Modifier
                                        .pressSpring(scaleDown = 0.92f, shape = HomeRefreshChipShape)
                                        .clickable(
                                            enabled = !isRefreshingHome && !isChartsLoading,
                                            onClick = onRefreshHomeData
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isRefreshingHome || isChartsLoading) {
                                            ObsidianLoadingSpinner(
                                                size = 11.dp,
                                                color = appColors.primary,
                                                strokeWidth = 1.5.dp
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "Updating...",
                                                color = appColors.textPrimary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        } else {
                                            Text(
                                                text = "Refresh Live",
                                                color = appColors.textPrimary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Chart Categories Horizontal Scroll
                    val chartKeys = remember(trendingCharts) {
                        buildUniqueHomeLazyKeys(trendingCharts) { "chart_${it.id}" }
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            items = trendingCharts,
                            key = { index, _ -> chartKeys.getOrElse(index) { "chart_fallback_$index" } },
                            contentType = { _, _ -> "trending_chart" }
                        ) { _, chart ->
                            val isSelected = chart.id == selectedChartId
                            val colorSpec = if (isReducedMotion) snap<Color>() else MotionSpec.SpringColor
                            val chipContainerColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    appColors.primary.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                                },
                                animationSpec = colorSpec,
                                label = "home_chart_chip_bg_${chart.id}"
                            )
                            val chipBorderColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    appColors.primary.copy(alpha = 0.30f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                },
                                animationSpec = colorSpec,
                                label = "home_chart_chip_border_${chart.id}"
                            )
                            val chipTextColor by animateColorAsState(
                                targetValue = if (isSelected) appColors.primary else appColors.textPrimary,
                                animationSpec = colorSpec,
                                label = "home_chart_chip_text_${chart.id}"
                            )
                            Surface(
                                shape = HomeGlassShape20,
                                color = chipContainerColor,
                                border = BorderStroke(0.75.dp, chipBorderColor),
                                modifier = Modifier
                                    .bounceClickable(scaleDown = 0.94f) { viewModel.selectChart(chart.id) }
                                    .semantics { selected = isSelected }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(text = chart.iconEmoji, fontSize = 13.sp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = chart.title,
                                        color = chipTextColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Selected Chart Header & Action Row
                    if (currentChart != null) {
                        Surface(
                            shape = HomeGlassShape14,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                            tonalElevation = 0.dp,
                            border = BorderStroke(
                                0.75.dp,
                                androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = currentChart.title,
                                        color = appColors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = currentChart.subtitle,
                                        color = appColors.textMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (currentChartUpdatedAtMs > 0L) {
                                        Text(
                                            text = com.anuj.obsidian.util.formatUpdatedAgo(
                                                lastUpdatedMs = currentChartUpdatedAtMs,
                                                nowMs = freshnessNowMs
                                            ),
                                            color = appColors.textMuted.copy(alpha = 0.75f),
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (currentChart.tracks.isNotEmpty()) {
                                        Button(
                                            onClick = {
                                                currentChart.tracks.firstOrNull()?.let { first ->
                                                    viewModel.playSearchResult(first, openFullPlayer = true)
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = appColors.primary.copy(alpha = 0.22f),
                                                contentColor = appColors.primary
                                            ),
                                            shape = HomeChartActionBtnShape,
                                            modifier = Modifier.height(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text(
                                                text = "Play All",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Button(
                                        onClick = { viewModel.downloadTrendingChart(currentChart) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(currentChart.badgeColorHex).copy(alpha = 0.25f),
                                            contentColor = Color(currentChart.badgeColorHex)
                                        ),
                                        shape = HomeChartActionBtnShape,
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Get Chart (${currentChart.tracks.size})",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Trending Chart Tracks
            if (currentChart != null) {
                itemsIndexed(
                    items = currentChart.tracks,
                    key = { index, _ -> chartTrackKeys.getOrElse(index) { "ct_fallback_$index" } },
                    contentType = { _, _ -> "chart_track" }
                ) { index, item ->
                    HomeSearchResultItemRow(
                        item = item,
                        rank = index + 1,
                        downloadedIndexState = downloadedIndexState,
                        onPlayItem = onPlayDiscoveryItem,
                        onAddToQueueItem = onAddToQueueDiscoveryItem,
                        onStartArtistRadioItem = onStartArtistRadioDiscoveryItem,
                        onDownloadItem = onDownloadDiscoveryItem,
                        onAddToPlaylistItem = onAddToPlaylistDiscoveryItem
                    )
                }
            }

            // Quick Search Suggestions below (isolated slot)
            item(key = "home_popular_search_queries", contentType = "popular_queries") {
                HomePopularSearchQueriesSlot(
                    viewModel = viewModel,
                    appColors = appColors
                )
            }
        }
    }

        // Active Downloads Queue Section (Isolated composable prevents download ticks from recomposing HomeScreen)
        item(key = "home_download_queue_section", contentType = "home_download_queue") {
            HomeDownloadQueueSection(
                viewModel = viewModel,
                appColors = appColors
            )
        }

        item(key = "home_made_by_anuj_footer", contentType = "made_by_anuj_footer") {
            com.anuj.obsidian.ui.components.MadeByAnujFooter(
                title = "AUVELIS AUDIO",
                subtitle = "Sound Without Compromise",
                accentColor = appColors.primary,
                modifier = Modifier.padding(top = 10.dp)
            )
        }

        item(key = "home_bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(160.dp))
        }
    }
}
}

}

@Composable
private fun HomeSearchResultItemRow(
    item: SearchResultItem,
    rank: Int?,
    downloadedIndexState: State<com.anuj.obsidian.util.DownloadedTrackIndex>,
    onPlayItem: (SearchResultItem) -> Unit,
    onAddToQueueItem: (SearchResultItem) -> Unit,
    onStartArtistRadioItem: (SearchResultItem) -> Unit,
    onDownloadItem: (SearchResultItem) -> Unit,
    onAddToPlaylistItem: (SearchResultItem) -> Unit
) {
    val lookupKey = remember(item.title, item.artist) {
        "${item.title.trim().lowercase(Locale.ROOT)}::${item.artist.trim().lowercase(Locale.ROOT)}"
    }
    // Exact match first, then normalized-title + artist-compatible match, so decorated
    // online titles ("(feat. X)", " - Remastered") still recognize an installed song.
    val isDownloaded by remember(lookupKey) {
        androidx.compose.runtime.derivedStateOf {
            downloadedIndexState.value.find(item.title, item.artist) != null
        }
    }
    val onPlay = remember(item, onPlayItem) { { onPlayItem(item) } }
    val onAddToQueue = remember(item, onAddToQueueItem) { { onAddToQueueItem(item) } }
    val onStartArtistRadio = remember(item, onStartArtistRadioItem) { { onStartArtistRadioItem(item) } }
    val onDownload = remember(item, onDownloadItem) { { onDownloadItem(item) } }
    val onAddToPlaylist = remember(item, onAddToPlaylistItem) { { onAddToPlaylistItem(item) } }

    SearchResultCard(
        item = item,
        rank = rank,
        isDownloaded = isDownloaded,
        onPlay = onPlay,
        onAddToQueue = onAddToQueue,
        onStartArtistRadio = onStartArtistRadio,
        onDownload = onDownload,
        onAddToPlaylist = onAddToPlaylist
    )
}

private const val HomeEntranceSectionCap = 5
private const val HomeEntranceStaggerMs = 40L

/**
 * One-shot fade + 12dp rise for the leading home sections. GPU-only (graphicsLayer),
 * plays once per lazy key, snaps under reduced motion and is skipped unless the
 * lifecycle is at least STARTED. No layout animation, no per-frame allocation.
 */
@Composable
private fun Modifier.homeSectionEntrance(index: Int): Modifier {
    if (index >= HomeEntranceSectionCap) return this
    if (LocalReducedMotion.current ||
        !androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    ) {
        return this
    }
    var hasEntered by rememberSaveable { mutableStateOf(false) }
    val progress = remember { Animatable(if (hasEntered) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (hasEntered) return@LaunchedEffect
        if (index > 0) delay(index * HomeEntranceStaggerMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 260, easing = MotionSpec.EasingEmphasizedDecelerate)
        )
        hasEntered = true
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 12.dp.toPx()
    }
}
