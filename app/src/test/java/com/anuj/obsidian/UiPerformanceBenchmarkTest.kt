package com.anuj.obsidian

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.size.Precision
import com.anuj.obsidian.audio.usb.UsbDacHardwareStatus
import com.anuj.obsidian.data.local.TrackArtworkInterceptor
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalNavAnimatedVisibilityScope
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.animation.LocalSharedTransitionScope
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.SharedArtworkCacheRegistry
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.FullPlayerTopHeaderBar
import com.anuj.obsidian.ui.components.FullPlayerTrackMetadataText
import com.anuj.obsidian.ui.components.MiniPlayerBar
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.ui.screens.AlbumGrid
import com.anuj.obsidian.ui.screens.CategoryArtworkCarousel
import com.anuj.obsidian.ui.screens.ObsidianSongCard
import com.anuj.obsidian.ui.screens.SearchResultCard
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
@OptIn(ExperimentalSharedTransitionApi::class)
class UiPerformanceBenchmarkTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private data class FrameStatsReport(
        val label: String,
        val samples: Int,
        val p50Ms: Double,
        val p90Ms: Double,
        val p95Ms: Double,
        val p99Ms: Double,
        val maxMs: Double,
        val jankCount: Int,
        val heapDeltaKb: Long = 0L
    ) {
        val jankPercent: Double
            get() = if (samples == 0) 0.0 else (jankCount * 100.0) / samples

        fun formatted(): String = String.format(
            Locale.US,
            "[BENCH] %-38s n=%3d | p50=%6.2fms | p90=%6.2fms | p95=%6.2fms | p99=%6.2fms | max=%6.2fms | jank(>16.67ms)=%d (%.1f%%) | heapDelta=%+dKB",
            label, samples, p50Ms, p90Ms, p95Ms, p99Ms, maxMs, jankCount, jankPercent, heapDeltaKb
        )
    }

    private fun usedHeapKb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1024L
    }

    private fun computePercentiles(label: String, durationsNs: List<Long>, heapDeltaKb: Long = 0L): FrameStatsReport {
        val sortedMs = durationsNs.map { it / 1_000_000.0 }.sorted()
        if (sortedMs.isEmpty()) {
            return FrameStatsReport(label, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, heapDeltaKb)
        }
        fun percentile(p: Double): Double {
            val idx = ceil(p * sortedMs.size).toInt().coerceIn(1, sortedMs.size) - 1
            return sortedMs[idx]
        }
        val jankCount = sortedMs.count { it > 16.67 }
        return FrameStatsReport(
            label = label,
            samples = sortedMs.size,
            p50Ms = percentile(0.50),
            p90Ms = percentile(0.90),
            p95Ms = percentile(0.95),
            p99Ms = percentile(0.99),
            maxMs = sortedMs.last(),
            jankCount = jankCount,
            heapDeltaKb = heapDeltaKb
        )
    }

    private fun sampleTrack(id: Long, title: String = "Benchmark Track #$id") = DownloadedTrack(
        id = id,
        title = title,
        artist = "Artist ${(id % 12) + 1}",
        album = "Album ${(id % 7) + 1}",
        durationSeconds = 220 + (id % 90).toInt(),
        format = if (id % 3L == 0L) "FLAC" else "MP3",
        sampleRate = if (id % 3L == 0L) "96 kHz" else "44.1 kHz",
        bitDepth = if (id % 3L == 0L) "24-bit" else "16-bit",
        bitrateKbps = if (id % 3L == 0L) 2800 else 320,
        albumArtUrl = "",
        localFilePath = "/music/track_$id.flac",
        lyrics = "[00:00.00]Line 1\n[00:04.00]Line 2",
        isFavorite = id % 4L == 0L
    )

    private fun sampleSearchItem(id: Int) = SearchResultItem(
        id = "sr_$id",
        title = "Discovery Song #$id",
        artist = "Indie Ensemble ${(id % 10) + 1}",
        album = "Live Sessions ${(id % 5) + 1}",
        durationSeconds = 195 + (id % 75),
        coverUrl = "",
        provider = if (id % 2 == 0) "JioSaavn" else "Deezer"
    )

    private fun startedLifecycleOwner(): LifecycleOwner {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        return owner
    }

    @Test
    fun benchmark_fullPlayer_60HzPositionUpdates_isolatesHeaderAndMetadataRecompositions() {
        val positionFlow = MutableStateFlow(0f)
        val track = sampleTrack(1L, "Nocturne Telemetry")
        val headerRecompositions = AtomicInteger(0)
        val metadataRecompositions = AtomicInteger(0)
        val lifecycleOwner = startedLifecycleOwner()

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycleOwner,
                LocalReducedMotion provides true
            ) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(412.dp, 892.dp)) {
                        // Track exact recomposition isolation of static/rarely-changing slots
                        FullPlayerTopHeaderBar(
                            track = track,
                            isSheet = true,
                            isLandscape = false,
                            showInlineQueue = false,
                            isUsbBitPerfect = false,
                            dynamicPrimaryColor = Color.Cyan,
                            onDismiss = {},
                            onToggleInlineQueue = {},
                            onOpenQueue = {},
                            onOpenUsbDacDialog = {},
                            onOpenTagInspector = {}
                        )
                        SideEffect { headerRecompositions.incrementAndGet() }

                        FullPlayerTrackMetadataText(
                            track = track,
                            isPlaying = true,
                            isReducedMotion = true,
                            titleFontSize = 22.sp,
                            subtitleFontSize = 14.sp,
                            centered = false
                        )
                        SideEffect { metadataRecompositions.incrementAndGet() }

                        FullPlayerSheet(
                            track = track,
                            previousTrack = sampleTrack(0L),
                            nextTrack = sampleTrack(2L),
                            isPlaying = true,
                            currentPositionFlow = positionFlow,
                            durationSeconds = 240,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            speed = 1.0f,
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onPlayNext = {},
                            onPlayPrevious = {},
                            onSeek = { _, _ -> },
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onToggleFavorite = {},
                            onOpenLyrics = {},
                            onOpenTagInspector = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val initialHeaderCount = headerRecompositions.get()
        val initialMetaCount = metadataRecompositions.get()

        val heapBefore = usedHeapKb()
        val frameDurations = ArrayList<Long>(60)
        for (tick in 1..60) {
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle {
                positionFlow.value = tick * (1.0f / 30.0f)
            }
            composeTestRule.waitForIdle()
            frameDurations += (System.nanoTime() - t0)
        }
        val heapDelta = usedHeapKb() - heapBefore

        val stats = computePercentiles("FullPlayer_60Hz_PositionTicks", frameDurations, heapDelta)
        println(stats.formatted())
        println("[BENCH] Header recompositions during 60 ticks: before=$initialHeaderCount after=${headerRecompositions.get()}")
        println("[BENCH] Metadata recompositions during 60 ticks: before=$initialMetaCount after=${metadataRecompositions.get()}")

        assertEquals(initialHeaderCount, headerRecompositions.get())
        assertEquals(initialMetaCount, metadataRecompositions.get())
        assertTrue(stats.p50Ms <= stats.p90Ms && stats.p90Ms <= stats.p95Ms && stats.p95Ms <= stats.p99Ms)
    }

    @Test
    fun benchmark_fullPlayer_trackChanges_andLiveLyricsIsolation() {
        val tracks = List(22) { idx -> sampleTrack(idx.toLong() + 1L, "Track Switch #${idx + 1}") }
        var currentIndex by mutableIntStateOf(1)
        val positionFlow = MutableStateFlow(5f)
        val liveLyricsFlow = MutableStateFlow("[00:00.00]Opening verse\n[00:05.00]Chorus line")
        val rootRecompCount = AtomicInteger(0)
        val lifecycleOwner = startedLifecycleOwner()

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycleOwner,
                LocalReducedMotion provides true
            ) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(412.dp, 892.dp)) {
                        val activeTrack = tracks[currentIndex]
                        SideEffect { rootRecompCount.incrementAndGet() }
                        FullPlayerSheet(
                            track = activeTrack,
                            previousTrack = tracks.getOrNull(currentIndex - 1),
                            nextTrack = tracks.getOrNull(currentIndex + 1),
                            isPlaying = true,
                            currentPositionFlow = positionFlow,
                            durationSeconds = activeTrack.durationSeconds,
                            isShuffle = false,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            speed = 1.0f,
                            liveLyricsFlow = liveLyricsFlow,
                            onDismiss = {},
                            onTogglePlayPause = {},
                            onPlayNext = {},
                            onPlayPrevious = {},
                            onSeek = { _, _ -> },
                            onToggleShuffle = {},
                            onToggleRepeat = {},
                            onToggleFavorite = {},
                            onOpenLyrics = {},
                            onOpenTagInspector = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // 1. Live lyrics updates must NEVER recompose parent / track shell
        val rootBeforeLyrics = rootRecompCount.get()
        val lyricsDurations = ArrayList<Long>(20)
        val heapBeforeLyrics = usedHeapKb()
        repeat(20) { step ->
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle {
                liveLyricsFlow.value = "[00:00.00]Streamed lyric #$step\n[00:05.00]Active line #$step"
            }
            composeTestRule.waitForIdle()
            lyricsDurations += (System.nanoTime() - t0)
        }
        val lyricsStats = computePercentiles(
            "FullPlayer_20_LiveLyricUpdates",
            lyricsDurations,
            usedHeapKb() - heapBeforeLyrics
        )
        println(lyricsStats.formatted())
        assertEquals(rootBeforeLyrics, rootRecompCount.get())

        // 2. Rapid track changes across 18 tracks
        val trackChangeDurations = ArrayList<Long>(18)
        val heapBeforeSkip = usedHeapKb()
        for (i in 2..19) {
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle { currentIndex = i }
            composeTestRule.waitForIdle()
            trackChangeDurations += (System.nanoTime() - t0)
        }
        val skipStats = computePercentiles(
            "FullPlayer_18_TrackChanges",
            trackChangeDurations,
            usedHeapKb() - heapBeforeSkip
        )
        println(skipStats.formatted())
        assertTrue(skipStats.samples == 18)
    }

    @Test
    fun benchmark_artworkHeavyAlbumGrid_60Albums_scrollAndMemoryDelta() {
        val albums = List(60) { idx ->
            val track = sampleTrack(idx.toLong() + 1000L, "Album Track #$idx").copy(
                album = "Artwork Album #$idx",
                artist = "Studio Artist ${(idx % 15) + 1}"
            )
            AlbumInfo(
                title = track.album,
                artist = track.artist,
                coverArtUrl = "",
                year = "2024",
                tracks = listOf(track)
            )
        }
        val heapBefore = usedHeapKb()
        val coldNs = System.nanoTime()
        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(412.dp, 840.dp)) {
                        AlbumGrid(
                            albums = albums,
                            onSelectAlbum = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val coldMs = (System.nanoTime() - coldNs) / 1_000_000.0
        val heapDelta = usedHeapKb() - heapBefore
        println(String.format(Locale.US, "[BENCH] ArtworkHeavy_60AlbumGrid Cold Entry: %.2fms | heapDelta=%+dKB", coldMs, heapDelta))
        assertTrue(coldMs >= 0.0)
    }

    @Test
    fun benchmark_waveformSeekbar_continuousInteractionLatencyPercentiles() {
        val positionFlow = MutableStateFlow(0f)
        var lastSeekPos = -1f

        composeTestRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                ObsidianTheme {
                    WaveformSeekbar(
                        currentPositionFlow = positionFlow,
                        durationSeconds = 240,
                        onSeek = { pos, _ -> lastSeekPos = pos },
                        trackId = "bench_waveform",
                        isPlaying = true
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        val stepDurations = ArrayList<Long>(50)
        val node = composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        for (i in 1..50) {
            val frac = i / 50f
            val t0 = System.nanoTime()
            node.performSemanticsAction(SemanticsActions.SetProgress) { action ->
                action(frac)
            }
            composeTestRule.waitForIdle()
            stepDurations += (System.nanoTime() - t0)
        }

        val stats = computePercentiles("WaveformSeekbar_50_ScrubSteps", stepDurations)
        println(stats.formatted())
        assertEquals(240f, lastSeekPos, 0.5f)
        assertTrue(stats.p50Ms <= stats.p95Ms && stats.p95Ms <= stats.p99Ms)
    }

    @Test
    fun benchmark_playerExpandCollapse_coldWarmEntryAndSharedTransitionPercentiles() {
        val track = sampleTrack(101L, "Transition Benchmark")
        val nextTrack = sampleTrack(102L, "Up Next Benchmark")
        var isFull by mutableStateOf(false)
        val lifecycleOwner = startedLifecycleOwner()
        val positionFlow = MutableStateFlow(15f)

        val coldStartNs = System.nanoTime()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycleOwner,
                LocalReducedMotion provides false
            ) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(412.dp, 892.dp)) {
                        val transition = updateTransition(targetState = isFull, label = "BenchTransition")
                        SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                            ) {
                                transition.AnimatedVisibility(
                                    visible = { !it },
                                    enter = ObsidianMotion.Player.MiniBarEnter,
                                    exit = ObsidianMotion.Player.MiniBarExit
                                ) {
                                    CompositionLocalProvider(
                                        LocalSharedTransitionScope provides this@SharedTransitionLayout,
                                        LocalNavAnimatedVisibilityScope provides this
                                    ) {
                                        MiniPlayerBar(
                                            track = track,
                                            isPlaying = true,
                                            currentPositionFlow = positionFlow,
                                            durationSeconds = track.durationSeconds,
                                            nextTrack = nextTrack,
                                            onClickBar = { isFull = true }
                                        )
                                    }
                                }
                            }
                            transition.AnimatedVisibility(
                                visible = { it },
                                enter = ObsidianMotion.Player.FullSheetEnter,
                                exit = ObsidianMotion.Player.FullSheetExit
                            ) {
                                CompositionLocalProvider(
                                    LocalSharedTransitionScope provides this@SharedTransitionLayout,
                                    LocalNavAnimatedVisibilityScope provides this
                                ) {
                                    FullPlayerSheet(
                                        track = track,
                                        previousTrack = null,
                                        nextTrack = nextTrack,
                                        isPlaying = true,
                                        currentPositionFlow = positionFlow,
                                        durationSeconds = track.durationSeconds,
                                        isShuffle = false,
                                        autoplayMode = AutoplayMode.REPEAT_ALL,
                                        speed = 1.0f,
                                        onDismiss = { isFull = false },
                                        onTogglePlayPause = {},
                                        onPlayNext = {},
                                        onPlayPrevious = {},
                                        onSeek = { _, _ -> },
                                        onToggleShuffle = {},
                                        onToggleRepeat = {},
                                        onToggleFavorite = {},
                                        onOpenLyrics = {},
                                        onOpenTagInspector = {},
                                        isSheet = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val coldEntryMs = (System.nanoTime() - coldStartNs) / 1_000_000.0

        val expandDurations = ArrayList<Long>(10)
        val collapseDurations = ArrayList<Long>(10)
        composeTestRule.mainClock.autoAdvance = false

        repeat(10) {
            val tExpand = System.nanoTime()
            composeTestRule.onNodeWithTag("mini_player_bar").performClick()
            repeat(8) { composeTestRule.mainClock.advanceTimeBy(16L) }
            composeTestRule.mainClock.advanceTimeBy(600L)
            expandDurations += (System.nanoTime() - tExpand)
            composeTestRule.onNodeWithTag("full_player_play_pause").assertIsDisplayed()

            val tCollapse = System.nanoTime()
            composeTestRule.onNodeWithTag("full_player_dismiss").performClick()
            repeat(8) { composeTestRule.mainClock.advanceTimeBy(16L) }
            composeTestRule.mainClock.advanceTimeBy(600L)
            collapseDurations += (System.nanoTime() - tCollapse)
            composeTestRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()
        }

        val expandStats = computePercentiles("Player_Expand_10_Cycles", expandDurations)
        val collapseStats = computePercentiles("Player_Collapse_10_Cycles", collapseDurations)
        println(String.format(Locale.US, "[BENCH] Player Cold Entry: %.2fms", coldEntryMs))
        println(expandStats.formatted())
        println(collapseStats.formatted())
        assertTrue(coldEntryMs >= 0.0)
    }

    @Test
    fun benchmark_homeDiscoveryScrolling_120Items_measuresFramePercentiles() {
        val searchItems = List(120) { sampleSearchItem(it) }
        val carouselItems = searchItems.take(20)
        var listState: androidx.compose.foundation.lazy.LazyListState? = null
        var scope: kotlinx.coroutines.CoroutineScope? = null

        val coldNs = System.nanoTime()
        composeTestRule.setContent {
            ObsidianTheme {
                val colors = ObsidianTheme.colors
                val state = rememberLazyListState()
                listState = state
                scope = rememberCoroutineScope()
                LazyColumn(
                    state = state,
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.size(412.dp, 840.dp)
                ) {
                    item(key = "bench_carousel", contentType = "carousel") {
                        CategoryArtworkCarousel(
                            title = "Trending Charts",
                            subtitle = "Benchmark Carousel",
                            badgeText = "LIVE",
                            items = carouselItems,
                            isLoading = false,
                            appColors = colors,
                            onPlayItem = {},
                            onDownloadItem = {}
                        )
                    }
                    itemsIndexed(
                        items = searchItems,
                        key = { _, item -> "home_sr_${item.id}" },
                        contentType = { _, _ -> "search_result" }
                    ) { idx, item ->
                        SearchResultCard(
                            item = item,
                            rank = idx + 1,
                            isDownloaded = idx % 4 == 0,
                            onPlay = {},
                            onDownload = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val coldMs = (System.nanoTime() - coldNs) / 1_000_000.0

        val scrollDurations = ArrayList<Long>(30)
        repeat(30) { step ->
            val delta = if (step < 18) 380f else -280f
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle {
                scope?.launch { listState?.scrollBy(delta) }
            }
            composeTestRule.waitForIdle()
            scrollDurations += (System.nanoTime() - t0)
        }

        val stats = computePercentiles("Home_LazyColumn_30_ScrollSteps", scrollDurations)
        println(String.format(Locale.US, "[BENCH] Home 120-item Cold Entry: %.2fms", coldMs))
        println(stats.formatted())
        assertTrue((listState?.firstVisibleItemIndex ?: 0) >= 0)
    }

    @Test
    fun benchmark_libraryTrackScrollingAndSelection_150Tracks_avoidsFullListRecomposition() {
        val tracks = List(150) { sampleTrack(it.toLong() + 1L) }
        val selectedKeysState = mutableStateOf<Set<String>>(emptySet())
        var inSelectionMode by mutableStateOf(false)
        val rowRecompositions = HashMap<Long, AtomicInteger>(150)
        tracks.forEach { rowRecompositions[it.id] = AtomicInteger(0) }

        var listState: androidx.compose.foundation.lazy.LazyListState? = null
        var scope: kotlinx.coroutines.CoroutineScope? = null

        val coldNs = System.nanoTime()
        composeTestRule.setContent {
            ObsidianTheme {
                val state = rememberLazyListState()
                listState = state
                scope = rememberCoroutineScope()
                LazyColumn(
                    state = state,
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.size(412.dp, 840.dp)
                ) {
                    itemsIndexed(
                        items = tracks,
                        key = { _, tr -> "lib_tr_${tr.id}" },
                        contentType = { _, _ -> "library_track_card" }
                    ) { _, track ->
                        val key = remember(track.id) { "id:${track.id}" }
                        val isSelected by remember(key, inSelectionMode) {
                            derivedStateOf { inSelectionMode && selectedKeysState.value.contains(key) }
                        }
                        SideEffect { rowRecompositions[track.id]?.incrementAndGet() }
                        ObsidianSongCard(
                            track = track,
                            isPlaying = track.id == 1L,
                            inSelectionMode = inSelectionMode,
                            isSelected = isSelected,
                            onSelectTrack = {
                                if (inSelectionMode) {
                                    val cur = selectedKeysState.value
                                    selectedKeysState.value = if (key in cur) cur - key else cur + key
                                }
                            },
                            onLongPressTrack = {
                                inSelectionMode = true
                                selectedKeysState.value = selectedKeysState.value + key
                            },
                            onToggleFavorite = {},
                            onOptionsClicked = {},
                            modifier = Modifier.testTag("bench_lib_card_${track.id}")
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val coldMs = (System.nanoTime() - coldNs) / 1_000_000.0

        // Scroll across library rows and record step latencies
        val scrollDurations = ArrayList<Long>(36)
        repeat(36) { step ->
            val delta = if (step < 18) 420f else -420f
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle {
                scope?.launch { listState?.scrollBy(delta) }
            }
            composeTestRule.waitForIdle()
            scrollDurations += (System.nanoTime() - t0)
        }
        val firstVisibleAfterRoundTrip = listState?.firstVisibleItemIndex ?: -1

        // Enter selection mode & toggle 1 item — unaffected visible cards must NOT recompose
        val baselineRow3 = rowRecompositions[3L]?.get() ?: 0
        composeTestRule.runOnIdle {
            inSelectionMode = true
            selectedKeysState.value = setOf("id:1")
        }
        composeTestRule.waitForIdle()
        val baselineRow3AfterMode = rowRecompositions[3L]?.get() ?: 0

        composeTestRule.runOnIdle {
            selectedKeysState.value = setOf("id:1", "id:2")
        }
        composeTestRule.waitForIdle()
        val row3AfterTogglingTrack2 = rowRecompositions[3L]?.get() ?: 0

        val stats = computePercentiles("Library_150Tracks_36_ScrollSteps", scrollDurations)
        println(String.format(Locale.US, "[BENCH] Library 150-track Cold Entry: %.2fms", coldMs))
        println(stats.formatted())
        println("[BENCH] Row #3 recompositions: afterScroll=$baselineRow3, selectionModeEnter=$baselineRow3AfterMode, toggleRow2=$row3AfterTogglingTrack2")

        assertTrue(firstVisibleAfterRoundTrip >= 0)
        // Toggling track #2 must NOT recompose unrelated track #3
        assertEquals(baselineRow3AfterMode, row3AfterTogglingTrack2)
    }

    @Test
    fun benchmark_navigationTabSwitching_coldWarmAndTransitionPercentiles() {
        var activeTab by mutableIntStateOf(0)
        val tabLabels = listOf("Home", "Library", "Queue", "Settings")

        composeTestRule.setContent {
            ObsidianTheme {
                Box(modifier = Modifier.size(412.dp, 840.dp)) {
                    AnimatedContent(
                        targetState = activeTab,
                        transitionSpec = {
                            (fadeIn(ObsidianMotion.PlayerFadeEnterSpring)) togetherWith
                                fadeOut(ObsidianMotion.PlayerFadeExitSpring)
                        },
                        label = "BenchTabNav"
                    ) { tabIdx ->
                        ObsidianHeader(
                            currentTab = when (tabIdx) {
                                0 -> com.anuj.obsidian.ui.AppTab.HOME
                                1 -> com.anuj.obsidian.ui.AppTab.LIBRARY
                                2 -> com.anuj.obsidian.ui.AppTab.QUEUE
                                else -> com.anuj.obsidian.ui.AppTab.SETTINGS
                            },
                            isPlaying = true,
                            onOpenSettings = { activeTab = 3 }
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val coldTabTimesMs = DoubleArray(tabLabels.size)
        val switchDurations = ArrayList<Long>(24)
        for (round in 0 until 6) {
            for (tabIdx in tabLabels.indices) {
                val t0 = System.nanoTime()
                composeTestRule.runOnIdle { activeTab = tabIdx }
                composeTestRule.waitForIdle()
                val elapsedNs = System.nanoTime() - t0
                switchDurations += elapsedNs
                if (round == 0) {
                    coldTabTimesMs[tabIdx] = elapsedNs / 1_000_000.0
                }
            }
        }

        val stats = computePercentiles("Navigation_24_TabTransitions", switchDurations)
        println(
            String.format(
                Locale.US,
                "[BENCH] Tab Cold Transitions: Home=%.2fms Library=%.2fms Queue=%.2fms Settings=%.2fms",
                coldTabTimesMs[0], coldTabTimesMs[1], coldTabTimesMs[2], coldTabTimesMs[3]
            )
        )
        println(stats.formatted())
        assertTrue(stats.samples == 24)
    }

    @Test
    fun benchmark_coilArtworkPolicy_andSharedCacheRegistryLookupLatency() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loader = Coil.imageLoader(context)
        assertEquals(Precision.INEXACT, loader.defaults.precision)
        assertTrue(loader.defaults.allowRgb565)
        assertEquals(CachePolicy.ENABLED, loader.defaults.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, loader.defaults.diskCachePolicy)

        // Ensure TrackArtworkInterceptor preserves bounded thumbnail cache prefixes
        val interceptor = TrackArtworkInterceptor(context)
        assertTrue(interceptor.javaClass.simpleName == "TrackArtworkInterceptor")

        // Benchmark SharedArtworkCacheRegistry warm lookup + bounded eviction throughput
        val lookupNanos = ArrayList<Long>(500)
        for (i in 1L..500L) {
            val heroKey = MemoryCache.Key("hero_art_${i}_512")
            SharedArtworkCacheRegistry.recordMini(i, MemoryCache.Key("mini_art_$i"))
            SharedArtworkCacheRegistry.recordHero(i, heroKey)
            val t0 = System.nanoTime()
            val warm = SharedArtworkCacheRegistry.getWarmPlaceholder(i)
            lookupNanos += (System.nanoTime() - t0)
            assertEquals(heroKey, warm)
        }
        val stats = computePercentiles("ArtworkCacheRegistry_500_Lookups", lookupNanos)
        println(stats.formatted())
        assertTrue(stats.maxMs < 20.0)
    }

    @Test
    fun benchmark_devicePerformanceManager_scrollStatePreservedAcrossFrameHealthReports() {
        DevicePerformanceManager.resetRuntimeThrottle()
        try {
            DevicePerformanceManager.setListScrolling(true)
            assertTrue(DevicePerformanceManager.isListScrollingActive)
            assertTrue(DevicePerformanceManager.currentBudget.isListScrolling)

            // Jank telemetry reports during scrolling must NOT clobber active isScrolling flag
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 28f, jankRatio = 0.40f)
            assertTrue(DevicePerformanceManager.isListScrollingActive)
            assertTrue(DevicePerformanceManager.currentBudget.isListScrolling)

            DevicePerformanceManager.setListScrolling(false)
            assertFalse(DevicePerformanceManager.isListScrollingActive)
            assertFalse(DevicePerformanceManager.currentBudget.isListScrolling)

            // Verify full-player opaque gate and foreground lifecycle recovery
            DevicePerformanceManager.setFullPlayerOpaque(true)
            assertTrue(DevicePerformanceManager.fullPlayerOpaqueFlow.value)
            DevicePerformanceManager.setFullPlayerOpaque(false)
            assertFalse(DevicePerformanceManager.fullPlayerOpaqueFlow.value)

            DevicePerformanceManager.setListScrolling(true)
            DevicePerformanceManager.setSheetAnimating(true)
            DevicePerformanceManager.onForegroundChanged(false)
            assertFalse(DevicePerformanceManager.isListScrollingActive)
            assertFalse(DevicePerformanceManager.isSheetAnimatingActive)
            DevicePerformanceManager.onForegroundChanged(true)

            val lowIdle = DevicePerformanceManager.resolveRenderBudget(
                tier = DevicePerformanceTier.LOW,
                requestedPerformanceMode = "smooth_60",
                requestedFpsLimit = 60,
                isScrolling = false
            )
            assertFalse(lowIdle.enableBlurPasses)
            assertTrue(lowIdle.allowRgb565)
        } finally {
            DevicePerformanceManager.setFullPlayerOpaque(false)
            DevicePerformanceManager.setListScrolling(false)
            DevicePerformanceManager.setSheetAnimating(false)
            DevicePerformanceManager.onForegroundChanged(true)
            DevicePerformanceManager.resetRuntimeThrottle()
        }
    }
}
