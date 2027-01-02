package com.anuj.obsidian

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.EdgeZoomCornerShapes
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.computeEdgeZoomPageTransform
import com.anuj.obsidian.ui.animation.computePagerEdgeOverscrollZoom
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.components.ObsidianNavItem
import com.anuj.obsidian.ui.components.ObsidianSlidingBottomNavBar
import com.anuj.obsidian.ui.components.player.BackgroundVisualizerLayer
import com.anuj.obsidian.ui.screens.FolderHierarchyScreen
import com.anuj.obsidian.ui.screens.FolderSelectionScreen
import com.anuj.obsidian.ui.screens.DiscoverScreen
import com.anuj.obsidian.ui.screens.HomeScreen
import com.anuj.obsidian.ui.screens.LibraryHealthScreen
import com.anuj.obsidian.ui.screens.LibraryScreen
import com.anuj.obsidian.ui.screens.QueueScreen
import com.anuj.obsidian.ui.screens.SettingsScreen
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ObsidianBottomNavigationSection(
    isExpandedLayout: Boolean,
    isFullPlayerVisible: Boolean,
    hasCurrentTrack: Boolean,
    currentTab: AppTab,
    mainPagerState: PagerState,
    primaryTabs: List<AppTab>,
    pagerEdgeOverscrollLive: MutableFloatState,
    isGlobalSearchVisible: Boolean,
    onToggleSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onSelectTab: (AppTab) -> Unit,
    bottomNavHeightPx: Int,
    onBottomNavHeightChanged: (Int) -> Unit,
    appColors: AppThemePalette,
    colorScheme: ColorScheme,
    isDockCollapsed: Boolean = false,
    dockCollapseProgressProvider: (() -> Float)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!isFullPlayerVisible && hasCurrentTrack) {
            // Matches the mini-player footprint (58dp card + 3dp vertical padding):
            // 78dp left a permanent blank strip above the mini-player.
            Spacer(modifier = Modifier.height(64.dp))
        }

        if (!isExpandedLayout) {
            val navItems = remember {
                listOf(
                    ObsidianNavItem(
                        tab = AppTab.HOME,
                        label = "Home",
                        selectedIcon = Icons.Filled.Home,
                        unselectedIcon = Icons.Outlined.Home,
                        testTag = "nav_tab_home"
                    ),
                    ObsidianNavItem(
                        tab = AppTab.LIBRARY,
                        label = "Library",
                        selectedIcon = Icons.Filled.LibraryMusic,
                        unselectedIcon = Icons.Outlined.LibraryMusic,
                        testTag = "nav_tab_library"
                    ),
                    ObsidianNavItem(
                        tab = AppTab.QUEUE,
                        label = "Queue",
                        selectedIcon = Icons.AutoMirrored.Filled.QueueMusic,
                        unselectedIcon = Icons.AutoMirrored.Outlined.QueueMusic,
                        testTag = "nav_tab_queue"
                    ),
                    ObsidianNavItem(
                        tab = AppTab.DISCOVER,
                        label = "Discover",
                        selectedIcon = Icons.Filled.Explore,
                        unselectedIcon = Icons.Outlined.Explore,
                        testTag = "nav_tab_discover"
                    )
                )
            }
            val activeNavIndex = navItems.indexOfFirst { it.tab == currentTab }
                .let { idx -> if (idx >= 0) idx else mainPagerState.currentPage.coerceIn(0, navItems.lastIndex) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .onSizeChanged { sz ->
                        if (sz.height > 0 && sz.height != bottomNavHeightPx) {
                            onBottomNavHeightChanged(sz.height)
                        }
                    }
            ) {
                ObsidianSlidingBottomNavBar(
                    items = navItems,
                    pagerState = mainPagerState,
                    activeIndex = activeNavIndex,
                    pagerTabCount = primaryTabs.size,
                    pagerEdgeOverscrollProvider = { pagerEdgeOverscrollLive.floatValue },
                    isSearchActive = isGlobalSearchVisible,
                    onOpenSearch = onToggleSearch,
                    appColors = appColors,
                    onSelectTab = { tab ->
                        onCloseSearch()
                        onSelectTab(tab)
                    },
                    dockCollapseProgressProvider = dockCollapseProgressProvider,
                    isDockCollapsed = isDockCollapsed,
                    isPlayerOpen = isFullPlayerVisible
                )
            }
        }
    }
}

@Composable
internal fun ObsidianTabletNavigationRail(
    activePrimaryIndex: Int,
    currentTab: AppTab,
    isGlobalSearchVisible: Boolean,
    onToggleSearch: () -> Unit,
    onSelectTab: (AppTab) -> Unit,
    haptic: HapticFeedback,
    appColors: AppThemePalette,
    colorScheme: ColorScheme
) {
    val railColors = NavigationRailItemDefaults.colors(
        selectedIconColor = appColors.onPrimary,
        selectedTextColor = appColors.primary,
        indicatorColor = appColors.primary,
        unselectedIconColor = appColors.textSecondary,
        unselectedTextColor = appColors.textMuted
    )

    NavigationRail(
        containerColor = colorScheme.surfaceContainer,
        contentColor = colorScheme.onSurface,
        modifier = Modifier
            .fillMaxHeight()
            .navigationBarsPadding()
    ) {
        Spacer(modifier = Modifier.weight(1f))
        NavigationRailItem(
            selected = activePrimaryIndex == 0,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (currentTab != AppTab.HOME) onSelectTab(AppTab.HOME)
            },
            icon = {
                Icon(
                    imageVector = if (activePrimaryIndex == 0) Icons.Filled.Home else Icons.Outlined.Home,
                    contentDescription = "Home"
                )
            },
            label = { Text("Home", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = railColors,
            modifier = Modifier.testTag("nav_tab_home")
        )
        NavigationRailItem(
            selected = activePrimaryIndex == 1,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (currentTab != AppTab.LIBRARY) onSelectTab(AppTab.LIBRARY)
            },
            icon = {
                Icon(
                    imageVector = if (activePrimaryIndex == 1) Icons.Filled.LibraryMusic else Icons.Outlined.LibraryMusic,
                    contentDescription = "Library"
                )
            },
            label = { Text("Library", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = railColors,
            modifier = Modifier.testTag("nav_tab_library")
        )
        NavigationRailItem(
            selected = activePrimaryIndex == 2,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (currentTab != AppTab.QUEUE) onSelectTab(AppTab.QUEUE)
            },
            icon = {
                Icon(
                    imageVector = if (activePrimaryIndex == 2) Icons.AutoMirrored.Filled.QueueMusic else Icons.AutoMirrored.Outlined.QueueMusic,
                    contentDescription = "Queue"
                )
            },
            label = { Text("Queue", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = railColors,
            modifier = Modifier.testTag("nav_tab_queue")
        )
        NavigationRailItem(
            selected = activePrimaryIndex == 3,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                if (currentTab != AppTab.DISCOVER) onSelectTab(AppTab.DISCOVER)
            },
            icon = {
                Icon(
                    imageVector = if (activePrimaryIndex == 3) Icons.Filled.Explore else Icons.Outlined.Explore,
                    contentDescription = "Discover"
                )
            },
            label = { Text("Discover", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = railColors,
            modifier = Modifier.testTag("nav_tab_discover")
        )
        NavigationRailItem(
            selected = isGlobalSearchVisible,
            onClick = {
                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                onToggleSearch()
            },
            icon = {
                Icon(
                    imageVector = if (isGlobalSearchVisible) Icons.Filled.Search else Icons.Outlined.Search,
                    contentDescription = "Search"
                )
            },
            label = { Text("Search", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = railColors,
            modifier = Modifier.testTag("nav_search_orb")
        )
        Spacer(modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ObsidianPrimaryContentRow(
    topInset: Dp,
    bottomBarInset: Dp,
    maxWidthPx: Float,
    isExpandedLayout: Boolean,
    activePrimaryIndex: Int,
    currentTab: AppTab,
    viewModel: ObsidianViewModel,
    mainPagerState: PagerState,
    primaryTabs: List<AppTab>,
    unifiedReducedMotion: Boolean,
    isGlobalSearchVisible: Boolean,
    onToggleSearch: () -> Unit,
    hasCompletedOnboarding: Boolean,
    isPlayerOverlayBlocking: Boolean,
    isFullPlayerVisible: Boolean,
    isEnrichmentSheetVisible: Boolean,
    isSongRecognitionVisible: Boolean,
    isPlaying: Boolean,
    visualizerMasterEnabled: Boolean,
    backgroundVisualizerEnabled: Boolean,
    visualizerShowEverywhere: Boolean,
    visualizerAlpha: Float,
    lastVisualizerPresetId: Int,
    visualizerColorMode: String,
    visualizerPerformanceMode: String,
    visualizerFpsLimit: Int,
    pagerEdgeOverscrollAnim: Animatable<Float, AnimationVector1D>,
    pagerEdgeOverscrollLive: MutableFloatState,
    pagerEdgeSnapJobProvider: () -> Job?,
    onUpdatePagerEdgeSnapJob: (Job?) -> Unit,
    haptic: HapticFeedback,
    appColors: AppThemePalette,
    colorScheme: ColorScheme,
    navBarCollapseState: NavBarCollapseState? = null,
    bottomNavHeightPx: Int = 0,
    dockCollapseProgressProvider: (() -> Float)? = null
) {
    val coroutineScope = rememberCoroutineScope()

    val navBarCollapseNestedScroll = remember(navBarCollapseState, isExpandedLayout) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // Tablet rail never collapses; horizontal pager swipes have ~zero consumed.y.
                if (isExpandedLayout || source != NestedScrollSource.UserInput) return Offset.Zero
                val deltaY = navBarCollapseDeltaY(consumed)
                if (deltaY != 0f) {
                    navBarCollapseState?.onVerticalScroll(deltaY)
                }
                return Offset.Zero
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topInset)
    ) {
        if (isExpandedLayout) {
            ObsidianTabletNavigationRail(
                activePrimaryIndex = activePrimaryIndex,
                currentTab = currentTab,
                isGlobalSearchVisible = isGlobalSearchVisible,
                onToggleSearch = onToggleSearch,
                onSelectTab = viewModel::setTab,
                haptic = haptic,
                appColors = appColors,
                colorScheme = colorScheme
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .nestedScroll(navBarCollapseNestedScroll)
        ) {
            val isSecondaryTab = currentTab == AppTab.SETTINGS ||
                currentTab == AppTab.FOLDER_SELECTION ||
                currentTab == AppTab.FOLDER_EXPLORER ||
                currentTab == AppTab.LIBRARY_HEALTH

            val pagerFlingBehavior = PagerDefaults.flingBehavior(
                state = mainPagerState,
                snapAnimationSpec = MotionSpec.SpringSmooth
            )

            val isHomePageActive by remember(mainPagerState, isSecondaryTab) {
                derivedStateOf {
                    !isSecondaryTab && (
                        mainPagerState.currentPage == 0 ||
                            mainPagerState.targetPage == 0 ||
                            mainPagerState.settledPage == 0 ||
                            (mainPagerState.isScrollInProgress && mainPagerState.currentPage == 1)
                        )
                }
            }
            val isLibraryPageActive by remember(mainPagerState, isSecondaryTab) {
                derivedStateOf {
                    !isSecondaryTab && (
                        mainPagerState.currentPage == 1 ||
                            mainPagerState.targetPage == 1 ||
                            mainPagerState.settledPage == 1 ||
                            (mainPagerState.isScrollInProgress && (mainPagerState.currentPage == 0 || mainPagerState.currentPage == 2))
                        )
                }
            }
            val isQueuePageActive by remember(mainPagerState, isSecondaryTab) {
                derivedStateOf {
                    !isSecondaryTab && (
                        mainPagerState.currentPage == 2 ||
                            mainPagerState.targetPage == 2 ||
                            mainPagerState.settledPage == 2 ||
                            (mainPagerState.isScrollInProgress && (mainPagerState.currentPage == 1 || mainPagerState.currentPage == 3))
                        )
                }
            }
            val isDiscoverPageActive by remember(mainPagerState, isSecondaryTab) {
                derivedStateOf {
                    !isSecondaryTab && (
                        mainPagerState.currentPage == 3 ||
                            mainPagerState.targetPage == 3 ||
                            mainPagerState.settledPage == 3 ||
                            (mainPagerState.isScrollInProgress && mainPagerState.currentPage == 2)
                        )
                }
            }

            val pagerEdgeNestedScroll = remember(mainPagerState, primaryTabs.size, maxWidthPx) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source != NestedScrollSource.UserInput) return Offset.Zero
                        val cur = pagerEdgeOverscrollLive.floatValue
                        if (abs(cur) < 0.001f || abs(available.x) < 0.25f) return Offset.Zero
                        val deltaNorm = (-available.x / maxWidthPx) * 0.72f
                        val movingTowardCenter = (cur < 0f && deltaNorm > 0f) || (cur > 0f && deltaNorm < 0f)
                        if (!movingTowardCenter) return Offset.Zero
                        pagerEdgeSnapJobProvider()?.cancel()
                        val next = if (cur < 0f) (cur + deltaNorm).coerceAtMost(0f) else (cur + deltaNorm).coerceAtLeast(0f)
                        val usedNorm = next - cur
                        pagerEdgeOverscrollLive.floatValue = next
                        val consumedX = -(usedNorm / 0.72f) * maxWidthPx
                        return Offset(consumedX, 0f)
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource
                    ): Offset {
                        if (source != NestedScrollSource.UserInput || unifiedReducedMotion) {
                            return Offset.Zero
                        }
                        val atLeftBoundary = mainPagerState.currentPage == 0 && available.x > 0.5f
                        val atRightBoundary = mainPagerState.currentPage == primaryTabs.lastIndex && available.x < -0.5f
                        if (!atLeftBoundary && !atRightBoundary) return Offset.Zero
                        pagerEdgeSnapJobProvider()?.cancel()
                        val cur = pagerEdgeOverscrollLive.floatValue
                        val damping = (1f - abs(cur) * 0.62f).coerceIn(0.25f, 1f)
                        val deltaNorm = (-available.x / maxWidthPx) * 0.72f * damping
                        pagerEdgeOverscrollLive.floatValue = (cur + deltaNorm).coerceIn(-1f, 1f)
                        return Offset(available.x, 0f)
                    }

                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                        if (abs(pagerEdgeOverscrollLive.floatValue) > 0.001f) {
                            pagerEdgeSnapJobProvider()?.cancel()
                            onUpdatePagerEdgeSnapJob(
                                coroutineScope.launch {
                                    pagerEdgeOverscrollAnim.snapTo(pagerEdgeOverscrollLive.floatValue)
                                    pagerEdgeOverscrollAnim.animateTo(
                                        targetValue = 0f,
                                        animationSpec = ObsidianMotion.LiquidEdgeZoomSpring
                                    ) {
                                        pagerEdgeOverscrollLive.floatValue = value
                                    }
                                }
                            )
                        }
                        return Velocity.Zero
                    }
                }
            }

            var isLibraryModalBlockingSwipe by remember { mutableStateOf(false) }
            var isQueueModalBlockingSwipe by remember { mutableStateOf(false) }
            val globalTabSwipeEnabled = canSwipeGlobalTabs(
                isSecondaryTab = isSecondaryTab,
                isGlobalSearchVisible = isGlobalSearchVisible,
                hasCompletedOnboarding = hasCompletedOnboarding,
                isPlayerOverlayBlocking = isPlayerOverlayBlocking,
                isEnrichmentSheetVisible = isEnrichmentSheetVisible,
                isSongRecognitionVisible = isSongRecognitionVisible,
                isChildOverlayBlocking = isLibraryModalBlockingSwipe || isQueueModalBlockingSwipe
            )

            HorizontalPager(
                state = mainPagerState,
                beyondViewportPageCount = 0,
                flingBehavior = pagerFlingBehavior,
                userScrollEnabled = globalTabSwipeEnabled,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(pagerEdgeNestedScroll)
                    .graphicsLayer {
                        if (!unifiedReducedMotion) {
                            val edgeVal = pagerEdgeOverscrollLive.floatValue
                            if (edgeVal != 0f) {
                                val edgeTx = computePagerEdgeOverscrollZoom(edgeVal)
                                if (edgeTx.scaleX != 1f || edgeTx.translationDp != 0f) {
                                    transformOrigin = TransformOrigin(
                                        pivotFractionX = edgeTx.pivotFractionX,
                                        pivotFractionY = 0.5f
                                    )
                                    scaleX = edgeTx.scaleX
                                    scaleY = edgeTx.scaleY
                                    translationX = edgeTx.translationDp.dp.toPx()
                                }
                            }
                        }
                    }
            ) { pageIndex ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (!unifiedReducedMotion && mainPagerState.isScrollInProgress) {
                                val pageOffset = (mainPagerState.currentPage - pageIndex) + mainPagerState.currentPageOffsetFraction
                                val tx = computeEdgeZoomPageTransform(pageOffset)
                                if (tx.scaleX < 0.999f || tx.alpha < 0.999f) {
                                    transformOrigin = TransformOrigin(
                                        pivotFractionX = tx.pivotFractionX,
                                        pivotFractionY = 0.5f
                                    )
                                    scaleX = tx.scaleX
                                    scaleY = tx.scaleY
                                    translationX = tx.translationFractionX * size.width
                                    alpha = tx.alpha
                                    if (tx.cornerDp > 0) {
                                        shape = EdgeZoomCornerShapes[tx.cornerDp]
                                        clip = true
                                    }
                                }
                            }
                        }
                ) {
                    when (pageIndex) {
                        0 -> ErrorBoundary(screenName = "Home") {
                            HomeScreen(
                                viewModel = viewModel,
                                isActivePage = isHomePageActive
                            )
                        }
                        1 -> ErrorBoundary(screenName = "Library") {
                            // Same bottom clearance as Queue/other pages: without it the
                            // last rows (and selection bar area) sit under the mini-player.
                            Box(modifier = Modifier.fillMaxSize().dockAwareBottomBarInset(bottomBarInset, bottomNavHeightPx, dockCollapseProgressProvider)) {
                            LibraryScreen(
                                viewModel = viewModel,
                                isActivePage = isLibraryPageActive,
                                onOpenFolderExplorer = { viewModel.setTab(AppTab.FOLDER_EXPLORER) },
                                onManageFolders = { viewModel.setTab(AppTab.FOLDER_SELECTION) },
                                onOpenLibraryHealth = { viewModel.setTab(AppTab.LIBRARY_HEALTH) },
                                onOpenGlobalSearch = onToggleSearch,
                                onModalOrOverlayActiveChanged = { blocked ->
                                    isLibraryModalBlockingSwipe = blocked
                                }
                            )
                            }
                        }
                        2 -> ErrorBoundary(screenName = "Queue") {
                            Box(modifier = Modifier.fillMaxSize().dockAwareBottomBarInset(bottomBarInset, bottomNavHeightPx, dockCollapseProgressProvider)) {
                                QueueScreen(
                                    viewModel = viewModel,
                                    isActivePage = isQueuePageActive,
                                    onModalOrOverlayActiveChanged = { blocked ->
                                        isQueueModalBlockingSwipe = blocked
                                    }
                                )
                            }
                        }
                        3 -> ErrorBoundary(screenName = "Discover") {
                            DiscoverScreen(
                                viewModel = viewModel,
                                isActivePage = isDiscoverPageActive
                            )
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = isSecondaryTab,
                enter = MotionSpec.NavEnterSlide,
                exit = MotionSpec.NavExitSlide
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = ObsidianTheme.colors.background
                ) {
                    when (currentTab) {
                        AppTab.SETTINGS -> ErrorBoundary(screenName = "Settings") {
                            SettingsScreen(
                                viewModel = viewModel,
                                onManageFolders = { viewModel.setTab(AppTab.FOLDER_EXPLORER) },
                                onOpenLibraryHealth = { viewModel.setTab(AppTab.LIBRARY_HEALTH) }
                            )
                        }
                        AppTab.FOLDER_SELECTION -> ErrorBoundary(screenName = "Folder Selection") {
                            Box(modifier = Modifier.fillMaxSize().dockAwareBottomBarInset(bottomBarInset, bottomNavHeightPx, dockCollapseProgressProvider)) {
                                FolderSelectionScreen(
                                    viewModel = viewModel,
                                    onBack = { viewModel.setTab(AppTab.SETTINGS) }
                                )
                            }
                        }
                        AppTab.FOLDER_EXPLORER -> ErrorBoundary(screenName = "Folder Explorer") {
                            Box(modifier = Modifier.fillMaxSize().dockAwareBottomBarInset(bottomBarInset, bottomNavHeightPx, dockCollapseProgressProvider)) {
                                FolderHierarchyScreen(
                                    viewModel = viewModel,
                                    onBack = { viewModel.setTab(AppTab.SETTINGS) }
                                )
                            }
                        }
                        AppTab.LIBRARY_HEALTH -> ErrorBoundary(screenName = "Library Health") {
                            Box(modifier = Modifier.fillMaxSize().dockAwareBottomBarInset(bottomBarInset, bottomNavHeightPx, dockCollapseProgressProvider)) {
                                LibraryHealthScreen(
                                    viewModel = viewModel,
                                    onBack = {
                                        val fallbackTab = primaryTabs.getOrElse(mainPagerState.currentPage) { AppTab.LIBRARY }
                                        viewModel.setTab(fallbackTab)
                                    }
                                )
                            }
                        }
                        else -> {}
                    }
                }
            }
        }
    }
}

/** Returns the vertical scroll delta only when the gesture is vertically dominant. */
internal fun navBarCollapseDeltaY(consumed: Offset): Float {
    if (!consumed.y.isFinite() || consumed.y == 0f) return 0f
    if (abs(consumed.y) < abs(consumed.x)) return 0f
    return consumed.y
}

internal data class NavBarCollapseScrollResult(
    val isCollapsed: Boolean,
    val accumulatorPx: Float
)

/**
 * Advances the collapse accumulator from a post-scroll delta.
 * Negative [deltaY] means the content scrolls down (collapse); positive means scroll up (expand).
 * Reversing direction resets the residual accumulator, and flipping resets it to zero.
 */
internal fun advanceNavBarCollapseScroll(
    isCollapsed: Boolean,
    accumulatorPx: Float,
    deltaY: Float,
    thresholdPx: Float
): NavBarCollapseScrollResult {
    if (!deltaY.isFinite() || deltaY == 0f) {
        return NavBarCollapseScrollResult(isCollapsed, accumulatorPx)
    }
    val safeThreshold = if (thresholdPx.isFinite()) thresholdPx.coerceAtLeast(1f) else 1f
    val pointingToCollapsed = deltaY < 0f
    if (pointingToCollapsed == isCollapsed) {
        return NavBarCollapseScrollResult(isCollapsed, 0f)
    }
    val sameDirection = accumulatorPx != 0f && (accumulatorPx < 0f) == pointingToCollapsed
    val nextAccumulator = (if (sameDirection) accumulatorPx else 0f) + deltaY
    if (abs(nextAccumulator) >= safeThreshold) {
        return NavBarCollapseScrollResult(!isCollapsed, 0f)
    }
    return NavBarCollapseScrollResult(isCollapsed, nextAccumulator)
}

/**
 * Bottom inset for pages that must clear the mini-player + nav dock, following dock
 * collapse. The scaffold inset always reserves the expanded dock height, but when the
 * dock collapses on scroll the mini-player drops by the dock height — reserving the
 * full expanded inset then leaves a blank band above the mini-player and clips the
 * last visible row at the stale boundary. Progress is read in the layout phase only,
 * so the collapse animation re-measures pages without recomposing them.
 */
internal fun Modifier.dockAwareBottomBarInset(
    bottomBarInset: Dp,
    bottomNavHeightPx: Int,
    dockCollapseProgressProvider: (() -> Float)?
): Modifier = layout { measurable, constraints ->
    val rawProgress = dockCollapseProgressProvider?.invoke() ?: 0f
    val progress = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
    val fullInsetPx = bottomBarInset.roundToPx().coerceAtLeast(0)
    val navHeightPx = if (bottomNavHeightPx > 0) bottomNavHeightPx else 88.dp.roundToPx()
    // Mornye fold: the miniplayer descends into the spacer+chrome space, so
    // the folded visual top sits (spacer + 4dp) below the resting inset
    // boundary — not the full chrome height. Shrinking by the full height
    // let content slide under the folded player/circles.
    val spacerPx = (fullInsetPx - navHeightPx).coerceAtLeast(0)
    val reductionPx = (progress * (spacerPx + 4.dp.roundToPx())).roundToInt()
        .coerceAtMost(fullInsetPx)
    val effectiveInsetPx = (fullInsetPx - reductionPx).coerceAtLeast(0)
    val childMaxHeight = if (constraints.hasBoundedHeight) {
        (constraints.maxHeight - effectiveInsetPx).coerceAtLeast(0)
    } else {
        constraints.maxHeight
    }
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = childMaxHeight))
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width
    val height = if (constraints.hasBoundedHeight) constraints.maxHeight else placeable.height + effectiveInsetPx
    layout(width, height) { placeable.placeRelative(0, 0) }
}

@Stable
internal class NavBarCollapseState(collapseThresholdPx: Float) {
    private val thresholdPx = if (collapseThresholdPx.isFinite()) collapseThresholdPx.coerceAtLeast(1f) else 1f
    private var accumulatorPx = 0f

    var isCollapsed by mutableStateOf(false)
        private set

    fun onVerticalScroll(deltaY: Float) {
        val next = advanceNavBarCollapseScroll(isCollapsed, accumulatorPx, deltaY, thresholdPx)
        accumulatorPx = next.accumulatorPx
        if (next.isCollapsed != isCollapsed) {
            isCollapsed = next.isCollapsed
        }
    }

    fun expand() {
        accumulatorPx = 0f
        if (isCollapsed) {
            isCollapsed = false
        }
    }
}

internal fun canSwipeGlobalTabs(
    isSecondaryTab: Boolean,
    isGlobalSearchVisible: Boolean,
    hasCompletedOnboarding: Boolean,
    isPlayerOverlayBlocking: Boolean,
    isEnrichmentSheetVisible: Boolean,
    isSongRecognitionVisible: Boolean,
    isChildOverlayBlocking: Boolean
): Boolean {
    return !isSecondaryTab &&
        !isGlobalSearchVisible &&
        hasCompletedOnboarding &&
        !isPlayerOverlayBlocking &&
        !isEnrichmentSheetVisible &&
        !isSongRecognitionVisible &&
        !isChildOverlayBlocking
}

@androidx.compose.runtime.Immutable
internal data class RootShellSettingsSlice(
    val themeMode: String,
    val themePreset: String,
    val customPrimaryColor: Long,
    val customSecondaryColor: Long,
    val customBackgroundColor: Long,
    val dynamicMaterialYouEnabled: Boolean,
    val showLayoutBounds: Boolean,
    val offlineMode: Boolean,
    val hasCompletedOnboarding: Boolean,
    val visualizerPerformanceMode: String,
    val visualizerFpsLimit: Int,
    val visualizerMasterEnabled: Boolean,
    val backgroundVisualizerEnabled: Boolean,
    val visualizerShowEverywhere: Boolean,
    val visualizerAlpha: Float,
    val lastVisualizerPresetId: Int,
    val visualizerColorMode: String
)

@androidx.compose.runtime.Immutable
internal data class RootPlayerShellState(
    val hasCurrentTrack: Boolean,
    val currentTrackId: Long?,
    val isFullPlayerVisible: Boolean,
    val isPlaying: Boolean,
    val isBlockingTabSwipeOverlayOpen: Boolean
)

