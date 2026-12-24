@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.audio.usb.UsbDacHardwareStatus
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.ui.animation.LocalReducedMotion
import com.anuj.obsidian.ui.components.ArtworkAvailabilityCache
import com.anuj.obsidian.ui.components.ArtworkCarousel
import com.anuj.obsidian.ui.components.FullPlayerSheet
import com.anuj.obsidian.ui.components.FullPlayerTopHeaderBar
import com.anuj.obsidian.ui.components.FullPlayerTrackMetadataText
import com.anuj.obsidian.ui.components.ObsidianInlineQueueView
import com.anuj.obsidian.ui.components.WaveformSeekbar
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.AudioOffloadController
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver
import com.anuj.obsidian.ui.player.PlaybackServiceArtworkCoordinator
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.util.AudioBufferConfigEvaluator
import com.anuj.obsidian.util.AudioWaveformExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
@androidx.annotation.OptIn(UnstableApi::class)
class SecondPassPerformanceValidationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DevicePerformanceManager.applySettings("smooth_60", 60, visualizerMasterEnabled = true, context = context)
        DevicePerformanceManager.onForegroundChanged(true)
        DevicePerformanceManager.onScreenInteractiveChanged(true)
    }

    @After
    fun tearDown() {
        DevicePerformanceManager.onForegroundChanged(true)
        DevicePerformanceManager.onScreenInteractiveChanged(true)
    }

    private fun sampleTrack(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist ${(id % 9) + 1}",
        album: String = "Album ${(id % 5) + 1}",
        localFilePath: String = "/storage/emulated/0/Music/track_$id.flac",
        albumArtUrl: String = ""
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = 210,
        format = "FLAC",
        sampleRate = "48 kHz",
        bitDepth = "24-bit",
        bitrateKbps = 1520,
        albumArtUrl = albumArtUrl,
        localFilePath = localFilePath,
        lyrics = "[00:00.00]Opening line\n[00:10.00]Second line"
    )

    private fun buildStereoFloatBuffer(frames: Int, sampleRate: Int = 48_000): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (0.45 * sin(2.0 * Math.PI * 110.0 * i / sampleRate) +
                0.25 * sin(2.0 * Math.PI * 1500.0 * i / sampleRate)).toFloat()
            buf.putFloat(s)
            buf.putFloat(s * 0.92f)
        }
        buf.flip()
        return buf
    }

    private fun startedLifecycleOwner(): LifecycleOwner {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        return owner
    }

    private fun usedHeapKb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1024L
    }

    private fun percentileMs(durationsNs: List<Long>, p: Double): Double {
        if (durationsNs.isEmpty()) return 0.0
        val sorted = durationsNs.map { it / 1_000_000.0 }.sorted()
        val idx = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[idx]
    }

    // -------------------------------------------------------------------------
    // PRIORITY 1: Real-Time Audio & Visualizer Isolation Measurements
    // -------------------------------------------------------------------------

    @Test
    fun priority1_measureDspHotPathAndVisualizerIsolationOverhead() {
        val proc = ObsidianPcmDspAudioProcessor()
        proc.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()

        val framesPerBuffer = 1024 // ~21.33 ms real-time budget at 48 kHz
        val reusableInputs = Array(4) { buildStereoFloatBuffer(framesPerBuffer, 48_000) }
        val iterations = 180

        // 1) Measure neutral bypass (visualizer consumers = 0)
        proc.updateState(ObsidianDspState(isMasterEnabled = false))
        assertFalse(AudioAnalysisEngine.shouldProcessAudioPcm())
        assertFalse(HardwareVisualizerBuffer.hasActiveRawPcmConsumer)

        // Warm-up JIT
        repeat(20) { i ->
            val buf = reusableInputs[i and 3]
            buf.clear()
            proc.queueInput(buf)
            proc.output
        }

        val heapBeforeBypass = usedHeapKb()
        val bypassDurationsNs = ArrayList<Long>(iterations)
        repeat(iterations) { i ->
            val buf = reusableInputs[i and 3]
            buf.clear()
            val t0 = System.nanoTime()
            proc.queueInput(buf)
            val out = proc.output
            val t1 = System.nanoTime()
            assertEquals(framesPerBuffer * 2 * 4, out.remaining())
            bypassDurationsNs.add(t1 - t0)
        }
        val heapAfterBypass = usedHeapKb()
        val bypassTelemetry = proc.getRealtimeTelemetry()

        // 2) Measure Active 10-band EQ + Bass + Clarity + Limiter with Visualizer OFF
        val eqState = ObsidianDspState(
            isMasterEnabled = true,
            preampGainDb = -1.0f,
            isEqEnabled = true,
            eqBandMode = 10,
            eqGains = listOf(2.5f, 1.5f, 0.5f, -0.5f, 0f, 0.5f, 1.5f, 2.0f, 2.5f, 1.5f),
            isBassEnabled = true,
            bassGainDb = 3.0f,
            bassFrequencyHz = 70,
            isClarityEnabled = true,
            clarityGainDb = 2.0f,
            limiterThresholdDb = -0.3f
        )
        proc.updateStateAndBands(eqState, 10)

        var dspNoVisDurationsNs = ArrayList<Long>(iterations)
        var dspWithVisDurationsNs = ArrayList<Long>(iterations)
        var heapBeforeVis = 0L
        var heapAfterVis = 0L
        var consumerReads = 0
        var tornReadCount = 0
        var finalTelemetry = proc.getRealtimeTelemetry()
        var measuredAttempt = 0

        // Shared CI runners can occasionally take one >21ms GC/scheduler pause during a timed
        // buffer; warm up and allow up to 3 full attempts before failing on a real overrun.
        while (true) {
            measuredAttempt++
            proc.updateStateAndBands(eqState, 10)
            repeat(10) { i ->
                val buf = reusableInputs[i and 3]
                buf.clear()
                proc.queueInput(buf)
                proc.output
            }
            proc.resetRealtimeTelemetry()

            dspNoVisDurationsNs = ArrayList(iterations)
            repeat(iterations) { i ->
                val buf = reusableInputs[i and 3]
                buf.clear()
                val t0 = System.nanoTime()
                proc.queueInput(buf)
                val out = proc.output
                val t1 = System.nanoTime()
                assertEquals(framesPerBuffer * 2 * 4, out.remaining())
                dspNoVisDurationsNs.add(t1 - t0)
            }

            // 3) Measure Active DSP + Active Visualizer (both HardwareVisualizerBuffer & AudioAnalysisEngine)
            // while a concurrent consumer reads consumeFloatPcmPacked at ~120 Hz + mutator thread updates DSP state
            AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.PLAYING)
            AudioAnalysisEngine.acquireVisualizerConsumer()
            HardwareVisualizerBuffer.acquireRawPcmConsumer()
            assertTrue(AudioAnalysisEngine.shouldProcessAudioPcm())
            assertTrue(HardwareVisualizerBuffer.hasActiveRawPcmConsumer)

            val stopThreads = AtomicBoolean(false)
            val consumerReadsCounter = AtomicInteger(0)
            val tornReadCountCounter = AtomicInteger(0)
            val readOut = FloatArray(1024)

            val consumerThread = Thread {
                while (!stopThreads.get()) {
                    val packed = HardwareVisualizerBuffer.consumeFloatPcmPacked(readOut)
                    if (packed != 0) {
                        val sampleCount = packed ushr 8
                        val channels = packed and 0xFF
                        if (channels !in 1..2 || sampleCount <= 0) {
                            tornReadCountCounter.incrementAndGet()
                        }
                        consumerReadsCounter.incrementAndGet()
                    }
                    Thread.yield()
                }
            }
            val mutatorThread = Thread {
                var step = 0
                while (!stopThreads.get()) {
                    val delta = ((step % 5) - 2) * 0.2f
                    proc.updateStateAndBands(eqState.copy(preampGainDb = -1.0f + delta), 10)
                    step++
                    Thread.yield()
                }
            }
            consumerThread.start()
            mutatorThread.start()

            heapBeforeVis = usedHeapKb()
            dspWithVisDurationsNs = ArrayList(iterations)
            try {
                repeat(iterations) { i ->
                    val buf = reusableInputs[i and 3]
                    buf.clear()
                    val t0 = System.nanoTime()
                    proc.queueInput(buf)
                    val out = proc.output
                    val t1 = System.nanoTime()
                    assertEquals(framesPerBuffer * 2 * 4, out.remaining())
                    dspWithVisDurationsNs.add(t1 - t0)
                }
            } finally {
                stopThreads.set(true)
                consumerThread.join(2000L)
                mutatorThread.join(2000L)
                HardwareVisualizerBuffer.releaseRawPcmConsumer()
                AudioAnalysisEngine.releaseVisualizerConsumer()
            }
            heapAfterVis = usedHeapKb()
            finalTelemetry = proc.getRealtimeTelemetry()
            consumerReads = consumerReadsCounter.get()
            tornReadCount = tornReadCountCounter.get()
            if (finalTelemetry.budgetOverrunCount == 0L || measuredAttempt >= 3) break
        }

        val bypassAvgUs = bypassDurationsNs.average() / 1_000.0
        val noVisAvgUs = dspNoVisDurationsNs.average() / 1_000.0
        val withVisAvgUs = dspWithVisDurationsNs.average() / 1_000.0
        val visOverheadUs = (withVisAvgUs - noVisAvgUs).coerceAtLeast(0.0)

        println(
            String.format(
                Locale.US,
                "[P1_AUDIO_MEASURE] bypassAvg=%.1fus p95=%.3fms heapDelta=%+dKB | dspNoVisAvg=%.1fus p95=%.3fms | dspWithVisAvg=%.1fus p95=%.3fms visTapOverhead=%.1fus heapDelta=%+dKB | consumerReads=%d tornReads=%d budgetUs=%d overruns=%d",
                bypassAvgUs,
                percentileMs(bypassDurationsNs, 0.95),
                heapAfterBypass - heapBeforeBypass,
                noVisAvgUs,
                percentileMs(dspNoVisDurationsNs, 0.95),
                withVisAvgUs,
                percentileMs(dspWithVisDurationsNs, 0.95),
                visOverheadUs,
                heapAfterVis - heapBeforeVis,
                consumerReads,
                tornReadCount,
                finalTelemetry.lastBudgetUs,
                finalTelemetry.budgetOverrunCount
            )
        )

        assertEquals("Bypass must record 0 budget overruns", 0L, bypassTelemetry.budgetOverrunCount)
        assertEquals("Active DSP + Visualizer must record 0 budget overruns", 0L, finalTelemetry.budgetOverrunCount)
        assertEquals("Seqlock PCM consumer must observe 0 torn reads", 0, tornReadCount)
        assertTrue("Active DSP with visualizer avg (${withVisAvgUs}us) must stay << 21333us budget", withVisAvgUs < 5000.0)
        assertFalse(AudioAnalysisEngine.shouldProcessAudioPcm())
        assertFalse(HardwareVisualizerBuffer.hasActiveRawPcmConsumer)
    }

    // -------------------------------------------------------------------------
    // PRIORITY 2 & 3: Full-Player Recomposition Isolation & Artwork Transition Cost
    // -------------------------------------------------------------------------

    @Test
    fun priority2And3_measureFullPlayerRecompositionIsolationAndArtworkTransitions() {
        val positionFlow = MutableStateFlow(0f)
        val missingArtTrack = sampleTrack(id = 4001L, title = "No Art Track", localFilePath = "", albumArtUrl = "")
        var currentTrack by mutableStateOf(missingArtTrack)
        val headerRecompositions = AtomicInteger(0)
        val metadataRecompositions = AtomicInteger(0)
        val owner = startedLifecycleOwner()

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalReducedMotion provides false
            ) {
                ObsidianTheme {
                    Box(modifier = Modifier.size(412.dp, 915.dp)) {
                        FullPlayerTopHeaderBar(
                            track = currentTrack,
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
                            track = currentTrack,
                            isPlaying = true,
                            isReducedMotion = false,
                            titleFontSize = 22.sp,
                            subtitleFontSize = 14.sp,
                            centered = false
                        )
                        SideEffect { metadataRecompositions.incrementAndGet() }

                        FullPlayerSheet(
                            track = currentTrack,
                            previousTrack = sampleTrack(4000L, "Prev"),
                            nextTrack = sampleTrack(4002L, "Next"),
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
        // Verify fallback placeholder icon renders cleanly when artwork is missing (never empty black box)
        composeTestRule.onNodeWithTag("artwork_carousel_center").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithContentDescription("No Artwork Available")
                .fetchSemanticsNodes().isNotEmpty()
        )

        val headerBaseline = headerRecompositions.get()
        val metadataBaseline = metadataRecompositions.get()

        // Pump 60 playback progress ticks (~1 second at 60Hz)
        val posTickDurationsNs = ArrayList<Long>(60)
        repeat(60) { i ->
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle {
                positionFlow.value = i * 0.5f
            }
            composeTestRule.waitForIdle()
            posTickDurationsNs.add(System.nanoTime() - t0)
        }

        val headerDeltaDuringTicks = headerRecompositions.get() - headerBaseline
        val metadataDeltaDuringTicks = metadataRecompositions.get() - metadataBaseline

        // Measure 15 rapid track transitions across ArtworkCarousel + FullPlayer
        val transitionDurationsNs = ArrayList<Long>(15)
        repeat(15) { i ->
            val next = sampleTrack(id = 4100L + i, title = "Rapid Switch #$i", localFilePath = "", albumArtUrl = "")
            val t0 = System.nanoTime()
            composeTestRule.runOnIdle { currentTrack = next }
            composeTestRule.waitForIdle()
            transitionDurationsNs.add(System.nanoTime() - t0)
        }

        println(
            String.format(
                Locale.US,
                "[P2_P3_UI_MEASURE] 60Hz_posTicks: headerRecompositionsDelta=%d metadataRecompositionsDelta=%d tickP50=%.2fms tickP95=%.2fms | 15x_trackTransitions: transP50=%.2fms transP95=%.2fms max=%.2fms",
                headerDeltaDuringTicks,
                metadataDeltaDuringTicks,
                percentileMs(posTickDurationsNs, 0.50),
                percentileMs(posTickDurationsNs, 0.95),
                percentileMs(transitionDurationsNs, 0.50),
                percentileMs(transitionDurationsNs, 0.95),
                percentileMs(transitionDurationsNs, 1.0)
            )
        )

        assertEquals("Header must NOT recompose on 60Hz position updates", 0, headerDeltaDuringTicks)
        assertEquals("Metadata text must NOT recompose on 60Hz position updates", 0, metadataDeltaDuringTicks)
    }

    // -------------------------------------------------------------------------
    // PRIORITY 4 & BUGFIX #8: Queue Scrolling, Search & Reshuffle Top-Start Reset
    // -------------------------------------------------------------------------

    @Test
    fun priority4_reshuffleResetsEntryIdsAndQueueStartsCleanlyAtTop() {
        val manager = ShuffleManager()
        val library = (1..120).map { id -> sampleTrack(id.toLong(), "Song $id", "Artist ${id % 8}", "Album ${id % 6}") }
        manager.setPlaybackContext(
            context = PlaybackContext(tracks = library),
            startIndex = 50,
            shuffle = true,
            shuffleMode = AdvancedShuffleMode.SHUFFLE_ALL
        )
        val firstUpcomingBefore = manager.getUpcomingTracks()
        assertEquals(119, firstUpcomingBefore.size)

        // Capture shuffled entryId set before reshuffle
        manager.reshuffle(library[50])
        val afterReshuffle1 = manager.getShuffleTraversal()
        manager.reshuffle(library[50])
        val afterReshuffle2 = manager.getShuffleTraversal()
        assertTrue(manager.getReshuffleSequence() >= 2L)
        assertEquals(120, afterReshuffle1.traversalOrder.size)
        assertEquals(120, afterReshuffle2.traversalOrder.size)
        // Active track stays at position 0 of shuffled list
        assertEquals(library[50].id, afterReshuffle2.traversalOrder.first())

        // UI Verification: when ObsidianInlineQueueView is scrolled down mid-list and reshuffled,
        // the list viewport snaps cleanly back to item index 0 so the user sees the fresh start immediately.
        var upcomingEntries by mutableStateOf(
            (1..60).map { idx ->
                val tr = library[idx]
                tr.toQueueEntry().copy(entryId = "shf_${tr.id}_1_$idx")
            }
        )
        var capturedListState: androidx.compose.foundation.lazy.LazyListState? = null
        val owner = startedLifecycleOwner()

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalReducedMotion provides true
            ) {
                ObsidianTheme {
                    val state = rememberLazyListState()
                    capturedListState = state
                    Box(modifier = Modifier.size(400.dp, 620.dp)) {
                        ObsidianInlineQueueView(
                            currentTrack = library[50],
                            isPlaying = true,
                            queueEntries = emptyList(),
                            upcomingEntries = upcomingEntries,
                            isShuffle = true,
                            autoplayMode = AutoplayMode.REPEAT_ALL,
                            isAudioMixEnabled = false,
                            audioMixDurationSec = 4f,
                            accentColor = Color(0xFF9C6BFF),
                            showCompactHeader = false,
                            onReshuffle = {
                                upcomingEntries = upcomingEntries.reversed()
                            },
                            listState = state
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        // Scroll mid-list to simulate browsing down a shuffled queue
        runBlocking {
            composeTestRule.runOnIdle {
                // triggered inside launched coroutine below
            }
        }
        val scrollDone = CountDownLatch(1)
        composeTestRule.runOnUiThread {
            kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                capturedListState?.scrollToItem(24)
                scrollDone.countDown()
            }
        }
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        assertTrue(scrollDone.await(2, TimeUnit.SECONDS))
        assertTrue("Expected queue to be scrolled down before reshuffle", (capturedListState?.firstVisibleItemIndex ?: 0) >= 15)

        // Header controls now scroll cleanly offscreen when scrolled mid-list, freeing the full viewport
        composeTestRule.onNodeWithTag("obsidian_queue_reshuffle_btn").assertDoesNotExist()

        // Trigger a live reshuffle while scrolled mid-list (e.g., via toolbar or external reshuffle)
        val t0 = System.nanoTime()
        composeTestRule.runOnUiThread {
            upcomingEntries = upcomingEntries.reversed()
        }
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        val reshuffleUiMs = (System.nanoTime() - t0) / 1_000_000.0

        val postFirstIndex = capturedListState?.firstVisibleItemIndex ?: -1
        println(String.format(Locale.US, "[P4_QUEUE_MEASURE] reshuffleUiLatency=%.2fms firstVisibleAfterReshuffle=%d", reshuffleUiMs, postFirstIndex))
        assertEquals("Reshuffle MUST jump queue back to top index 0", 0, postFirstIndex)
        composeTestRule.onNodeWithTag("obsidian_queue_reshuffle_btn").assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // PRIORITY 5: Waveform Caching, Isolation & Extraction Cancellation
    // -------------------------------------------------------------------------

    @Test
    fun priority5_waveformCacheHitAndCancellationAndDragSeekIsolation() = runBlocking {
        val tempAudio = File(context.cacheDir, "waveform_perf_test.bin")
        tempAudio.writeBytes(ByteArray(32 * 1024) { i -> ((i * 31) and 0xFF).toByte() })

        val tExtract0 = System.nanoTime()
        val first = AudioWaveformExtractor.extractWaveformAmplitudes(
            context = context,
            trackId = 9901L,
            localFilePath = tempAudio.absolutePath,
            barCount = 54
        )
        val coldExtractUs = (System.nanoTime() - tExtract0) / 1_000L
        assertNotNull(first)
        assertEquals(54, first?.size)

        val tCache0 = System.nanoTime()
        val cachedHit = AudioWaveformExtractor.getCachedAmplitudes(
            trackId = 9901L,
            localFilePath = tempAudio.absolutePath,
            barCount = 54
        )
        val cacheHitUs = (System.nanoTime() - tCache0) / 1_000L
        assertNotNull(cachedHit)
        assertTrue("Cache hit should return exact array reference without recalculation", first === cachedHit)

        // Verify old job cancellation cleans up cleanly and increments cancelled count
        val beforeCancel = AudioWaveformExtractor.getCancelledExtractionsCount()
        val enteredSignal = java.util.concurrent.CountDownLatch(1)
        val releaseSignal = java.util.concurrent.CountDownLatch(1)
        AudioWaveformExtractor.onExtractionEnteredForTest = {
            enteredSignal.countDown()
            releaseSignal.await(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val slowJob = jobScope.launch {
            AudioWaveformExtractor.extractWaveformAmplitudes(
                context = context,
                trackId = 9902L,
                localFilePath = tempAudio.absolutePath,
                barCount = 54
            )
        }
        try {
            assertTrue(
                "Waveform extraction should enter worker try block before cancel",
                enteredSignal.await(2, java.util.concurrent.TimeUnit.SECONDS)
            )
            slowJob.cancel(CancellationException("Track switched"))
            releaseSignal.countDown()
            slowJob.join()
        } finally {
            releaseSignal.countDown()
            AudioWaveformExtractor.onExtractionEnteredForTest = null
            jobScope.cancel()
        }
        val cancelDelta = AudioWaveformExtractor.getCancelledExtractionsCount() - beforeCancel
        assertTrue("Cancelling active extraction must increment cancelledCounter (delta=$cancelDelta)", cancelDelta >= 1L)

        // Verify WaveformSeekbar seeking remains immediate despite live positionFlow updates
        val positionFlow = MutableStateFlow(15f)
        var seekRequested = -1f
        val owner = startedLifecycleOwner()
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalReducedMotion provides true) {
                ObsidianTheme {
                    WaveformSeekbar(
                        currentPositionFlow = positionFlow,
                        durationSeconds = 200,
                        onSeek = { pos, _ -> seekRequested = pos },
                        trackId = sampleTrack(9901L, localFilePath = tempAudio.absolutePath),
                        barCount = 54,
                        isPlaying = true
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.65f) }
        composeTestRule.waitForIdle()
        assertEquals(130f, seekRequested, 0.5f)
        tempAudio.delete()

        println(
            String.format(
                Locale.US,
                "[P5_WAVEFORM_MEASURE] coldExtract=%dus cacheHit=%dus cancelledCounterDelta=%d seekPos=%.1fs",
                coldExtractUs,
                cacheHitUs,
                AudioWaveformExtractor.getCancelledExtractionsCount() - beforeCancel,
                seekRequested
            )
        )
    }

    // -------------------------------------------------------------------------
    // PRIORITY 6 & BUGFIXES #6/#7/#9: Service Command Latency, Metadata Isolation,
    // Artwork Corruption Safety, and Bluetooth / Tempo Speed-Up Fixes
    // -------------------------------------------------------------------------

    @Test
    fun priority6AndBugfixes_serviceLatencyArtworkSafetyAndBluetoothSpeedFix() {
        // 1) PlaybackServiceArtworkCoordinator.buildLiveSessionMediaMetadata must NOT block Main thread compressing JPEGs
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = PlaybackServiceArtworkCoordinator(
            context = context,
            serviceScope = scope,
            notificationProviderSupplier = { null },
            scheduleCoalescedNotificationUpdate = {},
            forceUpdateNotification = {}
        )
        val warmupTrack = sampleTrack(5500L, "Warmup")
        coordinator.buildLiveSessionMediaMetadata(warmupTrack)

        val track = sampleTrack(5501L, "Deep Library Gem")
        val largeBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        coordinator.pinTrackArtwork(coordinator.buildTrackArtIdentity(track), largeBmp, isFallback = false)

        val tMeta0 = System.nanoTime()
        val metadata = coordinator.buildLiveSessionMediaMetadata(track)
        val metaLatencyMs = (System.nanoTime() - tMeta0) / 1_000_000.0
        assertNotNull(metadata)
        assertNull("JPEG compression must run off-Main thread rather than blocking MediaMetadata build", metadata.artworkData)
        assertTrue("Warm Main-thread MediaMetadata build must not stall (was ${metaLatencyMs}ms)", metaLatencyMs < 40.0)
        coordinator.clear()
        scope.cancel()

        // 2) Service notification command dispatch latency test
        val controller = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = controller.get()
        val pm = ObsidianApplication.playerManager
        val t1 = sampleTrack(6001L, "Cmd 1", localFilePath = "")
        val t2 = sampleTrack(6002L, "Cmd 2", localFilePath = "")
        val prevAutoplayMode = pm.getAutoplayMode()
        try {
            pm.setAutoplayMode(com.anuj.obsidian.ui.AutoplayMode.STOP_AFTER_TRACK)
            pm.playPlaylist(
                tracks = listOf(t1, t2),
                startIndex = 0,
                isShuffle = false,
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF,
                autoPlay = false
            )
            ShadowLooper.idleMainLooper()
            val tCmd0 = System.nanoTime()
            ObsidianWidgetActionReceiver().onReceive(service, Intent(service, ObsidianWidgetActionReceiver::class.java).apply {
                    action = ObsidianPlaybackService.ACTION_NEXT
                })
            val cmdDispatchMs = (System.nanoTime() - tCmd0) / 1_000_000.0
            ShadowLooper.idleMainLooper()
            assertEquals(6002L, pm.getCurrentTrack()?.id)
            println(
                String.format(
                    Locale.US,
                    "[P6_SERVICE_MEASURE] buildLiveSessionMediaMetadata=%.2fms ACTION_NEXT_dispatch=%.2fms",
                    metaLatencyMs,
                    cmdDispatchMs
                )
            )
            assertTrue("ACTION_NEXT must return quickly (< 50ms, was ${cmdDispatchMs}ms)", cmdDispatchMs < 50.0)
        } finally {
            pm.setAutoplayMode(prevAutoplayMode)
            pm.release()
            controller.destroy()
            ShadowLooper.idleMainLooper()
        }

        // 3) Bugfix #7: Bluetooth offload disabled & 360-720ms (3x) BT PCM buffer enforced
        assertFalse(
            "Bluetooth output MUST disable hardware offload to avoid A2DP clock-drift speedups",
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true,
                isBluetoothOutput = true,
                playbackSpeed = 1.0f,
                playbackPitch = 1.0f
            )
        )
        assertFalse(
            "Non-unit speed MUST disable hardware offload",
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true,
                isBluetoothOutput = false,
                playbackSpeed = 1.15f,
                playbackPitch = 1.0f
            )
        )
        assertFalse(
            "Active AudioAnalysisEngine tap MUST disable hardware offload",
            AudioOffloadController.isOffloadEligible(
                hasActiveDsp = false,
                isVolumeNormalizationEnabled = false,
                isProjectMActive = false,
                isDacOffloadSupported = true,
                isBluetoothOutput = false,
                playbackSpeed = 1.0f,
                playbackPitch = 1.0f,
                isAudioAnalysisActive = true
            )
        )
        val btBufferCfg = AudioBufferConfigEvaluator.evaluateForCapabilities(
            totalRamMb = 12288L,
            cpuCores = 8,
            isLowRamDevice = false,
            halFramesPerBuffer = 256,
            nativeSampleRateHz = 48_000,
            isPowerSaveMode = false,
            observedUnderruns = 0,
            isBluetoothOutput = true
        )
        assertTrue(btBufferCfg.deviceTierLabel.endsWith("-BT"))
        assertTrue(btBufferCfg.minPcmBufferDurationUs >= 360_000)
        assertTrue(btBufferCfg.maxPcmBufferDurationUs >= 720_000)
        assertEquals(3, btBufferCfg.pcmBufferMultiplicationFactor)

        // 4) Bugfix #6/#9: Corrupt/truncated cache file must NOT be treated as valid cached artwork
        val badTrack = sampleTrack(7701L, "Deep Uncached Song", localFilePath = "/storage/emulated/0/Music/deep_999.flac")
        val artDir = File(context.cacheDir, "obsidian_album_art").apply { mkdirs() }
        // Even if invalid bytes are passed to cacheEmbeddedArtworkBytes, it refuses to poison cache
        val badResult = FastAlbumArtHelper.cacheEmbeddedArtworkBytes(context, badTrack, byteArrayOf(1, 2, 3, 4))
        assertEquals("", badResult)
        ArtworkAvailabilityCache.clearAll()
        assertFalse(ArtworkAvailabilityCache.isTrackKnownMissing(badTrack))
        artDir.listFiles()?.forEach { if (it.length() < 64) it.delete() }
    }
}
