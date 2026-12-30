package com.anuj.obsidian

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.LocalNavAnimatedVisibilityScope
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.drawLayoutBounds
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.player.BackgroundVisualizerLayer
import com.anuj.obsidian.ui.haptics.BindObsidianHapticHostView
import com.anuj.obsidian.ui.haptics.ObsidianHapticService
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.screens.YouTubePlaylistDetailHost
import com.anuj.obsidian.ui.theme.MyApplicationTheme
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val RecedeCornerShapes = Array(29) { RoundedCornerShape(it.dp) }
private val DragCornerShapes = Array(20) { RoundedCornerShape((it * 2).dp) }

class MainActivity : ComponentActivity() {
    private val incomingIntentFlow = kotlinx.coroutines.flow.MutableStateFlow<android.content.Intent?>(null)
    private var isCloseAppReceiverRegistered = false

    private val permissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val outcome = com.anuj.obsidian.util.ObsidianPermissionHelper.classifyResults(permissions)
        if (!outcome.mediaDenied && !outcome.notificationsDenied && !outcome.recordAudioDenied) {
            android.util.Log.d("MainActivity", "Permissions granted")
        } else if (outcome.mediaDenied) {
            android.widget.Toast.makeText(
                this,
                getString(R.string.perm_media_denied_msg),
                android.widget.Toast.LENGTH_LONG
            ).show()
        } else if (outcome.notificationsDenied) {
            android.widget.Toast.makeText(
                this,
                getString(R.string.perm_notification_denied_msg),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    private val closeAppReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == ObsidianPlaybackService.ACTION_CLOSE_APP) {
                finishAffinity()
                finishAndRemoveTask()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val filter = android.content.IntentFilter(ObsidianPlaybackService.ACTION_CLOSE_APP)
            androidx.core.content.ContextCompat.registerReceiver(this, closeAppReceiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            isCloseAppReceiverRegistered = true
        } catch (e: Exception) {
            isCloseAppReceiverRegistered = false
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "MainActivity.registerCloseAppReceiver - attempt")
        }
        // Explicitly enforce hardware acceleration at the Window level
        runCatching {
            window?.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            )
        }
        // Safe guard enableEdgeToEdge for custom OEM ROMs (MIUI, EMUI, ColorOS)
        try {
            enableEdgeToEdge()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "MainActivity.onCreate - attempt")
            android.util.Log.w("MainActivity", "Failed to configure edge-to-edge: ${e.message}")
        }

        incomingIntentFlow.value = intent

        val crashState = CrashLoopManager.readState(this)
        com.anuj.obsidian.ui.animation.ObsidianJankMonitor.attachIfDebug(this)

        setContent {
            if (crashState.isCrashLoopActive) {
                val resetScope = rememberCoroutineScope()
                var isResetInProgress by remember { androidx.compose.runtime.mutableStateOf(false) }
                var resetFeedbackMessage by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
                var isResetError by remember { androidx.compose.runtime.mutableStateOf(false) }

                CrashLoopScreen(
                    errorText = crashState.crashMessage,
                    isResetInProgress = isResetInProgress,
                    resetFeedbackMessage = resetFeedbackMessage,
                    isResetError = isResetError,
                    onRestartWithoutWiping = {
                        CrashLoopManager.restartWithoutWiping(this)
                        val startIntent = CrashLoopManager.buildRelaunchIntent(this)
                        if (startIntent != null) {
                            runCatching { startActivity(startIntent) }
                                .onFailure { err ->
                                    ObsidianCrashLogger.logException(err, "MainActivity.CrashLoopRestart")
                                    Toast.makeText(this, "Unable to relaunch cleanly. Reopen Auvelis manually.", Toast.LENGTH_LONG).show()
                                }
                        }
                        finish()
                    },
                    onReset = {
                        if (!isResetInProgress) {
                            isResetInProgress = true
                            resetFeedbackMessage = "Verifying backup before resetting cache..."
                            isResetError = false
                            resetScope.launch {
                                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching {
                                        CrashLoopManager.backupAndResetAppData(this@MainActivity)
                                    }.getOrElse { err ->
                                        ObsidianCrashLogger.logException(err, "MainActivity.CrashLoopReset")
                                        CrashResetResult(
                                            success = false,
                                            errorMessage = err.message ?: "Unexpected reset error"
                                        )
                                    }
                                }
                                isResetInProgress = false
                                if (result.success) {
                                    resetFeedbackMessage = "Verified backup saved. Relaunching Auvelis..."
                                    isResetError = false
                                    // backupAndResetAppData closed Room and deleted the DB files; the process still holds
                                    // the old container (closed AppDatabase/repository/player), so relaunch in a fresh process.
                                    val startIntent = CrashLoopManager.buildRelaunchIntent(this@MainActivity)
                                    if (startIntent != null) {
                                        val alarmArmed = runCatching {
                                            val pi = android.app.PendingIntent.getActivity(
                                                this@MainActivity,
                                                9001,
                                                startIntent,
                                                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                                            )
                                            val am = getSystemService(android.app.AlarmManager::class.java)
                                            if (am == null) false else {
                                                am.set(
                                                    android.app.AlarmManager.ELAPSED_REALTIME,
                                                    android.os.SystemClock.elapsedRealtime() + 500L,
                                                    pi
                                                )
                                                true
                                            }
                                        }.onFailure { err ->
                                            ObsidianCrashLogger.logException(err, "MainActivity.CrashLoopResetLaunch")
                                        }.getOrDefault(false)
                                        if (!alarmArmed) {
                                            // Alarm fallback: startActivity before killing this process still hands off to a fresh process.
                                            runCatching { startActivity(startIntent) }
                                                .onFailure { err ->
                                                    ObsidianCrashLogger.logException(err, "MainActivity.CrashLoopResetLaunch")
                                                    Toast.makeText(this@MainActivity, "Reset complete, please reopen Auvelis manually.", Toast.LENGTH_LONG).show()
                                                }
                                        }
                                    }
                                    finish()
                                    android.os.Process.killProcess(android.os.Process.myPid())
                                } else {
                                    isResetError = true
                                    val reason = result.errorMessage ?: "verification failed"
                                    val preservationNote = when {
                                        result.originalsIntact && result.backupVerified ->
                                            "Original database and verified backup were both preserved."
                                        result.originalsIntact ->
                                            "Original database and settings remain untouched."
                                        result.backupVerified ->
                                            "Reset partially failed after saving verified backup (${result.backupDir?.name ?: "backup"})."
                                        else ->
                                            "Reset state could not be verified."
                                    }
                                    resetFeedbackMessage = "Reset did not complete ($reason). $preservationNote"
                                    Toast.makeText(
                                        this@MainActivity,
                                        if (result.originalsIntact) {
                                            "Reset aborted — original data preserved."
                                        } else if (result.backupVerified) {
                                            "Partial reset — verified backup preserved."
                                        } else {
                                            "Reset failed — check storage state."
                                        },
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } else {
                val glassViewModel: ObsidianViewModel = viewModel()
                val glassSettings by glassViewModel.settings.collectAsStateWithLifecycle()
                CompositionLocalProvider(
                    com.anuj.obsidian.ui.theme.LocalGlassIntensity provides
                        if (glassSettings.liquidGlassEnabled) glassSettings.liquidGlassIntensity else 0f
                ) {
                    ObsidianApp(
                        incomingIntentFlow = incomingIntentFlow,
                        onRequestStartupPermissions = { requestMissingRuntimePermissionsIfNeeded() }
                    )
                }
            }
        }
        // Compose draws the entire opaque edge-to-edge background; drop redundant Window fill to cut GPU overdraw
        runCatching { window?.setBackgroundDrawable(null) }
    }

    private fun requestMissingRuntimePermissionsIfNeeded() {
        val requiredPermissions = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            requiredPermissions.add(android.Manifest.permission.READ_MEDIA_AUDIO)
            requiredPermissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requiredPermissions.add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
            if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P) {
                requiredPermissions.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        try {
            val missingPermissions = requiredPermissions.filter { perm ->
                androidx.core.content.ContextCompat.checkSelfPermission(this, perm) != android.content.pm.PackageManager.PERMISSION_GRANTED
            }.toTypedArray()
            if (missingPermissions.isNotEmpty()) {
                permissionLauncher.launch(missingPermissions)
            }
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "MainActivity.requestMissingRuntimePermissionsIfNeeded")
            android.util.Log.w("MainActivity", "Permission verification notice: ${e.message}")
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntentFlow.value = intent
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isCloseAppReceiverRegistered) {
            try {
                unregisterReceiver(closeAppReceiver)
                isCloseAppReceiverRegistered = false
            } catch (e: IllegalArgumentException) {
                ObsidianCrashLogger.logWarning("MainActivity", "closeAppReceiver was not registered: ${e.message}")
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "MainActivity.onDestroy - unregisterReceiver failed")
            }
        }
        if (isFinishing) {
            ObsidianCrashLogger.logMessage("MainActivity is finishing - releasing idle player state")
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            val player = ObsidianApplication.getPlayerManagerOrNull() ?: return
            val repo = ObsidianApplication.getRepositoryOrNull() ?: return
            val snapshot = player.buildSessionSnapshot()
            if (snapshot != null) {
                repo.savePlaybackSessionSnapshot(snapshot, urgent = true)
            } else {
                val currentTrack = player.getCurrentTrack()
                if (currentTrack != null) {
                    val currentPosSec = player.getCurrentPositionMs() / 1000f
                    repo.saveLastPlaybackState(currentTrack, currentPosSec)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "Failed saving playback state in onStop: ${e.message}")
        }
    }
}

@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ObsidianApp(
    incomingIntentFlow: kotlinx.coroutines.flow.StateFlow<android.content.Intent?> = kotlinx.coroutines.flow.MutableStateFlow(null),
    onRequestStartupPermissions: () -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val viewModel: ObsidianViewModel = viewModel()

    // Auto-update: check GitHub releases a few seconds after launch, then surface a popup.
    val updateInfo by viewModel.updateInfo.collectAsStateWithLifecycle(null)
    var showUpdateDialog by remember(updateInfo) { mutableStateOf(updateInfo != null) }
    LaunchedEffect(updateInfo) {
        if (updateInfo != null) showUpdateDialog = true
    }
    LaunchedEffect(Unit) {
        delay(3000)
        viewModel.checkForUpdates()
    }

    ObsidianCrashRecoveryEffect(context)



    val currentTab by viewModel.currentTab.collectAsStateWithLifecycle()
    val isEnrichmentSheetVisible by viewModel.isEnrichmentSheetVisible.collectAsStateWithLifecycle()
    val isSongRecognitionVisible by viewModel.isSongRecognitionVisible.collectAsStateWithLifecycle()
    val rootPlayerShell by remember(viewModel) {
        viewModel.playerState
            .map { st ->
                RootPlayerShellState(
                    hasCurrentTrack = st.currentTrack != null,
                    currentTrackId = st.currentTrack?.id,
                    isFullPlayerVisible = st.isFullPlayerVisible,
                    isPlaying = st.isPlaying,
                    isBlockingTabSwipeOverlayOpen = st.isFullPlayerVisible ||
                        st.isLyricsVisible ||
                        st.isImmersiveVisualizerVisible ||
                        st.isVisualizerSelectorVisible ||
                        st.isTagInspectorVisible
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.let { st ->
            RootPlayerShellState(
                hasCurrentTrack = st.currentTrack != null,
                currentTrackId = st.currentTrack?.id,
                isFullPlayerVisible = st.isFullPlayerVisible,
                isPlaying = st.isPlaying,
                isBlockingTabSwipeOverlayOpen = st.isFullPlayerVisible ||
                    st.isLyricsVisible ||
                    st.isImmersiveVisualizerVisible ||
                    st.isVisualizerSelectorVisible ||
                    st.isTagInspectorVisible
            )
        }
    )
    val rootSettings by remember(viewModel) {
        viewModel.settings
            .map { s ->
                RootShellSettingsSlice(
                    themeMode = s.themeMode,
                    themePreset = s.themePreset,
                    customPrimaryColor = s.customPrimaryColor,
                    customSecondaryColor = s.customSecondaryColor,
                    customBackgroundColor = s.customBackgroundColor,
                    dynamicMaterialYouEnabled = s.dynamicMaterialYouEnabled,
                    showLayoutBounds = s.showLayoutBounds,
                    offlineMode = s.offlineMode,
                    hasCompletedOnboarding = s.hasCompletedOnboarding,
                    visualizerPerformanceMode = s.visualizerPerformanceMode,
                    visualizerFpsLimit = s.visualizerFpsLimit,
                    visualizerMasterEnabled = s.visualizerMasterEnabled,
                    backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                    visualizerShowEverywhere = s.visualizerShowEverywhere,
                    visualizerAlpha = s.visualizerAlpha,
                    lastVisualizerPresetId = s.lastVisualizerPresetId,
                    visualizerColorMode = s.visualizerColorMode
                )
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.let { s ->
            RootShellSettingsSlice(
                themeMode = s.themeMode,
                themePreset = s.themePreset,
                customPrimaryColor = s.customPrimaryColor,
                customSecondaryColor = s.customSecondaryColor,
                customBackgroundColor = s.customBackgroundColor,
                dynamicMaterialYouEnabled = s.dynamicMaterialYouEnabled,
                showLayoutBounds = s.showLayoutBounds,
                offlineMode = s.offlineMode,
                hasCompletedOnboarding = s.hasCompletedOnboarding,
                visualizerPerformanceMode = s.visualizerPerformanceMode,
                visualizerFpsLimit = s.visualizerFpsLimit,
                visualizerMasterEnabled = s.visualizerMasterEnabled,
                backgroundVisualizerEnabled = s.backgroundVisualizerEnabled,
                visualizerShowEverywhere = s.visualizerShowEverywhere,
                visualizerAlpha = s.visualizerAlpha,
                lastVisualizerPresetId = s.lastVisualizerPresetId,
                visualizerColorMode = s.visualizerColorMode
            )
        }
    )
    var hasCheckedStartupPermissions by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(rootSettings.hasCompletedOnboarding) {
        if (rootSettings.hasCompletedOnboarding && !hasCheckedStartupPermissions) {
            hasCheckedStartupPermissions = true
            onRequestStartupPermissions()
        }
    }
    val themeSettings = remember(
        rootSettings.themeMode,
        rootSettings.themePreset,
        rootSettings.customPrimaryColor,
        rootSettings.customSecondaryColor,
        rootSettings.customBackgroundColor,
        rootSettings.dynamicMaterialYouEnabled
    ) {
        com.anuj.obsidian.data.model.AppSettings(
            themeMode = rootSettings.themeMode,
            themePreset = rootSettings.themePreset,
            customPrimaryColor = rootSettings.customPrimaryColor,
            customSecondaryColor = rootSettings.customSecondaryColor,
            customBackgroundColor = rootSettings.customBackgroundColor,
            dynamicMaterialYouEnabled = rootSettings.dynamicMaterialYouEnabled
        )
    }

    val primaryTabs = remember { listOf(AppTab.HOME, AppTab.LIBRARY, AppTab.QUEUE, AppTab.DISCOVER) }
    val mainPagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = primaryTabs.indexOf(currentTab).coerceAtLeast(0),
        pageCount = { primaryTabs.size }
    )

    // Sync when pager settles on a new page (from user swipe gesture) — primitive Int encoding avoids per-frame Pair boxing
    LaunchedEffect(mainPagerState) {
        androidx.compose.runtime.snapshotFlow {
            if (mainPagerState.isScrollInProgress) -1 else mainPagerState.settledPage
        }
            .distinctUntilChanged()
            .collect { settled ->
                if (settled >= 0) {
                    val targetTab = primaryTabs.getOrNull(settled)
                    val activeTab = viewModel.currentTab.value
                    if (targetTab != null && targetTab != activeTab && primaryTabs.contains(activeTab)) {
                        viewModel.setTab(targetTab)
                    }
                }
            }
    }

    // Sync when currentTab is changed programmatically with smooth slight-eased slide.
    // For multi-hop jumps (>1 page away), snap adjacent first so skipped heavy tabs never compose mid-flight.
    LaunchedEffect(currentTab) {
        val targetIndex = primaryTabs.indexOf(currentTab)
        val currentIdx = mainPagerState.currentPage
        if (targetIndex >= 0 && targetIndex != currentIdx) {
            // Direct spring across any distance — the old staging-page jump
            // teleported to an intermediate page before animating.
            mainPagerState.animateScrollToPage(
                page = targetIndex,
                animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.TabTransitionSpec
            )
        }
    }

    val backPressedOnce = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val activity = context as? androidx.activity.ComponentActivity
    
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    ObsidianLifecyclePerformanceEffect(
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        context = context,
        visualizerPerformanceMode = rootSettings.visualizerPerformanceMode,
        visualizerFpsLimit = rootSettings.visualizerFpsLimit,
        visualizerMasterEnabled = rootSettings.visualizerMasterEnabled
    )
    
    var isGlobalSearchVisible by remember { androidx.compose.runtime.mutableStateOf(false) }

    val pagerEdgeOverscrollAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    val pagerEdgeOverscrollLive = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var pagerEdgeSnapJob by remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(mainPagerState) {
        androidx.compose.runtime.snapshotFlow { mainPagerState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && kotlin.math.abs(pagerEdgeOverscrollLive.floatValue) > 0.001f) {
                pagerEdgeSnapJob?.cancel()
                pagerEdgeSnapJob = coroutineScope.launch {
                    pagerEdgeOverscrollAnim.snapTo(pagerEdgeOverscrollLive.floatValue)
                    pagerEdgeOverscrollAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.LiquidEdgeZoomSpring
                    ) {
                        pagerEdgeOverscrollLive.floatValue = value
                    }
                }
            }
        }
    }

    BackHandler(enabled = true) {
        val st = viewModel.playerState.value
        if (st.isFullPlayerVisible) {
            // Player backs FIRST — before any background place behind it
            // (search overlay, pager, settings). Clear player-owned
            // layers too so nothing stale reopens with the player.
            viewModel.showLyrics(false)
            viewModel.showVisualizerSelector(false)
            viewModel.showImmersiveVisualizer(false)
            viewModel.showFullPlayer(false)
        } else if (st.isLyricsVisible) {
            viewModel.showLyrics(false)
        } else if (st.isVisualizerSelectorVisible) {
            viewModel.showVisualizerSelector(false)
        } else if (st.isImmersiveVisualizerVisible) {
            viewModel.showImmersiveVisualizer(false)
        } else if (isGlobalSearchVisible) {
            isGlobalSearchVisible = false
        } else if (currentTab == com.anuj.obsidian.ui.AppTab.FOLDER_SELECTION || currentTab == com.anuj.obsidian.ui.AppTab.FOLDER_EXPLORER) {
            viewModel.setTab(com.anuj.obsidian.ui.AppTab.SETTINGS)
        } else if (currentTab == com.anuj.obsidian.ui.AppTab.LIBRARY_HEALTH) {
            val fallbackTab = primaryTabs.getOrElse(mainPagerState.currentPage) { AppTab.LIBRARY }
            viewModel.setTab(fallbackTab)
        } else if (currentTab == com.anuj.obsidian.ui.AppTab.SETTINGS) {
            val fallbackTab = primaryTabs.getOrElse(mainPagerState.currentPage) { AppTab.HOME }
            viewModel.setTab(fallbackTab)
        } else if (mainPagerState.currentPage != 0) {
            coroutineScope.launch {
                mainPagerState.animateScrollToPage(page = 0, animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.TabTransitionSpec)
            }
            viewModel.setTab(AppTab.HOME)
        } else {
            if (backPressedOnce.value) {
                activity?.finish()
            } else {
                backPressedOnce.value = true
                Toast.makeText(context, "Press back again to exit", Toast.LENGTH_SHORT).show()
                coroutineScope.launch {
                    delay(2000)
                    backPressedOnce.value = false
                }
            }
        }
    }

    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    ObsidianIntentHandlerEffect(
        incomingIntentFlow = incomingIntentFlow,
        viewModel = viewModel,
        context = context
    )

    BindObsidianHapticHostView()

    // Subtle track-transition haptic when switching between active tracks (never on cold-start restore)
    var prevObservedTrackId by remember { androidx.compose.runtime.mutableStateOf<Long?>(null) }
    LaunchedEffect(rootPlayerShell.currentTrackId) {
        val nextId = rootPlayerShell.currentTrackId
        val prevId = prevObservedTrackId
        if (prevId != null && nextId != null && nextId != prevId) {
            ObsidianHapticService.onTrackTransition(isManual = false)
        }
        prevObservedTrackId = nextId
    }

    // Auto-dismiss soft keyboard whenever any track is opened/played or full player is shown
    LaunchedEffect(rootPlayerShell.currentTrackId, rootPlayerShell.isFullPlayerVisible) {
        if (rootPlayerShell.hasCurrentTrack || rootPlayerShell.isFullPlayerVisible) {
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
        }
    }

    ObsidianServiceActionBridgeEffect(
        viewModel = viewModel,
        context = context
    )


    MyApplicationTheme(settings = themeSettings) {
        val unifiedReducedMotion = com.anuj.obsidian.ui.animation.rememberObsidianReducedMotion()
        androidx.compose.runtime.CompositionLocalProvider(
            com.anuj.obsidian.ui.animation.LocalReducedMotion provides unifiedReducedMotion
        ) {
        val appColors = ObsidianTheme.colors
        val colorScheme = MaterialTheme.colorScheme

            val jankScreenTag = when (currentTab) {
                AppTab.HOME -> "Home"
                AppTab.LIBRARY -> "Library"
                AppTab.QUEUE -> "QueueReorder"
                else -> currentTab.name
            }
            com.anuj.obsidian.ui.animation.JankStateTag(key = "Screen", value = jankScreenTag)
            com.anuj.obsidian.ui.animation.JankStateTag(
                key = "Overlay",
                value = "FullPlayerOpen",
                active = rootPlayerShell.isFullPlayerVisible && rootPlayerShell.hasCurrentTrack
            )

            val playerTransition = androidx.compose.animation.core.updateTransition(
                targetState = rootPlayerShell.isFullPlayerVisible,
                label = "PlayerTransition"
            )
            val miniDragOffsetState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val fullSheetDragOffsetState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val miniDragAnimatable = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
            val fullSheetDragAnimatable = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
            var miniSnapJob by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var fullSheetSnapJob by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val predictiveBackProgress = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
            var isSheetMotionActive by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

            androidx.activity.compose.PredictiveBackHandler(
                enabled = rootPlayerShell.isFullPlayerVisible && rootPlayerShell.hasCurrentTrack
            ) { progressFlow ->
                try {
                    progressFlow.collect { backEvent ->
                        predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
                    }
                    viewModel.showLyrics(false)
                    viewModel.showVisualizerSelector(false)
                    viewModel.showImmersiveVisualizer(false)
                    viewModel.showFullPlayer(false)
                    predictiveBackProgress.snapTo(0f)
                } catch (_: kotlinx.coroutines.CancellationException) {
                    predictiveBackProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerScaleSpring
                    )
                }
            }

            androidx.compose.runtime.LaunchedEffect(playerTransition.currentState, playerTransition.targetState) {
                if (playerTransition.currentState == playerTransition.targetState) {
                    miniDragOffsetState.floatValue = 0f
                    fullSheetDragOffsetState.floatValue = 0f
                    if (!playerTransition.targetState) {
                        predictiveBackProgress.snapTo(0f)
                    }
                }
            }

            // Throttle GL/Canvas visualizer cost while FullPlayer sheet is animating or being dragged, then restore smoothly
            androidx.compose.runtime.LaunchedEffect(playerTransition) {
                androidx.compose.runtime.snapshotFlow {
                    playerTransition.isRunning ||
                        kotlin.math.abs(fullSheetDragOffsetState.floatValue) > 1f ||
                        kotlin.math.abs(miniDragOffsetState.floatValue) > 1f ||
                        predictiveBackProgress.value > 0.001f
                }
                    .distinctUntilChanged()
                    .collect { animating ->
                        isSheetMotionActive = animating
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setSheetAnimating(animating)
                    }
            }
            androidx.compose.runtime.LaunchedEffect(playerTransition, rootPlayerShell.hasCurrentTrack) {
                androidx.compose.runtime.snapshotFlow {
                    playerTransition.currentState &&
                        playerTransition.targetState &&
                        rootPlayerShell.hasCurrentTrack &&
                        fullSheetDragOffsetState.floatValue <= 1f &&
                        predictiveBackProgress.value <= 0.001f
                }
                    .distinctUntilChanged()
                    .collect { covered ->
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setFullPlayerOpaque(covered)
                    }
            }
            com.anuj.obsidian.ui.animation.RequestHighFrameRateEffect(active = isSheetMotionActive)
            androidx.compose.runtime.DisposableEffect(Unit) {
                onDispose {
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setSheetAnimating(false)
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.setFullPlayerOpaque(false)
                }
            }

        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        val density = androidx.compose.ui.platform.LocalDensity.current
        var bottomNavHeightPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
        val navBarCollapseState = remember(density) {
            NavBarCollapseState(with(density) { 24.dp.toPx() })
        }
        LaunchedEffect(currentTab) { navBarCollapseState.expand() }
        LaunchedEffect(isGlobalSearchVisible) {
            if (isGlobalSearchVisible) navBarCollapseState.expand()
        }

        // Direct BoxWithConstraints (Scaffold + 988-track LazyColumns remain OUTSIDE SharedTransitionLayout LookaheadScope):
        // preserves 120Hz list scrolling while the floating MiniPlayer <-> FullPlayer overlay gets true SharedTransition continuity.
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(appColors.background)
                .drawLayoutBounds(rootSettings.showLayoutBounds)
        ) {
            val maxPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val maxWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(320f)
            val isExpandedLayout = maxWidth >= 600.dp
            // One shared dock-collapse progress drives both the nav bar and mini-player,
            // read only in graphics/layout phases so the animation never recomposes.
            val dockCollapseTarget =
                if (navBarCollapseState.isCollapsed && !isExpandedLayout) 1f else 0f
            val dockCollapseProgressState = animateFloatAsState(
                targetValue = dockCollapseTarget,
                animationSpec = when {
                    unifiedReducedMotion -> snap()
                    dockCollapseTarget > 0.5f -> ObsidianMotion.Navigation.DockCollapseSpring
                    else -> ObsidianMotion.Navigation.DockRevealSpring
                },
                label = "shared_dock_collapse_progress"
            )
            val dockCollapseProgressProvider = remember(dockCollapseProgressState) {
                { dockCollapseProgressState.value }
            }
            val activePrimaryIndex = primaryTabs.indexOf(currentTab)

            val bgRecedeScaleState = androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (rootPlayerShell.isFullPlayerVisible && rootPlayerShell.hasCurrentTrack) 0.94f else 1f,
                animationSpec = com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerScaleSpring,
                label = "obsidian_bg_recede_scale"
            )

            val isSecondaryRootTab = currentTab == AppTab.SETTINGS ||
                currentTab == AppTab.FOLDER_SELECTION ||
                currentTab == AppTab.FOLDER_EXPLORER ||
                currentTab == AppTab.LIBRARY_HEALTH
            if (rootSettings.visualizerMasterEnabled &&
                rootSettings.backgroundVisualizerEnabled &&
                rootSettings.visualizerShowEverywhere &&
                rootSettings.visualizerAlpha > 0.01f &&
                !isSecondaryRootTab &&
                !rootPlayerShell.isFullPlayerVisible &&
                !rootPlayerShell.isBlockingTabSwipeOverlayOpen
            ) {
                BackgroundVisualizerLayer(
                    presetId = rootSettings.lastVisualizerPresetId,
                    isPlaying = rootPlayerShell.isPlaying,
                    progressProvider = { 0f },
                    alphaProvider = {
                        if (!rootSettings.visualizerMasterEnabled) {
                            0f
                        } else {
                            (rootSettings.visualizerAlpha * 0.55f).coerceIn(0.08f, 0.72f)
                        }
                    },
                    colorMode = rootSettings.visualizerColorMode,
                    performanceMode = rootSettings.visualizerPerformanceMode,
                    fpsLimit = rootSettings.visualizerFpsLimit,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Scaffold(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val isFullyCoveredByPlayer =
                            playerTransition.currentState &&
                                playerTransition.targetState &&
                                rootPlayerShell.hasCurrentTrack &&
                                fullSheetDragOffsetState.floatValue <= 1f &&
                                predictiveBackProgress.value <= 0.001f
                        if (isFullyCoveredByPlayer) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        alpha = 1f
                        val recedeScale = bgRecedeScaleState.value
                        val miniOffset = miniDragOffsetState.floatValue
                        if (!rootPlayerShell.isFullPlayerVisible && miniOffset >= -2f && recedeScale >= 0.999f) {
                            return@graphicsLayer
                        }
                        var effectiveScale = if (rootPlayerShell.isFullPlayerVisible) {
                            val dragProgress = (fullSheetDragOffsetState.floatValue / (maxPx * 0.65f)).coerceIn(0f, 1f)
                            androidx.compose.ui.util.lerp(recedeScale, 1f, dragProgress)
                        } else {
                            recedeScale
                        }
                        if (miniOffset < -2f) {
                            // Follow the upward mini drag continuously to the full-player 0.94 scale;
                            // keep the smaller value while the open transition's own spring catches up.
                            val miniScale = androidx.compose.ui.util.lerp(
                                1f,
                                0.94f,
                                miniPlayerExpandProgress(miniOffset, maxPx)
                            )
                            if (miniScale < effectiveScale) {
                                effectiveScale = miniScale
                            }
                        }
                        if (effectiveScale < 0.999f) {
                            scaleX = effectiveScale
                            scaleY = effectiveScale
                            val cornerDp = ((1f - effectiveScale) * 480f).toInt().coerceIn(0, 28)
                            shape = RecedeCornerShapes[cornerDp]
                            clip = true
                        }
                    },
                containerColor = Color.Transparent,
                contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                    topBar = {
                        AnimatedVisibility(
                            visible = currentTab != AppTab.SETTINGS &&
                                currentTab != AppTab.LIBRARY_HEALTH,
                            enter = fadeIn(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeEnterSpring) + slideInVertically(
                                animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset,
                                initialOffsetY = { -it / 2 }
                            ),
                            exit = fadeOut(com.anuj.obsidian.ui.animation.ObsidianMotion.PlayerFadeExitSpring) + slideOutVertically(
                                animationSpec = com.anuj.obsidian.ui.animation.MotionSpec.SpringSmoothIntOffset,
                                targetOffsetY = { -it / 2 }
                            )
                        ) {
                            val isAutoMixActive by remember(viewModel) {
                                viewModel.dualDeckEngineTelemetry
                                    .map { it.isAutoMixTransitioning }
                                    .distinctUntilChanged()
                            }.collectAsStateWithLifecycle(
                                initialValue = viewModel.dualDeckEngineTelemetry.value.isAutoMixTransitioning
                            )
                            ObsidianHeader(
                                currentTab = currentTab,
                                isPlaying = rootPlayerShell.isPlaying,
                                isOfflineMode = rootSettings.offlineMode,
                                isAutoMixActive = isAutoMixActive,
                                onOpenRecognition = {
                                    haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                    viewModel.showSongRecognition(true)
                                },
                                onOpenSettings = {
                                    haptic.safePerform(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    viewModel.setTab(AppTab.SETTINGS)
                                }
                            )
                        }
                    },
                    bottomBar = {
                        ObsidianBottomNavigationSection(
                            isExpandedLayout = isExpandedLayout,
                            isFullPlayerVisible = rootPlayerShell.isFullPlayerVisible,
                            hasCurrentTrack = rootPlayerShell.hasCurrentTrack,
                            currentTab = currentTab,
                            mainPagerState = mainPagerState,
                            primaryTabs = primaryTabs,
                            pagerEdgeOverscrollLive = pagerEdgeOverscrollLive,
                            isGlobalSearchVisible = isGlobalSearchVisible,
                            onToggleSearch = {
                                navBarCollapseState.expand()
                                isGlobalSearchVisible = !isGlobalSearchVisible
                            },
                            onCloseSearch = { isGlobalSearchVisible = false },
                            onSelectTab = { tab ->
                                navBarCollapseState.expand()
                                if (currentTab != tab) {
                                    viewModel.setTab(tab)
                                }
                            },
                            bottomNavHeightPx = bottomNavHeightPx,
                            onBottomNavHeightChanged = { bottomNavHeightPx = it },
                            appColors = appColors,
                            colorScheme = colorScheme,
                            isDockCollapsed = navBarCollapseState.isCollapsed,
                            dockCollapseProgressProvider = dockCollapseProgressProvider
                        )
                    }
                ) { innerPadding ->
                    ObsidianPrimaryContentRow(
                        topInset = innerPadding.calculateTopPadding(),
                        bottomBarInset = innerPadding.calculateBottomPadding(),
                        maxWidthPx = maxWidthPx,
                        isExpandedLayout = isExpandedLayout,
                        activePrimaryIndex = activePrimaryIndex,
                        currentTab = currentTab,
                        viewModel = viewModel,
                        mainPagerState = mainPagerState,
                        primaryTabs = primaryTabs,
                        unifiedReducedMotion = unifiedReducedMotion,
                        isGlobalSearchVisible = isGlobalSearchVisible,
                        onToggleSearch = {
                            navBarCollapseState.expand()
                            isGlobalSearchVisible = !isGlobalSearchVisible
                        },
                        hasCompletedOnboarding = rootSettings.hasCompletedOnboarding,
                        isPlayerOverlayBlocking = rootPlayerShell.isBlockingTabSwipeOverlayOpen,
                        isFullPlayerVisible = rootPlayerShell.isFullPlayerVisible,
                        isEnrichmentSheetVisible = isEnrichmentSheetVisible,
                        isSongRecognitionVisible = isSongRecognitionVisible,
                        isPlaying = rootPlayerShell.isPlaying,
                        visualizerMasterEnabled = rootSettings.visualizerMasterEnabled,
                        backgroundVisualizerEnabled = rootSettings.backgroundVisualizerEnabled,
                        visualizerShowEverywhere = rootSettings.visualizerShowEverywhere,
                        visualizerAlpha = rootSettings.visualizerAlpha,
                        lastVisualizerPresetId = rootSettings.lastVisualizerPresetId,
                        visualizerColorMode = rootSettings.visualizerColorMode,
                        visualizerPerformanceMode = rootSettings.visualizerPerformanceMode,
                        visualizerFpsLimit = rootSettings.visualizerFpsLimit,
                        pagerEdgeOverscrollAnim = pagerEdgeOverscrollAnim,
                        pagerEdgeOverscrollLive = pagerEdgeOverscrollLive,
                        pagerEdgeSnapJobProvider = { pagerEdgeSnapJob },
                        onUpdatePagerEdgeSnapJob = { pagerEdgeSnapJob = it },
                        haptic = haptic,
                        appColors = appColors,
                        colorScheme = colorScheme,
                        navBarCollapseState = navBarCollapseState,
                        bottomNavHeightPx = bottomNavHeightPx,
                        dockCollapseProgressProvider = dockCollapseProgressProvider
                    )
                }

            ObsidianSharedPlayerOverlayHost(
                viewModel = viewModel,
                context = context,
                coroutineScope = coroutineScope,
                density = density,
                playerTransition = playerTransition,
                hasCurrentTrack = rootPlayerShell.hasCurrentTrack,
                isGlobalSearchVisible = isGlobalSearchVisible,
                isExpandedLayout = isExpandedLayout,
                bottomNavHeightPx = bottomNavHeightPx,
                unifiedReducedMotion = unifiedReducedMotion,
                maxPx = maxPx,
                dragCornerShapes = DragCornerShapes,
                miniDragOffsetState = miniDragOffsetState,
                fullSheetDragOffsetState = fullSheetDragOffsetState,
                miniDragAnimatable = miniDragAnimatable,
                fullSheetDragAnimatable = fullSheetDragAnimatable,
                predictiveBackProgress = predictiveBackProgress,
                miniSnapJobProvider = { miniSnapJob },
                onUpdateMiniSnapJob = { miniSnapJob = it },
                fullSheetSnapJobProvider = { fullSheetSnapJob },
                onUpdateFullSheetSnapJob = { fullSheetSnapJob = it },
                dockCollapseProgressProvider = dockCollapseProgressProvider,
                isDockCollapsed = navBarCollapseState.isCollapsed
            )

            // Floating Search Orb -> Global Search Overlay (edge-zoomed from bottom-right orb)
            androidx.compose.animation.AnimatedVisibility(
                visible = isGlobalSearchVisible,
                enter = com.anuj.obsidian.ui.animation.MotionSpec.SearchOverlayEnter,
                exit = com.anuj.obsidian.ui.animation.MotionSpec.SearchOverlayExit
            ) {
                ErrorBoundary(screenName = "Global Search") {
                    com.anuj.obsidian.ui.components.GlobalSearchBarOverlay(
                        viewModel = viewModel,
                        onDismiss = { isGlobalSearchVisible = false }
                    )
                }
            }

            // Isolated Modal Overlays & Coach Marks (keeps root Scaffold free from playerState & settings recompositions)
            ObsidianAppModalOverlays(
                viewModel = viewModel,
                primaryTabs = primaryTabs
            )

            // In-app YouTube playlist browser: browsing state only, playback stays explicit.
            YouTubePlaylistDetailHost(
                appColors = appColors,
                modifier = Modifier.fillMaxSize()
            )

            // F4: projectM preset compile-failure Snackbar + Details dialog
            ObsidianPresetCompatibilityAlertHost(
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        } // BoxWithConstraints
            } // LocalReducedMotion CompositionLocalProvider

            // GitHub auto-update popup ("Update now" opens the release download URL).
            val info = updateInfo
            if (showUpdateDialog && info != null) {
                AlertDialog(
                    onDismissRequest = {
                        viewModel.dismissUpdate()
                        showUpdateDialog = false
                    },
                    title = { Text(text = context.getString(R.string.update_available)) },
                    text = {
                        Text(
                            text = context.getString(R.string.update_body, info.versionName),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.dismissUpdate()
                                showUpdateDialog = false
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            },
                            colors = ButtonDefaults.textButtonColors()
                        ) {
                            Text(text = context.getString(R.string.update_now))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                viewModel.dismissUpdate()
                                showUpdateDialog = false
                            }
                        ) {
                            Text(text = context.getString(R.string.update_later))
                        }
                    }
                )
            }

        } // MyApplicationTheme
} // ObsidianApp
