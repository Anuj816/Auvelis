@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.ComponentCallbacks2
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.ui.components.LyricsSheet
import com.anuj.obsidian.ui.components.LyricsSheetRecompositionProbes
import com.anuj.obsidian.ui.components.MiniPlayerSeekbar
import com.anuj.obsidian.ui.components.MiniPlayerSeekbarRecompositionProbes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.AudioWaveformExtractor
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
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
@Config(sdk = [34], qualifiers = "w412dp-h915dp")
class PotatoDeviceAndModularizationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @After
    fun tearDown() {
        MiniPlayerSeekbarRecompositionProbes.enabled = false
        MiniPlayerSeekbarRecompositionProbes.reset()
        LyricsSheetRecompositionProbes.enabled = false
        LyricsSheetRecompositionProbes.reset()
        DevicePerformanceManager.setFullPlayerOpaque(false)
        DevicePerformanceManager.resetRuntimeThrottle()
    }

    @Test
    fun classifyHardwareTier_respectsPhysicalRamLowRamHeapCoresAndPowerSave() {
        // 2 GB / 3 GB budget phones classify as POTATO even without Android Go isLowRamDevice
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 2048L
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 3072L
            )
        )
        // Android Go, small heap, dual-core, and Power Saver all classify as POTATO
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = true,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 8192L
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 128,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 8192L
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 2,
                isPowerSaveMode = false,
                totalRamMb = 8192L
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 8,
                isPowerSaveMode = true,
                totalRamMb = 12288L
            )
        )
        // 4 GB entry devices classify as LOW
        assertEquals(
            DevicePerformanceTier.LOW,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 4096L
            )
        )
        // 8 GB octa-core flagship with >= 384 MB heap classifies as HIGH
        assertEquals(
            DevicePerformanceTier.HIGH,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 8,
                isPowerSaveMode = false,
                totalRamMb = 8192L
            )
        )
    }

    @Test
    fun potatoRenderBudget_appliesStrictMemoryGpuAndDecodeCeilings() {
        val potatoBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.POTATO,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60,
            isScrolling = false,
            runtimeThrottleLevel = 0
        )
        assertEquals(384, potatoBudget.coilMaxBitmapPx)
        assertEquals(160, potatoBudget.coilThumbBitmapPx)
        assertEquals(36, potatoBudget.waveformBarCount)
        assertEquals(1, potatoBudget.maxConcurrentCoilDecodes)
        assertTrue(potatoBudget.allowRgb565)
        assertTrue(potatoBudget.isReducedMotion)
        assertFalse(potatoBudget.enableShadowElevation)
        assertFalse(potatoBudget.enableBlurPasses)

        val highBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60,
            isScrolling = false,
            runtimeThrottleLevel = 0
        )
        assertEquals(960, highBudget.coilMaxBitmapPx)
        assertEquals(240, highBudget.coilThumbBitmapPx)
        assertEquals(54, highBudget.waveformBarCount)
        assertEquals(3, highBudget.maxConcurrentCoilDecodes)
        assertTrue(highBudget.enableShadowElevation)
    }

    @Suppress("DEPRECATION")
    @Test
    fun memoryPressure_escalatesThrottleAndApplicationTrimMemorySucceeds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        DevicePerformanceManager.initialize(context)
        DevicePerformanceManager.resetRuntimeThrottle()
        assertEquals(0, DevicePerformanceManager.runtimeThrottleLevel)

        // Running low escalates to level 1
        DevicePerformanceManager.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(1, DevicePerformanceManager.runtimeThrottleLevel)
        assertTrue(DevicePerformanceManager.currentBudget.coilMaxBitmapPx <= 512)
        assertFalse(DevicePerformanceManager.currentBudget.enableShadowElevation)

        // Running critical escalates to level 2 (severe throttle)
        DevicePerformanceManager.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(2, DevicePerformanceManager.runtimeThrottleLevel)
        val severeBudget = DevicePerformanceManager.currentBudget
        assertEquals(384, severeBudget.coilMaxBitmapPx)
        assertEquals(160, severeBudget.coilThumbBitmapPx)
        assertEquals(36, severeBudget.waveformBarCount)
        assertEquals(1, severeBudget.maxConcurrentCoilDecodes)
        assertTrue(severeBudget.targetFps in 1..24)

        // Verify cache trimming hooks execute safely
        AudioWaveformExtractor.generateSeedAmplitudes("trim_test_track", 36)
        SyncedLyricsParser.parse("[00:01.00]Hello\n[00:04.00]World")
        AudioWaveformExtractor.trimMemoryCache(evictAll = false)
        AudioWaveformExtractor.trimMemoryCache(evictAll = true)
        SyncedLyricsParser.trimMemoryCache(evictAll = false)
        SyncedLyricsParser.trimMemoryCache(evictAll = true)

        val app = context.applicationContext as? ObsidianApplication
        app?.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        app?.onLowMemory()
    }

    @Test
    fun fastAlbumArtHelper_adaptsRemoteUrlResolutionToMemoryBudget() {
        val appleUrl = "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/aa/bb/100x100bb.jpg"
        val tidalUrl = "https://resources.tidal.com/images/abcd/320x320.jpg"
        val deezerUrl = "https://e-cdns-images.dzcdn.net/images/cover/abc/250x250-000000-80-0-0.jpg"

        // Severe throttle forces coilMaxBitmapPx = 384 (<= 512) -> compact hero URLs
        DevicePerformanceManager.onMemoryPressure(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertTrue(
            "Apple artwork should cap at 600x600bb on tight memory budget",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(appleUrl).contains("/600x600bb.jpg")
        )
        assertTrue(
            "Tidal artwork should cap at 640x640 on tight memory budget",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(tidalUrl).contains("/640x640.jpg")
        )
        assertTrue(
            "Deezer artwork should cap at 500x500 on tight memory budget",
            FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(deezerUrl).contains("/500x500-")
        )
    }

    @Test
    fun musicApiService_modularizedMatchScoringDelegatesPreserveBehavior() {
        assertEquals("singer_theweeknd", MusicApiService.generateSingerFingerprint("The Weeknd feat. Daft Punk"))
        assertEquals("art_unknown", MusicApiService.generateSingerFingerprint("Various Artists"))

        val exactScore = MusicApiService.calculateTrackTitleMatchScore(
            reqTitle = "Blinding Lights (Remastered 2020)",
            candTitle = "Blinding Lights"
        )
        assertEquals(1.0, exactScore, 0.001)

        val mismatchScore = MusicApiService.calculateTrackTitleMatchScore(
            reqTitle = "Blinding Lights",
            candTitle = "Bohemian Rhapsody"
        )
        assertTrue("Unrelated track titles should score low ($mismatchScore)", mismatchScore < 0.4)

        val artistMatch = MusicApiService.matchArtistsWithSingerId(
            reqArtist = "Arijit Singh",
            reqArtistId = "singer_arijitsingh",
            candArtist = "Arijit Singh, Pritam",
            candArtistId = ""
        )
        assertTrue("Primary artist match should score high ($artistMatch)", artistMatch >= 0.85)
    }

    @Test
    fun miniPlayerSeekbar_zeroRecompositionsAcrossPlaybackTicksAndPausesWhenFullPlayerOpaque() {
        val posFlow = MutableStateFlow(5f)
        MiniPlayerSeekbarRecompositionProbes.reset()
        MiniPlayerSeekbarRecompositionProbes.enabled = true

        composeTestRule.setContent {
            ObsidianTheme {
                MiniPlayerSeekbar(
                    trackId = 101L,
                    safeDuration = 240,
                    isPlaying = true,
                    playbackSpeed = 1.0f,
                    currentPositionFlow = posFlow,
                    primaryColor = Color.White,
                    trackColor = Color.Gray,
                    onSeek = { _, _ -> }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mini_player_seekbar").assertIsDisplayed()

        val baselineRecompositions = MiniPlayerSeekbarRecompositionProbes.seekbarBodyCount.get()
        assertTrue("Baseline composition should have run", baselineRecompositions >= 1)

        // Emit 30 live playback ticks (both visible and while opaque FullPlayer covers it)
        for (i in 1..15) {
            posFlow.value = 5f + i * 0.5f
            composeTestRule.mainClock.advanceTimeBy(120L)
        }
        DevicePerformanceManager.setFullPlayerOpaque(true)
        for (i in 16..30) {
            posFlow.value = 5f + i * 0.5f
            composeTestRule.mainClock.advanceTimeBy(120L)
        }
        DevicePerformanceManager.setFullPlayerOpaque(false)
        composeTestRule.waitForIdle()

        assertEquals(
            "MiniPlayerSeekbar must have 0 recompositions during live playback ticks",
            baselineRecompositions,
            MiniPlayerSeekbarRecompositionProbes.seekbarBodyCount.get()
        )
    }

    @Test
    fun lyricsSheet_zeroRootAndHeaderRecompositionsAcrossPlaybackTicks() {
        val posFlow = MutableStateFlow(0f)
        val track = DownloadedTrack(
            id = 202L,
            title = "Echoes of Obsidian",
            artist = "Test Artist",
            album = "Modular Sessions",
            durationSeconds = 180,
            format = "FLAC",
            lyrics = "[00:00.00]Line one opening\n[00:04.00]Line two rising\n[00:08.00]Line three chorus"
        )
        LyricsSheetRecompositionProbes.reset()
        LyricsSheetRecompositionProbes.enabled = true

        composeTestRule.setContent {
            ObsidianTheme {
                LyricsSheet(
                    track = track,
                    currentPositionFlow = posFlow,
                    isPlaying = true,
                    playbackSpeed = 1.0f,
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Echoes of Obsidian").assertIsDisplayed()

        val baselineRoot = LyricsSheetRecompositionProbes.sheetRootCount.get()
        val baselineHeader = LyricsSheetRecompositionProbes.headerCount.get()
        assertTrue("LyricsSheet root should have composed", baselineRoot >= 1)
        assertTrue("LyricsSheet header should have composed", baselineHeader >= 1)

        // Advance playback across multiple lyric lines
        for (tick in 1..20) {
            posFlow.value = tick * 0.6f
            composeTestRule.mainClock.advanceTimeBy(120L)
        }
        composeTestRule.waitForIdle()

        assertEquals(
            "LyricsSheet root must not recompose during playback ticks",
            baselineRoot,
            LyricsSheetRecompositionProbes.sheetRootCount.get()
        )
        assertEquals(
            "LyricsSheet header must not recompose during playback ticks",
            baselineHeader,
            LyricsSheetRecompositionProbes.headerCount.get()
        )
    }
}
