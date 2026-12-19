package com.anuj.obsidian.ui.screens

import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.FileNodeItem
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.FastScrollSection
import com.anuj.obsidian.ui.components.FormatChip
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildIndexedAlphabeticalSections
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface
import com.anuj.obsidian.ui.viewmodel.FolderBrowserViewModel
import com.anuj.obsidian.util.formatFixed
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.anuj.obsidian.ui.components.mornye.MornyeTextField
import com.anuj.obsidian.ui.components.mornye.MornyeFilledTonalButton
import com.anuj.obsidian.ui.components.mornye.MornyeGlassFilterChip
import com.anuj.obsidian.ui.components.mornye.MornyeCircularProgress
import com.anuj.obsidian.ui.components.mornye.MornyeIconButton
import com.anuj.obsidian.ui.components.mornye.MornyeButton
import com.anuj.obsidian.ui.components.mornye.MornyeTopAppBar

private val FolderParentRowShape = ObsidianShapes.Dp10
private val FolderItemRowShape = ObsidianShapes.Dp12
private val FolderTrackIconShape = ObsidianShapes.Dp8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderHierarchyScreen(
    viewModel: ObsidianViewModel,
    onBack: () -> Unit,
    folderBrowserViewModel: FolderBrowserViewModel = viewModel()
) {
    val context = LocalContext.current
    val appColors = ObsidianTheme.colors
    val folderSettingsSlice by remember(viewModel) {
        viewModel.settings
            .map { Triple(it.linkedMusicFolders, it.customDownloadFolderUri, it.hiddenLibraryFolders) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let {
            Triple(it.linkedMusicFolders, it.customDownloadFolderUri, it.hiddenLibraryFolders)
        }
    )
    val (linkedMusicFolders, customDownloadFolderUri, hiddenLibraryFolders) = folderSettingsSlice
    val syncingFolders by viewModel.syncingFolders.collectAsStateWithLifecycle()
    val playingTrackState by remember(viewModel) {
        viewModel.playerState
            .map { it.currentTrack?.id to it.isPlaying }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { it.currentTrack?.id to it.isPlaying }
    )
    val (currentPlayingId, isPlaybackActive) = playingTrackState
    val folderDateFormat = remember { SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()) }

    val storageRootPath = remember {
        runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull()
            ?: context.getExternalFilesDir(null)?.absolutePath
            ?: context.filesDir.absolutePath
    }
    val appMusicDirPath = remember {
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.absolutePath
            ?: context.filesDir.absolutePath
    }
    val publicMusicDirPath = remember {
        runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)?.absolutePath }.getOrNull()
            ?: appMusicDirPath
    }
    val publicDownloadsDirPath = remember {
        runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.absolutePath }.getOrNull()
            ?: appMusicDirPath
    }

    var currentPath by remember { mutableStateOf(appMusicDirPath) }
    var hasResolvedInitialDir by remember { mutableStateOf(false) }
    val navigationBackStack = remember { mutableStateListOf<String>() }
    var subfolders by remember { mutableStateOf<List<FileNodeItem>>(emptyList()) }
    var audioFiles by remember { mutableStateOf<List<DownloadedTrack>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var loadGeneration by remember { mutableLongStateOf(0L) }
    var forceReloadNonce by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val folderListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val breadcrumbScrollState = rememberScrollState()
    val playFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        viewModel.playPickedAudioFiles(uris)
    }
    val launchPlayFilesPicker = { playFilesLauncher.launch(arrayOf("audio/*")) }

    LaunchedEffect(folderListState) {
        snapshotFlow { folderListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(false)
        }
    }

    // Resolve readable public Music directory strictly off the main thread on first open
    LaunchedEffect(Unit) {
        if (!hasResolvedInitialDir) {
            val resolvedStart = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (publicMusicDirPath.isNotBlank() &&
                    runCatching { File(publicMusicDirPath).let { it.exists() && it.canRead() } }.getOrDefault(false)
                ) {
                    publicMusicDirPath
                } else {
                    appMusicDirPath
                }
            }
            hasResolvedInitialDir = true
            if (resolvedStart != currentPath) {
                currentPath = resolvedStart
            }
        }
    }

    var currentFolderName by remember(currentPath) {
        val quickName = if (currentPath.startsWith("content://")) {
            Uri.decode(currentPath.substringAfterLast('/')).ifBlank { "SAF Folder" }
        } else {
            currentPath.trimEnd('/').substringAfterLast('/').ifBlank { "Root Storage" }
        }
        mutableStateOf(quickName)
    }

    var canReadFsParent by remember { mutableStateOf(false) }
    var parentFsPath by remember { mutableStateOf<String?>(null) }

    val navigateUp: () -> Unit = {
        if (navigationBackStack.isNotEmpty()) {
            currentPath = navigationBackStack.removeAt(navigationBackStack.lastIndex)
        } else if (currentPath.startsWith("content://")) {
            onBack()
        } else {
            val cachedParent = parentFsPath
            if (canReadFsParent && !cachedParent.isNullOrBlank()) {
                currentPath = cachedParent
            } else {
                onBack()
            }
        }
    }

    BackHandler(enabled = navigationBackStack.isNotEmpty()) {
        if (navigationBackStack.isNotEmpty()) {
            currentPath = navigationBackStack.removeAt(navigationBackStack.lastIndex)
        }
    }

    val reloadDirectory: () -> Unit = {
        forceReloadNonce++
    }

    LaunchedEffect(currentPath, forceReloadNonce) {
        val myGen = ++loadGeneration
        val targetPath = currentPath
        val forceRefresh = forceReloadNonce > 0
        isLoading = true

        // Resolve SAF folder name + parent readability off the main thread
        val (resolvedName, parentReadable, resolvedParentPath) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val name = if (targetPath.startsWith("content://")) {
                runCatching {
                    val uri = Uri.parse(targetPath)
                    androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.name
                        ?: androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri)?.name
                        ?: Uri.decode(targetPath.substringAfterLast('/'))
                }.getOrDefault("SAF Folder")
            } else {
                targetPath.trimEnd('/').substringAfterLast('/').ifBlank { "Root Storage" }
            }
            val pFile = if (!targetPath.startsWith("content://") && targetPath != storageRootPath && targetPath != "/") {
                runCatching { File(targetPath).parentFile }.getOrNull()
            } else null
            val pReadable = pFile != null && runCatching { pFile.exists() && pFile.canRead() }.getOrDefault(false)
            Triple(name, pReadable, if (pReadable) pFile?.absolutePath else null)
        }

        val (dirs, files) = folderBrowserViewModel.getDirectoryContents(
            path = targetPath,
            libraryTracks = viewModel.tracks.value,
            forceRefresh = forceRefresh
        )
        // Guard against stale async results overwriting a newer directory navigation
        if (myGen == loadGeneration && currentPath == targetPath) {
            currentFolderName = resolvedName
            canReadFsParent = parentReadable
            parentFsPath = resolvedParentPath
            subfolders = dirs
            audioFiles = files
            isLoading = false
            runCatching { folderListState.scrollToItem(0) }
        }
    }

    // Path segments for breadcrumb navigation
    val pathSegments = remember(currentPath) {
        if (currentPath.startsWith("content://")) {
            val breadcrumbs = mutableListOf<Pair<String, String>>()
            breadcrumbs.add(Pair(currentFolderName, currentPath))
            breadcrumbs
        } else {
            val parts = currentPath.trim('/').split('/')
            val breadcrumbs = mutableListOf<Pair<String, String>>()
            var accumulated = ""
            for (part in parts) {
                accumulated += "/$part"
                breadcrumbs.add(Pair(part, accumulated))
            }
            breadcrumbs
        }
    }

    val currentPathNormalized = remember(currentPath) {
        com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(currentPath)
    }
    val isCurrentFolderSyncing = syncingFolders.contains(currentPathNormalized)
    val isFolderLinked = remember(currentPathNormalized, linkedMusicFolders) {
        linkedMusicFolders.any {
            com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(it.first) == currentPathNormalized
        }
    }
    val isCurrentFolderHidden = remember(currentPathNormalized, hiddenLibraryFolders) {
        currentPathNormalized in hiddenLibraryFolders
    }

    val isLargeFolder = subfolders.size + audioFiles.size > 150
    val syncFilteredSubfolders = remember(subfolders, searchQuery, isLargeFolder) {
        if (isLargeFolder) emptyList()
        else if (searchQuery.isBlank()) subfolders
        else subfolders.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }
    val syncFilteredAudioFiles = remember(audioFiles, searchQuery, isLargeFolder) {
        if (isLargeFolder) emptyList()
        else if (searchQuery.isBlank()) audioFiles
        else audioFiles.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }
    var asyncFilteredSubfolders by remember { mutableStateOf<List<FileNodeItem>>(emptyList()) }
    var asyncFilteredAudioFiles by remember { mutableStateOf<List<DownloadedTrack>>(emptyList()) }
    LaunchedEffect(subfolders, audioFiles, searchQuery, isLargeFolder) {
        if (!isLargeFolder) return@LaunchedEffect
        val dirsSnapshot = subfolders
        val filesSnapshot = audioFiles
        val q = searchQuery
        val (fDirs, fFiles) = withContext(Dispatchers.Default) {
            val d = if (q.isBlank()) dirsSnapshot else dirsSnapshot.filter { it.name.contains(q, ignoreCase = true) }
            val f = if (q.isBlank()) filesSnapshot else filesSnapshot.filter {
                it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
            }
            d to f
        }
        asyncFilteredSubfolders = fDirs
        asyncFilteredAudioFiles = fFiles
    }
    val filteredSubfolders = if (isLargeFolder) asyncFilteredSubfolders else syncFilteredSubfolders
    val filteredAudioFiles = if (isLargeFolder) asyncFilteredAudioFiles else syncFilteredAudioFiles

    Scaffold(
        topBar = {
            MornyeTopAppBar(
                title = {
                    Column {
                        Text("Folder Tree Explorer", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            text = currentFolderName,
                            color = appColors.primary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    MornyeIconButton(onClick = navigateUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = appColors.textPrimary)
                    }
                },
                actions = {
                    MornyeIconButton(onClick = launchPlayFilesPicker) {
                        Icon(Icons.Default.LibraryMusic, contentDescription = "Play audio files", tint = appColors.primary)
                    }
                    MornyeIconButton(onClick = {
                        reloadDirectory()
                        Toast.makeText(context, "Refreshed folder tree", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = appColors.primary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appColors.background,
                    titleContentColor = appColors.textPrimary
                )
            )
        },
        containerColor = appColors.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Quick Root Jump Shortcuts
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val jumpToPath: (String) -> Unit = { target ->
                    scope.launch {
                        val reachable = if (target.startsWith("content://")) {
                            true
                        } else {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { File(target).exists() }.getOrDefault(false)
                            }
                        }
                        if (reachable) {
                            navigationBackStack.clear()
                            currentPath = target
                        } else {
                            Toast.makeText(context, "Directory unavailable", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                QuickJumpChip("🎵 Music", publicMusicDirPath, currentPath, jumpToPath)
                QuickJumpChip("📥 Downloads", publicDownloadsDirPath, currentPath, jumpToPath)
                QuickJumpChip("💾 App Music", appMusicDirPath, currentPath, jumpToPath)
                QuickJumpChip("📱 Storage Root", storageRootPath, currentPath, jumpToPath)
                if (customDownloadFolderUri.isNotBlank()) {
                    QuickJumpChip("📁 Custom SAF", customDownloadFolderUri, currentPath, jumpToPath)
                }
            }

            // Breadcrumbs Navigation Bar
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp10,
                        containerColor = appColors.surfaceCard
                    ),
                shape = ObsidianShapes.Dp10,
                color = Color.Transparent
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(breadcrumbScrollState)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (currentPath.startsWith("content://")) Icons.Default.FolderSpecial else Icons.Default.Storage,
                        contentDescription = "Root",
                        tint = appColors.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))

                    pathSegments.forEachIndexed { index, pair ->
                        Text(
                            text = pair.first,
                            color = if (pair.second == currentPath) appColors.primary else appColors.textSecondary,
                            fontWeight = if (pair.second == currentPath) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clip(ObsidianShapes.Dp4)
                                .clickable { 
                                    if (pair.second != currentPath) {
                                        navigationBackStack.add(currentPath)
                                        currentPath = pair.second 
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                        if (index < pathSegments.size - 1) {
                            Text(" / ", color = appColors.textMuted, fontSize = 12.sp)
                        }
                    }
                }
            }

            LaunchedEffect(currentPath) {
        kotlinx.coroutines.delay(60L)
        runCatching { breadcrumbScrollState.animateScrollTo(breadcrumbScrollState.maxValue) }
    }

    // Quick Actions & Directory Overview Header Card
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .obsidianMaterialSurface(
                        shape = ObsidianShapes.Dp12,
                        containerColor = appColors.surfaceCard,
                        elevated = true
                    ),
                shape = ObsidianShapes.Dp12,
                color = Color.Transparent
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = currentFolderName,
                            color = appColors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${subfolders.size} subfolders • ${audioFiles.size} tracks in folder",
                            color = appColors.textSecondary,
                            fontSize = 12.sp
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MornyeGlassFilterChip(
                            selected = !isCurrentFolderHidden,
                            onClick = {
                                viewModel.toggleFolderVisibility(currentPathNormalized)
                                Toast.makeText(
                                    context,
                                    if (isCurrentFolderHidden) "Showing $currentFolderName in Library" else "Hidden $currentFolderName from Library",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            label = {
                                Text(
                                    text = if (isCurrentFolderHidden) "Hidden" else "Visible",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isCurrentFolderHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isCurrentFolderHidden) "Show folder in Library" else "Hide folder from Library",
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = appColors.surfaceElevated,
                                labelColor = appColors.textSecondary,
                                iconColor = appColors.textSecondary,
                                selectedContainerColor = appColors.primary.copy(alpha = 0.2f),
                                selectedLabelColor = appColors.primary,
                                selectedLeadingIconColor = appColors.primary
                            )
                        )

                        MornyeGlassFilterChip(
                            selected = isCurrentFolderSyncing,
                            onClick = {
                                if (!isCurrentFolderSyncing) {
                                    viewModel.syncSpecificFolder(
                                        folderUriOrPath = currentPath,
                                        displayName = currentFolderName,
                                        pruneMissing = true,
                                        ensureLinked = false,
                                        context = context
                                    ) { result ->
                                        reloadDirectory()
                                        Toast.makeText(
                                            context,
                                            com.anuj.obsidian.ui.components.formatFolderSyncSummary(result),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            label = {
                                Text(
                                    text = if (isCurrentFolderSyncing) "Syncing" else "Sync",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            leadingIcon = {
                                if (isCurrentFolderSyncing) {
                                    MornyeCircularProgress(
                                        color = appColors.primary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = "Sync $currentFolderName",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = appColors.surfaceElevated,
                                labelColor = appColors.textPrimary,
                                iconColor = appColors.primary,
                                selectedContainerColor = appColors.primary.copy(alpha = 0.2f),
                                selectedLabelColor = appColors.primary
                            )
                        )

                        // Auto-sync folder toggle
                        MornyeGlassFilterChip(
                            selected = isFolderLinked,
                            onClick = {
                                if (isFolderLinked) {
                                    viewModel.removeLinkedMusicFolder(currentPath, null)
                                    Toast.makeText(context, "Unlinked folder from auto-sync", Toast.LENGTH_SHORT).show()
                                } else {
                                    viewModel.addLinkedMusicFolder(currentPath, currentFolderName)
                                    Toast.makeText(context, "Linked folder to auto-sync", Toast.LENGTH_SHORT).show()
                                }
                            },
                            label = {
                                Text(
                                    text = if (isFolderLinked) "Linked" else "+ Link",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isFolderLinked) Icons.Default.Check else Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = appColors.primary.copy(alpha = 0.2f),
                                selectedLabelColor = appColors.primary,
                                selectedLeadingIconColor = appColors.primary
                            )
                        )
                    }

                    // Directory Quick Play & Shuffle Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MornyeButton(
                            onClick = {
                                viewModel.playFolder(currentPath, shuffle = false)
                                Toast.makeText(context, "Playing folder recursively: $currentFolderName", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).height(48.dp).pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp10),
                            shape = ObsidianShapes.Dp10,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = appColors.primary,
                                contentColor = appColors.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play Folder", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }

                        MornyeFilledTonalButton(
                            onClick = {
                                viewModel.playFolder(currentPath, shuffle = true)
                                Toast.makeText(context, "Shuffling folder recursively: $currentFolderName", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).height(44.dp).pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp10),
                            shape = ObsidianShapes.Dp10,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = appColors.surfaceElevated,
                                contentColor = appColors.textPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shuffle Folder", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Search filter field
            MornyeTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filter items in this folder...", color = appColors.textMuted, fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        MornyeIconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .height(50.dp),
                shape = ObsidianShapes.Dp10,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = appColors.surfaceBorder,
                    focusedContainerColor = appColors.surfaceCard,
                    unfocusedContainerColor = appColors.surfaceCard,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                ),
                singleLine = true
            )

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MornyeCircularProgress(color = appColors.primary)
                }
            } else {
                val hasParent = navigationBackStack.isNotEmpty() || canReadFsParent
                val parentSlotCount = if (hasParent) 1 else 0
                val dirHeaderCount = if (filteredSubfolders.isNotEmpty()) 1 else 0
                val trackHeaderCount = if (filteredAudioFiles.isNotEmpty()) 1 else 0
                val totalFolderItems = filteredSubfolders.size + filteredAudioFiles.size
                val syncFolderSections = remember(
                    filteredSubfolders,
                    filteredAudioFiles,
                    parentSlotCount,
                    dirHeaderCount,
                    trackHeaderCount
                ) {
                    if (totalFolderItems == 0 || totalFolderItems > 150) {
                        emptyList()
                    } else {
                        buildIndexedAlphabeticalSections(
                            itemCount = totalFolderItems,
                            labelAt = { idx ->
                                if (idx < filteredSubfolders.size) {
                                    filteredSubfolders[idx].name
                                } else {
                                    filteredAudioFiles[idx - filteredSubfolders.size].title
                                }
                            },
                            lazyIndexAt = { idx ->
                                if (idx < filteredSubfolders.size) {
                                    parentSlotCount + dirHeaderCount + idx
                                } else {
                                    parentSlotCount + dirHeaderCount + filteredSubfolders.size + trackHeaderCount + (idx - filteredSubfolders.size)
                                }
                            }
                        )
                    }
                }
                var asyncFolderSections by remember { mutableStateOf<List<FastScrollSection>>(emptyList()) }
                LaunchedEffect(filteredSubfolders, filteredAudioFiles, parentSlotCount, dirHeaderCount, trackHeaderCount) {
                    if (totalFolderItems <= 150) {
                        if (asyncFolderSections.isNotEmpty()) asyncFolderSections = emptyList()
                        return@LaunchedEffect
                    }
                    val dirs = filteredSubfolders
                    val files = filteredAudioFiles
                    val pCount = parentSlotCount
                    val dCount = dirHeaderCount
                    val tCount = trackHeaderCount
                    asyncFolderSections = withContext(Dispatchers.Default) {
                        val total = dirs.size + files.size
                        if (total == 0) emptyList()
                        else buildIndexedAlphabeticalSections(
                            itemCount = total,
                            labelAt = { idx -> if (idx < dirs.size) dirs[idx].name else files[idx - dirs.size].title },
                            lazyIndexAt = { idx ->
                                if (idx < dirs.size) pCount + dCount + idx
                                else pCount + dCount + dirs.size + tCount + (idx - dirs.size)
                            }
                        )
                    }
                }
                val folderSections = if (totalFolderItems > 150) asyncFolderSections else syncFolderSections
                val maxFolderLazyIndex = (parentSlotCount + dirHeaderCount + filteredSubfolders.size + trackHeaderCount + filteredAudioFiles.size - 1)
                    .coerceAtLeast(0)

                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = folderListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = if (totalFolderItems >= 8) 26.dp else 16.dp,
                            top = 8.dp,
                            bottom = 8.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // "Up to Parent" button
                        if (hasParent) {
                        item(key = "parent_nav_item", contentType = "parent_nav") {
                            val isReducedMotion = com.anuj.obsidian.ui.animation.isObsidianReducedMotion()
                            Row(
                                modifier = Modifier
                                    .then(
                                        if (isReducedMotion) Modifier
                                        else Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = null,
                                            placementSpec = MotionSpec.SpringSmoothIntOffset
                                        )
                                    )
                                    .fillMaxWidth()
                                    .clip(FolderParentRowShape)
                                    .background(appColors.surfaceElevated, FolderParentRowShape)
                                    .clickable { navigateUp() }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ArrowUpward,
                                    contentDescription = "Up",
                                    tint = appColors.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = ".. [Parent Folder]",
                                    color = appColors.textSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    // Section header: Subfolders
                    if (filteredSubfolders.isNotEmpty()) {
                        item(key = "directories_header", contentType = "section_header") {
                            Text(
                                text = "DIRECTORIES (${filteredSubfolders.size})",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }

                        itemsIndexed(
                            items = filteredSubfolders,
                            key = { index, folder -> "dir_${folder.path}_$index" },
                            contentType = { _, _ -> "folder_node" }
                        ) { _, folder ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        shape = FolderItemRowShape
                                        clip = true
                                    }
                                    .background(appColors.surfaceCard, FolderItemRowShape)
                                    .border(0.75.dp, appColors.primary.copy(alpha = 0.14f), FolderItemRowShape)
                                    .clickable {
                                        navigationBackStack.add(currentPath)
                                        currentPath = folder.path
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .background(appColors.primary.copy(alpha = 0.15f), FolderParentRowShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = appColors.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.name,
                                        color = appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val folderMeta = remember(folder.audioCount, folder.subfolderCount, folder.lastModified) {
                                        buildString {
                                            if (folder.audioCount > 0) append("${folder.audioCount} audio tracks • ")
                                            if (folder.subfolderCount > 0) append("${folder.subfolderCount} subfolders • ")
                                            append(folderDateFormat.format(Date(folder.lastModified)))
                                        }
                                    }
                                    Text(
                                        text = folderMeta,
                                        color = appColors.textSecondary,
                                        fontSize = 11.5.sp,
                                        maxLines = 1
                                    )
                                }

                                val normSubPath = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(folder.path)
                                val isSubSyncing = syncingFolders.contains(normSubPath)

                                // Sync specific subfolder button
                                MornyeIconButton(
                                    onClick = {
                                        viewModel.syncSpecificFolder(
                                            folderUriOrPath = folder.path,
                                            displayName = folder.name,
                                            pruneMissing = true,
                                            ensureLinked = false,
                                            context = context
                                        ) { result ->
                                            reloadDirectory()
                                            Toast.makeText(
                                                context,
                                                com.anuj.obsidian.ui.components.formatFolderSyncSummary(result),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    enabled = !isSubSyncing,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    if (isSubSyncing) {
                                        MornyeCircularProgress(
                                            color = appColors.primary,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Sync,
                                            contentDescription = "Sync ${folder.name}",
                                            tint = appColors.textSecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }

                                // Quick Play folder button
                                MornyeIconButton(
                                    onClick = {
                                        viewModel.playFolder(folder.path, shuffle = false)
                                        Toast.makeText(context, "Playing folder: ${folder.name}", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Play Folder",
                                        tint = appColors.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Section header: Audio Files
                    if (filteredAudioFiles.isNotEmpty()) {
                        item(key = "audio_tracks_header", contentType = "section_header") {
                            Text(
                                text = "AUDIO TRACKS (${filteredAudioFiles.size})",
                                color = appColors.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                            )
                        }

                        itemsIndexed(
                            items = filteredAudioFiles,
                            key = { index, track ->
                                if (track.id > 0L) "track_${track.id}_$index" else "track_${track.localFilePath.ifBlank { "${track.title}_${track.artist}" }}_$index"
                            },
                            contentType = { _, _ -> "track_node" }
                        ) { _, track ->
                            val isCurrentTrack = currentPlayingId != null && currentPlayingId == track.id
                            val rowBg = if (isCurrentTrack) appColors.primary.copy(alpha = 0.18f) else appColors.surfaceCard
                            val rowBorder = if (isCurrentTrack) appColors.primary.copy(alpha = 0.42f) else appColors.surfaceBorder.copy(alpha = 0.50f)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        shape = FolderItemRowShape
                                        clip = true
                                    }
                                    .background(rowBg, FolderItemRowShape)
                                    .border(0.75.dp, rowBorder, FolderItemRowShape)
                                    .clickable { viewModel.playTrackFromList(track, filteredAudioFiles) }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            if (isCurrentTrack) appColors.primary else appColors.surfaceBorder,
                                            FolderTrackIconShape
                                        )
                                        .clip(FolderTrackIconShape)
                                ) {
                                    Icon(
                                        imageVector = if (isCurrentTrack && isPlaybackActive) Icons.Default.GraphicEq else Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = if (isCurrentTrack) appColors.onPrimary else appColors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    AsyncImage(
                                        model = track,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        color = if (isCurrentTrack) appColors.primary else appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sizeTenths = kotlin.math.round(track.fileSizeMb.coerceAtLeast(0f) * 10f).toInt()
                                    Text(
                                        text = "${track.format} • ${sizeTenths / 10}.${sizeTenths % 10} MB • ${formatDuration(track.durationSeconds)}",
                                        color = appColors.textSecondary,
                                        fontSize = 11.5.sp
                                    )
                                }

                                FormatChip(
                                    text = track.format,
                                    color = if (track.format.equals("FLAC", true)) Color(0xFFF5A623) else appColors.primary
                                )

                                MornyeIconButton(
                                    onClick = { com.anuj.obsidian.util.TrackShareHelper.shareTrack(context, track) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = "Share ${track.title}",
                                        tint = appColors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (filteredSubfolders.isEmpty() && filteredAudioFiles.isEmpty()) {
                        item(key = "empty_state", contentType = "empty_state") {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(160.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Default.FolderOpen,
                                        contentDescription = null,
                                        tint = appColors.textMuted,
                                        modifier = Modifier.size(40.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text("No subfolders or audio files in this directory", color = appColors.textSecondary, fontSize = 13.sp)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        MornyeButton(
                                            onClick = launchPlayFilesPicker,
                                            shape = ObsidianShapes.Dp10,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = appColors.primary,
                                                contentColor = appColors.onPrimary
                                            )
                                        ) {
                                            Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Play files", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                        MornyeFilledTonalButton(
                                            onClick = reloadDirectory,
                                            shape = ObsidianShapes.Dp10,
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = appColors.surfaceElevated,
                                                contentColor = appColors.textPrimary
                                            )
                                        ) {
                                            Text("Refresh", fontSize = 12.5.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }

                    ObsidianVerticalFastScroller(
                        listState = folderListState,
                        itemCount = totalFolderItems,
                        headerOffset = parentSlotCount + dirHeaderCount,
                        maxDataLazyIndex = maxFolderLazyIndex,
                        sections = folderSections,
                        proportionalLabelAt = { idx -> "#${idx + 1}" },
                        bottomClearance = 16.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickJumpChip(
    label: String,
    targetPath: String,
    currentPath: String,
    onClick: (String) -> Unit
) {
    val isSelected = currentPath.startsWith(targetPath)
    Surface(
        shape = FolderParentRowShape,
        color = Color.Transparent,
        modifier = Modifier
            .pressSpring(scaleDown = 0.94f, shape = FolderParentRowShape)
            .obsidianMaterialSurface(
                shape = FolderParentRowShape,
                containerColor = ObsidianTheme.colors.surfaceCard,
                elevated = isSelected,
                accentTint = if (isSelected) ObsidianTheme.colors.primary else null,
                accentBlend = if (isSelected) 0.16f else 0f,
                borderColor = if (isSelected) ObsidianTheme.colors.primary.copy(alpha = 0.55f) else null
            )
            .clickable {
                if (targetPath.isNotBlank()) {
                    onClick(targetPath)
                }
            }
    ) {
        Text(
            text = label,
            color = if (isSelected) ObsidianTheme.colors.primary else ObsidianTheme.colors.textPrimary,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 11.5.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return "${formatFixed(mb, 1)} MB"
}

