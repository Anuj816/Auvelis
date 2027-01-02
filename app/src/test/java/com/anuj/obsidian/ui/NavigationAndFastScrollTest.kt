package com.anuj.obsidian.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.canSwipeGlobalTabs
import com.anuj.obsidian.ui.components.ObsidianGridFastScroller
import com.anuj.obsidian.ui.components.ObsidianNavItem
import com.anuj.obsidian.ui.components.ObsidianSlidingBottomNavBar
import com.anuj.obsidian.ui.components.ObsidianVerticalFastScroller
import com.anuj.obsidian.ui.components.buildAlphabeticalSections
import com.anuj.obsidian.ui.components.buildIndexedAlphabeticalSections
import com.anuj.obsidian.ui.components.computeListThumbFraction
import com.anuj.obsidian.ui.components.computeNavDragSlotFromPointerX
import com.anuj.obsidian.ui.components.normalizeFastScrollLabel
import com.anuj.obsidian.ui.components.resolveFastScrollTarget
import com.anuj.obsidian.ui.components.resolveNavDragSettleIndex
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NavigationAndFastScrollTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun buildNavItems(): List<ObsidianNavItem> = listOf(
        ObsidianNavItem(AppTab.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_tab_home"),
        ObsidianNavItem(AppTab.LIBRARY, "Library", Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic, "nav_tab_library"),
        ObsidianNavItem(AppTab.QUEUE, "Queue", Icons.AutoMirrored.Filled.QueueMusic, Icons.AutoMirrored.Outlined.QueueMusic, "nav_tab_queue")
    )

    private fun generateLargeSongTitles(count: Int): List<String> {
        val prefixes = ('A'..'Z').map { it.toString() } + listOf("01 ", "99 ", "@")
        return List(count) { idx ->
            val bucket = prefixes[(idx * prefixes.size) / count]
            "${bucket}Track_$idx"
        }
    }

    // ------------------------------------------------------------------------
    // 1. Draggable Bottom Navigation — Pure Logic & Bounds Tests
    // ------------------------------------------------------------------------

    @Test
    fun computeNavDragSlotFromPointerX_handlesLtrRtlClampingAndInvalidInputs() {
        val width = 400f
        assertEquals(0f, computeNavDragSlotFromPointerX(50f, width, 4), 0.01f)
        assertEquals(1f, computeNavDragSlotFromPointerX(150f, width, 4), 0.01f)
        assertEquals(2f, computeNavDragSlotFromPointerX(250f, width, 4), 0.01f)
        assertEquals(3f, computeNavDragSlotFromPointerX(350f, width, 4), 0.01f)

        // Clamping beyond track edges
        assertEquals(0f, computeNavDragSlotFromPointerX(-200f, width, 4), 0.001f)
        assertEquals(3f, computeNavDragSlotFromPointerX(900f, width, 4), 0.001f)

        // RTL mirrors pointer coordinate cleanly
        assertEquals(3f, computeNavDragSlotFromPointerX(50f, width, 4, isRtl = true), 0.01f)
        assertEquals(0f, computeNavDragSlotFromPointerX(350f, width, 4, isRtl = true), 0.01f)

        // Degenerate / NaN safety
        assertEquals(0f, computeNavDragSlotFromPointerX(Float.NaN, width, 4), 0.001f)
        assertEquals(0f, computeNavDragSlotFromPointerX(100f, 0f, 4), 0.001f)
        assertEquals(0f, computeNavDragSlotFromPointerX(100f, width, 1), 0.001f)
    }

    @Test
    fun resolveNavDragSettleIndex_supportsSlowNearestQuickSwipeAndClamping() {
        // Slow drag snaps to nearest slot
        assertEquals(1, resolveNavDragSettleIndex(currentSlot = 1.38f, velocityXSlotsPerSec = 0.2f, itemCount = 4, startIndex = 0))
        assertEquals(2, resolveNavDragSettleIndex(currentSlot = 1.62f, velocityXSlotsPerSec = 0.0f, itemCount = 4, startIndex = 0))

        // Quick right swipe from start advances even before passing midpoint
        assertEquals(1, resolveNavDragSettleIndex(currentSlot = 0.24f, velocityXSlotsPerSec = 3.6f, itemCount = 4, startIndex = 0))
        // Quick left swipe from index 2 moves back to 1
        assertEquals(1, resolveNavDragSettleIndex(currentSlot = 1.78f, velocityXSlotsPerSec = -3.8f, itemCount = 4, startIndex = 2))

        // Out-of-bounds clamping across varying item counts
        assertEquals(0, resolveNavDragSettleIndex(currentSlot = -1.5f, velocityXSlotsPerSec = -12f, itemCount = 4, startIndex = 0))
        assertEquals(3, resolveNavDragSettleIndex(currentSlot = 5.0f, velocityXSlotsPerSec = 14f, itemCount = 4, startIndex = 3))
        assertEquals(4, resolveNavDragSettleIndex(currentSlot = 3.8f, velocityXSlotsPerSec = 6f, itemCount = 5, startIndex = 3))
        assertEquals(0, resolveNavDragSettleIndex(currentSlot = Float.NaN, velocityXSlotsPerSec = Float.NaN, itemCount = 3, startIndex = 1))
    }

    // ------------------------------------------------------------------------
    // 2. Draggable Bottom Navigation — Compose UI Robolectric Tests
    // ------------------------------------------------------------------------

    @Test
    fun bottomNavBar_tapDragQuickSwipeAndVerticalRejectionWorkReliably() {
        val navItems = buildNavItems()
        var selectedTab by mutableStateOf(AppTab.HOME)

        // Gesture arbitration uses the 3-tab configuration (no integrated
        // search destination); the 4-destination search layout is covered by
        // integratedSearchSegment_opensSearch below.
        composeTestRule.setContent {
            ObsidianTheme {
                val pagerState = rememberPagerState(
                    initialPage = navItems.indexOfFirst { it.tab == selectedTab }.coerceAtLeast(0),
                    pageCount = { navItems.size }
                )
                Box(modifier = Modifier.size(width = 400.dp, height = 220.dp)) {
                    ObsidianSlidingBottomNavBar(
                        items = navItems,
                        pagerState = pagerState,
                        activeIndex = navItems.indexOfFirst { it.tab == selectedTab },
                        appColors = ObsidianTheme.colors,
                        onOpenSearch = null,
                        onSelectTab = { selectedTab = it },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }

        // Normal tapping remains intact
        composeTestRule.onNodeWithTag("nav_tab_library").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppTab.LIBRARY, selectedTab)
        composeTestRule.onNodeWithTag("nav_tab_library").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        )

        // Vertical drag inside nav dock must NOT accidentally switch tab
        composeTestRule.onNodeWithTag("nav_dock_container").performTouchInput {
            val start = Offset(centerX, centerY)
            down(start)
            moveBy(Offset(0f, -65f))
            moveBy(Offset(0f, -65f))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(AppTab.LIBRARY, selectedTab)

        // Single-finger horizontal drag from left toward Queue settles near rightmost destination
        composeTestRule.onNodeWithTag("nav_dock_container").performTouchInput {
            down(Offset(left + width * 0.14f, centerY))
            moveTo(Offset(left + width * 0.50f, centerY))
            moveTo(Offset(left + width * 0.88f, centerY))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(AppTab.QUEUE, selectedTab)

        // Rapid left swipe settles smoothly toward Player or Library (strictly left of Queue)
        composeTestRule.onNodeWithTag("nav_dock_container").performTouchInput {
            val y = centerY
            down(Offset(left + width * 0.85f, y))
            advanceEventTime(16L)
            moveTo(Offset(left + width * 0.62f, y))
            advanceEventTime(16L)
            moveTo(Offset(left + width * 0.38f, y))
            advanceEventTime(16L)
            up()
        }
        composeTestRule.waitForIdle()
        assertTrue("Expected swipe left from QUEUE to land left of QUEUE, got $selectedTab", selectedTab.ordinal < AppTab.QUEUE.ordinal)
    }

    @Test
    fun integratedSearchSegment_opensSearchAndKeepsTabSelection() {
        val navItems = buildNavItems()
        var selectedTab by mutableStateOf(AppTab.LIBRARY)
        var searchClickedCount by mutableIntStateOf(0)

        composeTestRule.setContent {
            ObsidianTheme {
                val pagerState = rememberPagerState(
                    initialPage = navItems.indexOfFirst { it.tab == selectedTab }.coerceAtLeast(0),
                    pageCount = { navItems.size }
                )
                Box(modifier = Modifier.size(width = 400.dp, height = 220.dp)) {
                    ObsidianSlidingBottomNavBar(
                        items = navItems,
                        pagerState = pagerState,
                        activeIndex = navItems.indexOfFirst { it.tab == selectedTab },
                        appColors = ObsidianTheme.colors,
                        onOpenSearch = { searchClickedCount++ },
                        onSelectTab = { selectedTab = it },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }

        // The integrated search segment (last destination) is clickable.
        composeTestRule.onNodeWithTag("nav_search_orb").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, searchClickedCount)
        assertEquals(AppTab.LIBRARY, selectedTab)

        // Dragging far right onto the search segment commits search, not a tab.
        composeTestRule.onNodeWithTag("nav_dock_container").performTouchInput {
            down(Offset(left + width * 0.14f, centerY))
            moveTo(Offset(left + width * 0.50f, centerY))
            moveTo(Offset(left + width * 0.90f, centerY))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(2, searchClickedCount)
        assertEquals(AppTab.LIBRARY, selectedTab)
    }

    // ------------------------------------------------------------------------
    // 3. Fast Scroller — Pure Algorithm & Large Dataset Mapping Tests
    // ------------------------------------------------------------------------

    @Test
    fun normalizeFastScrollLabel_mapsLettersAccentsDigitsAndSymbolsCorrectly() {
        assertEquals("A", normalizeFastScrollLabel("aurora"))
        assertEquals("Z", normalizeFastScrollLabel("  Zebra"))
        assertEquals("E", normalizeFastScrollLabel("Été"))
        assertEquals("N", normalizeFastScrollLabel("Ñoño"))
        assertEquals("#", normalizeFastScrollLabel("01 Intro"))
        assertEquals("#", normalizeFastScrollLabel("99 Luftballons"))
        assertEquals("#", normalizeFastScrollLabel("[Live Bootleg]"))
        assertEquals("#", normalizeFastScrollLabel(""))
        assertEquals("#", normalizeFastScrollLabel("   "))
    }

    @Test
    fun buildAlphabeticalSections_andTargetResolution_scaleAcross2500TracksAscAndDesc() {
        val titles = generateLargeSongTitles(2500)
        val ascSections = buildAlphabeticalSections(
            itemCount = titles.size,
            labelAt = { titles[it] },
            headerOffset = 1
        )
        assertTrue(ascSections.size >= 27)
        assertEquals("A", ascSections.first().label)
        assertEquals(1, ascSections.first().targetIndex)
        assertEquals("#", ascSections.last().label)

        // Top fraction -> first data row (headerOffset = 1)
        val topTarget = resolveFastScrollTarget(
            fraction = 0f,
            totalDataCount = titles.size,
            headerOffset = 1,
            maxLazyIndex = titles.size,
            sections = ascSections
        )
        assertEquals(1, topTarget.lazyIndex)
        assertEquals("A", topTarget.bubbleLabel)

        // Middle fraction -> around N/M region
        val midTarget = resolveFastScrollTarget(
            fraction = 0.5f,
            totalDataCount = titles.size,
            headerOffset = 1,
            maxLazyIndex = titles.size,
            sections = ascSections
        )
        assertTrue(midTarget.lazyIndex in 900..1700)
        assertTrue(midTarget.bubbleLabel.isNotBlank())

        // Bottom fraction -> near final items
        val bottomTarget = resolveFastScrollTarget(
            fraction = 1f,
            totalDataCount = titles.size,
            headerOffset = 1,
            maxLazyIndex = titles.size,
            sections = ascSections
        )
        assertEquals("#", bottomTarget.bubbleLabel)
        assertTrue(bottomTarget.lazyIndex >= titles.size - 120)

        // Descending order reverses A..Z cleanly without breaking section jumps
        val descTitles = titles.reversed()
        val descSections = buildAlphabeticalSections(
            itemCount = descTitles.size,
            labelAt = { descTitles[it] },
            headerOffset = 0
        )
        assertEquals("#", descSections.first().label)
        assertEquals("A", descSections.last().label)

        // Indexed sections (e.g., FolderHierarchy with directory header + file header offset)
        val combined = listOf("AlphaDir", "BetaDir", "GammaTrack", "ZetaTrack")
        val indexed = buildIndexedAlphabeticalSections(
            itemCount = combined.size,
            labelAt = { combined[it] },
            lazyIndexAt = { idx -> if (idx < 2) 1 + idx else 3 + (idx - 2) }
        )
        assertEquals(listOf("A" to 1, "B" to 2, "G" to 3, "Z" to 4), indexed.map { it.label to it.targetIndex })
    }

    @Test
    fun resolveFastScrollTarget_proportionalFallbackAndThumbFractionClampSafely() {
        val proportionalTarget = resolveFastScrollTarget(
            fraction = 0.5f,
            totalDataCount = 500,
            headerOffset = 1,
            maxLazyIndex = 500,
            sections = emptyList(),
            proportionalLabelAt = { idx -> "0${idx / 60}:00" }
        )
        assertTrue(proportionalTarget.lazyIndex in 248..252)
        assertEquals("04:00", proportionalTarget.bubbleLabel)

        // Invalid / out-of-bounds fractions clamp cleanly
        assertEquals(1, resolveFastScrollTarget(Float.NaN, 100, 1, 100, emptyList()).lazyIndex)
        assertEquals(1, resolveFastScrollTarget(-2f, 100, 1, 100, emptyList()).lazyIndex)
        assertEquals(100, resolveFastScrollTarget(5f, 100, 1, 100, emptyList()).lazyIndex)

        // Thumb fraction stays normalized in [0f..1f]
        assertEquals(0f, computeListThumbFraction(100, 10, 0, 0, 100, true, false), 0.001f)
        assertEquals(1f, computeListThumbFraction(100, 10, 90, 0, 100, false, true), 0.001f)
        val midThumb = computeListThumbFraction(100, 10, 45, 50, 100, true, true)
        assertTrue(midThumb in 0.45f..0.55f)
    }

    // ------------------------------------------------------------------------
    // 4. Fast Scroller — Compose UI Robolectric Tests (Lists, Grids, Sizes)
    // ------------------------------------------------------------------------

    @Test
    fun verticalFastScroller_handles2000SongsDragReversalReleaseAndNormalScroll() {
        val titles = generateLargeSongTitles(2000)
        val sections = buildAlphabeticalSections(titles.size, labelAt = { titles[it] })
        var activeCount by mutableIntStateOf(titles.size)
        var capturedListState: androidx.compose.foundation.lazy.LazyListState? = null

        composeTestRule.setContent {
            ObsidianTheme {
                val listState = rememberLazyListState()
                capturedListState = listState
                val visibleTitles = titles.take(activeCount)
                val visibleSections = if (activeCount == titles.size) {
                    sections
                } else {
                    buildAlphabeticalSections(visibleTitles.size, labelAt = { visibleTitles[it] })
                }

                Box(modifier = Modifier.size(width = 390.dp, height = 700.dp)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("test_fast_scroll_list"),
                        contentPadding = PaddingValues(end = 24.dp, bottom = 24.dp)
                    ) {
                        itemsIndexed(visibleTitles) { idx, title ->
                            Text(
                                text = "$idx: $title",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                            )
                        }
                    }
                    ObsidianVerticalFastScroller(
                        listState = listState,
                        itemCount = visibleTitles.size,
                        sections = visibleSections,
                        bottomClearance = 16.dp,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fast_scroller_track").assertIsDisplayed()
        composeTestRule.onNodeWithTag("fast_scroller_thumb").assertIsDisplayed()
        composeTestRule.onNodeWithTag("fast_scroller_bubble").assertDoesNotExist()

        // Drag down along right-edge track, reverse direction back near top, hold, then release
        composeTestRule.onNodeWithTag("fast_scroller_track").performTouchInput {
            down(Offset(centerX, top + 12f))
            moveTo(Offset(centerX, top + height * 0.55f))
            moveTo(Offset(centerX, top + height * 0.92f))
        }
        composeTestRule.waitForIdle()
        val deepIndex = capturedListState!!.firstVisibleItemIndex
        assertTrue("Expected fast scroll drag near bottom to jump past index 1400, was $deepIndex", deepIndex > 1400)
        composeTestRule.onNodeWithTag("fast_scroller_bubble").assertIsDisplayed()

        // Reverse drag rapidly back upward before releasing
        composeTestRule.onNodeWithTag("fast_scroller_track").performTouchInput {
            moveTo(Offset(centerX, top + height * 0.12f))
            up()
        }
        composeTestRule.waitForIdle()
        val reversedIndex = capturedListState!!.firstVisibleItemIndex
        assertTrue("Expected upward reversal to return near top (< 500), was $reversedIndex", reversedIndex < 500)
        composeTestRule.onNodeWithTag("fast_scroller_bubble").assertDoesNotExist()

        // Normal scrolling continues smoothly after fast scroll drag release
        composeTestRule.onNodeWithTag("test_fast_scroll_list").performTouchInput {
            swipeUp()
        }
        composeTestRule.waitForIdle()
        assertTrue("Expected normal scroll after release to advance list", capturedListState!!.firstVisibleItemIndex >= reversedIndex)

        // Shrinking list below scroll threshold removes fast scroller cleanly without crashes
        composeTestRule.runOnUiThread {
            activeCount = 4
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fast_scroller_track").assertDoesNotExist()
    }

    @Test
    fun gridFastScroller_scrolls300AlbumsInLandscapeContainerAndClearsBubbleOnRelease() {
        val albums = generateLargeSongTitles(300)
        val sections = buildAlphabeticalSections(albums.size, labelAt = { albums[it] })
        var capturedGridState: androidx.compose.foundation.lazy.grid.LazyGridState? = null

        composeTestRule.setContent {
            ObsidianTheme {
                val gridState = rememberLazyGridState()
                capturedGridState = gridState
                // Landscape / wide tablet-like aspect dimensions
                Box(modifier = Modifier.size(width = 780.dp, height = 360.dp)) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(end = 24.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(albums) { _, name ->
                            Box(modifier = Modifier.height(96.dp)) {
                                Text(name)
                            }
                        }
                    }
                    ObsidianGridFastScroller(
                        gridState = gridState,
                        itemCount = albums.size,
                        sections = sections,
                        bottomClearance = 16.dp,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fast_scroller_track").assertIsDisplayed()

        composeTestRule.onNodeWithTag("fast_scroller_track").performTouchInput {
            down(Offset(centerX, top + 8f))
            moveTo(Offset(centerX, top + height * 0.85f))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fast_scroller_bubble").assertIsDisplayed()
        assertTrue(capturedGridState!!.firstVisibleItemIndex > 180)

        composeTestRule.onNodeWithTag("fast_scroller_track").performTouchInput {
            up()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("fast_scroller_bubble").assertDoesNotExist()
    }

    // ------------------------------------------------------------------------
    // 5. Global Horizontal Tab Swiping & Modal Gating Tests
    // ------------------------------------------------------------------------

    @Test
    fun canSwipeGlobalTabs_strictlyGatesAllOverlaysDialogsAndSecondaryTabs() {
        assertTrue(
            canSwipeGlobalTabs(
                isSecondaryTab = false,
                isGlobalSearchVisible = false,
                hasCompletedOnboarding = true,
                isPlayerOverlayBlocking = false,
                isEnrichmentSheetVisible = false,
                isSongRecognitionVisible = false,
                isChildOverlayBlocking = false
            )
        )
        assertFalse(canSwipeGlobalTabs(true, false, true, false, false, false, false))
        assertFalse(canSwipeGlobalTabs(false, true, true, false, false, false, false))
        assertFalse(canSwipeGlobalTabs(false, false, false, false, false, false, false))
        assertFalse(canSwipeGlobalTabs(false, false, true, true, false, false, false))
        assertFalse(canSwipeGlobalTabs(false, false, true, false, true, false, false))
        assertFalse(canSwipeGlobalTabs(false, false, true, false, false, true, false))
        assertFalse(canSwipeGlobalTabs(false, false, true, false, false, false, true))
    }

    @Test
    fun globalHorizontalPager_swipesBetweenTabsSyncsNavAndDoesNotConflictWithFastScroll() {
        val navItems = buildNavItems()
        val titles = generateLargeSongTitles(400)
        val sections = buildAlphabeticalSections(titles.size, labelAt = { titles[it] })
        var isOverlayBlocking by mutableStateOf(false)
        var currentPageSeen = 0
        var capturedListState: androidx.compose.foundation.lazy.LazyListState? = null

        composeTestRule.setContent {
            ObsidianTheme {
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { navItems.size })
                val scope = rememberCoroutineScope()
                currentPageSeen = pagerState.currentPage

                Column(modifier = Modifier.size(width = 400.dp, height = 720.dp)) {
                    HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = canSwipeGlobalTabs(
                            isSecondaryTab = false,
                            isGlobalSearchVisible = false,
                            hasCompletedOnboarding = true,
                            isPlayerOverlayBlocking = isOverlayBlocking,
                            isEnrichmentSheetVisible = false,
                            isSongRecognitionVisible = false,
                            isChildOverlayBlocking = false
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("global_test_pager")
                    ) { page ->
                        if (page == 1) {
                            val listState = rememberLazyListState()
                            capturedListState = listState
                            Box(modifier = Modifier.fillMaxSize()) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(end = 24.dp)
                                ) {
                                    itemsIndexed(titles) { idx, t ->
                                        Text("$idx: $t", modifier = Modifier.height(52.dp))
                                    }
                                }
                                ObsidianVerticalFastScroller(
                                    listState = listState,
                                    itemCount = titles.size,
                                    sections = sections,
                                    bottomClearance = 16.dp,
                                    modifier = Modifier.align(Alignment.CenterEnd)
                                )
                            }
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Page $page")
                            }
                        }
                    }
                    ObsidianSlidingBottomNavBar(
                        items = navItems,
                        pagerState = pagerState,
                        activeIndex = pagerState.currentPage,
                        appColors = ObsidianTheme.colors,
                        onSelectTab = { tab ->
                            val idx = navItems.indexOfFirst { it.tab == tab }
                            if (idx >= 0) {
                                scope.launch { pagerState.scrollToPage(idx) }
                            }
                        }
                    )
                }
            }
        }

        // Swipe left across HorizontalPager moves page 0 -> 1 (Home -> Library)
        composeTestRule.onNodeWithTag("global_test_pager").performTouchInput {
            down(Offset(left + width * 0.85f, centerY))
            moveTo(Offset(left + width * 0.45f, centerY))
            moveTo(Offset(left + width * 0.10f, centerY))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(1, currentPageSeen)

        // Vertical fast scroll inside page 1 scrolls Library list WITHOUT moving off page 1
        composeTestRule.onNodeWithTag("fast_scroller_track").performTouchInput {
            down(Offset(centerX, top + 12f))
            moveTo(Offset(centerX, top + height * 0.80f))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(1, currentPageSeen)
        assertTrue(capturedListState!!.firstVisibleItemIndex > 150)

        // Modal overlay active locks HorizontalPager against edge-to-edge swipe
        composeTestRule.runOnUiThread { isOverlayBlocking = true }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("global_test_pager").performTouchInput {
            down(Offset(left + width * 0.85f, centerY))
            moveTo(Offset(left + width * 0.10f, centerY))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(1, currentPageSeen)

        // Dismissing overlay restores horizontal swiping (page 1 -> 0)
        composeTestRule.runOnUiThread { isOverlayBlocking = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("global_test_pager").performTouchInput {
            down(Offset(left + width * 0.15f, centerY))
            moveTo(Offset(left + width * 0.88f, centerY))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(0, currentPageSeen)
    }
}
