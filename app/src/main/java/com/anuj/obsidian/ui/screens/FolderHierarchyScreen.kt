package com.anuj.obsidian.ui.screens

import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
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
import coil.request.ImageRequest
import coil.size.Precision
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
import com.anuj.obsidian.ui.components.ObsidianChoiceChip
import com.anuj.obsidian.ui.components.ObsidianLoadingSpinner
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildIndexedAlphabeticalSections
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.viewmodel.FolderBrowserViewModel
import com.anuj.obsidian.util.formatFixed
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(folderListState, scrolling)
            }
    }
    DisposableEffect(Unit) {
        onDispose {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setListScrolling(folderListState, false)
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
            TopAppBar(
                title = {
                    Column {
                        Text("Folder Tree Explorer", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            text = currentFolderName,
                            color = appColors.primary,
                            fontSize = DesignTokens.Type.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = navigateUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = appColors.textPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = launchPlayFilesPicker) {
                        Icon(Icons.Default.LibraryMusic, contentDescription = "Play audio files", tint = appColors.primary)
                    }
                    IconButton(onClick = {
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
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = ObsidianShapes.Dp10,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)) {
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
                            fontSize = DesignTokens.Type.caption,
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
                            Text(" / ", color = appColors.textMuted, fontSize = DesignTokens.Type.caption)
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
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = ObsidianShapes.Dp20,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)) {
                Column(modifier = Modifier.padding(DesignTokens.Spacing.md), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            fontSize = DesignTokens.Type.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ObsidianChoiceChip(
                            label = if (isCurrentFolderHidden) "Hidden" else "Visible",
                            selected = !isCurrentFolderHidden,
                            onClick = {
                                viewModel.toggleFolderVisibility(currentPathNormalized)
                                Toast.makeText(
                                    context,
                                    if (isCurrentFolderHidden) "Showing $currentFolderName in Library" else "Hidden $currentFolderName from Library",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isCurrentFolderHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isCurrentFolderHidden) "Show folder in Library" else "Hide folder from Library",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        )

                        ObsidianChoiceChip(
                            label = if (isCurrentFolderSyncing) "Syncing" else "Sync",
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
                                            com.anuj.obsidian.ui.screens.formatFolderSyncSummary(result),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            leadingIcon = {
                                if (isCurrentFolderSyncing) {
                                    ObsidianLoadingSpinner(
                                        size = 14.dp,
                                        strokeWidth = 2.dp,
                                        trackColor = Color.Transparent
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = "Sync $currentFolderName",
                                        tint = appColors.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        )

                        // Auto-sync folder toggle
                        ObsidianChoiceChip(
                            label = if (isFolderLinked) "Linked" else "+ Link",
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
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isFolderLinked) Icons.Default.Check else Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        )
                    }

                    // Directory Quick Play & Shuffle Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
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
                            Text("Play Folder", fontSize = DesignTokens.Type.body, fontWeight = FontWeight.Bold)
                        }

                        FilledTonalButton(
                            onClick = {
                                viewModel.playFolder(currentPath, shuffle = true)
                                Toast.makeText(context, "Shuffling folder recursively: $currentFolderName", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).height(48.dp).pressSpring(scaleDown = 0.96f, shape = ObsidianShapes.Dp10),
                            shape = ObsidianShapes.Dp10,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                contentColor = appColors.textPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Shuffle Folder", fontSize = DesignTokens.Type.body, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Search filter field
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filter items in this folder...", color = appColors.textMuted, fontSize = DesignTokens.Type.caption) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = appColors.primary, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .height(50.dp),
                shape = ObsidianShapes.Dp14,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = appColors.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                ),
                singleLine = true
            )

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ObsidianLoadingSpinner(size = 28.dp)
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
                            end = if (totalFolderItems >= 8) 24.dp else 16.dp,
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
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong), FolderParentRowShape)
                                    .pressSpring(scaleDown = 0.97f, shape = FolderParentRowShape)
                                    .clickable { navigateUp() }
                                    .padding(DesignTokens.Spacing.md),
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
                                    fontSize = DesignTokens.Type.body,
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
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong), FolderItemRowShape)
                                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), FolderItemRowShape)
                                    .pressSpring(scaleDown = 0.97f, shape = FolderItemRowShape)
                                    .clickable {
                                        navigationBackStack.add(currentPath)
                                        currentPath = folder.path
                                    }
                                    .padding(DesignTokens.Spacing.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .background(appColors.primary.copy(alpha = 0.14f), FolderParentRowShape)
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
                                        fontSize = DesignTokens.Type.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val normSubPath = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(folder.path)
                                val isSubSyncing = syncingFolders.contains(normSubPath)

                                // Sync specific subfolder button
                                IconButton(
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
                                                com.anuj.obsidian.ui.screens.formatFolderSyncSummary(result),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    enabled = !isSubSyncing,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    if (isSubSyncing) {
                                        ObsidianLoadingSpinner(
                                            size = 18.dp,
                                            strokeWidth = 2.dp,
                                            trackColor = Color.Transparent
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
                                IconButton(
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
                            val rowBg = if (isCurrentTrack) appColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                            val rowBorder = if (isCurrentTrack) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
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
                                    .padding(DesignTokens.Spacing.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            if (isCurrentTrack) appColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                            FolderTrackIconShape
                                        )
                                        .clip(FolderTrackIconShape)
                                ) {
                                    val artModel = remember(track.id, track.albumArtUrl, track.localFilePath, context) {
                                        ImageRequest.Builder(context)
                                            .data(track)
                                            .memoryCacheKey(
                                                "thumb_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}"
                                            )
                                            .size(128)
                                            .precision(Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    }
                                    var artLoaded by remember(artModel) { mutableStateOf(false) }
                                    if (!artLoaded) {
                                        Icon(
                                            imageVector = if (isCurrentTrack && isPlaybackActive) Icons.Default.GraphicEq else Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            tint = if (isCurrentTrack) appColors.onPrimary else appColors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    AsyncImage(
                                        model = artModel,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        onSuccess = { artLoaded = true },
                                        onError = { artLoaded = false },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        color = if (isCurrentTrack) appColors.primary else appColors.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = DesignTokens.Type.body,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sizeTenths = kotlin.math.round(track.fileSizeMb.coerceAtLeast(0f) * 10f).toInt()
                                    Text(
                                        text = "${track.format} • ${sizeTenths / 10}.${sizeTenths % 10} MB • ${formatDuration(track.durationSeconds)}",
                                        color = appColors.textSecondary,
                                        fontSize = DesignTokens.Type.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                FormatChip(
                                    text = track.format,
                                    color = if (track.format.equals("FLAC", true)) Color(0xFFF5A623) else appColors.primary
                                )

                                IconButton(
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
                                    Text("No subfolders or audio files in this directory", color = appColors.textSecondary, fontSize = DesignTokens.Type.body)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = launchPlayFilesPicker,
                                            shape = ObsidianShapes.Dp10,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = appColors.primary,
                                                contentColor = appColors.onPrimary
                                            )
                                        ) {
                                            Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Play files", fontSize = DesignTokens.Type.body, fontWeight = FontWeight.Bold)
                                        }
                                        FilledTonalButton(
                                            onClick = reloadDirectory,
                                            shape = ObsidianShapes.Dp10,
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                                contentColor = appColors.textPrimary
                                            )
                                        ) {
                                            Text("Refresh", fontSize = DesignTokens.Type.body)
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
        border = BorderStroke(0.75.dp, if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
        modifier = Modifier
            .pressSpring(scaleDown = 0.94f, shape = FolderParentRowShape)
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
            fontSize = DesignTokens.Type.caption,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return "${formatFixed(mb, 1)} MB"
}

