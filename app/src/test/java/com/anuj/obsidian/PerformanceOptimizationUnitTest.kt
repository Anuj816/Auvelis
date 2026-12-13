package com.anuj.obsidian

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.ui.visualizer.MilkdropGpuRenderer
import com.anuj.obsidian.ui.visualizer.VisualizerScratchPad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PerformanceOptimizationUnitTest {

    @Test
    fun `classifyHardwareTier accurately separates potato, low, balanced, and high hardware`() {
        // Power save forces POTATO even on flagship specs
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 8,
                isPowerSaveMode = true
            )
        )
        // Android Go / low-RAM or <=128MB heap or <=2 cores => POTATO
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = true,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 128,
                cpuCores = 4,
                isPowerSaveMode = false
            )
        )
        assertEquals(
            DevicePerformanceTier.POTATO,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 2,
                isPowerSaveMode = false
            )
        )

        // <=192MB heap or <=4 cores => LOW
        assertEquals(
            DevicePerformanceTier.LOW,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 192,
                cpuCores = 6,
                isPowerSaveMode = false
            )
        )
        assertEquals(
            DevicePerformanceTier.LOW,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 4,
                isPowerSaveMode = false
            )
        )

        // Midrange => BALANCED
        assertEquals(
            DevicePerformanceTier.BALANCED,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 256,
                cpuCores = 8,
                isPowerSaveMode = false
            )
        )

        // >=384MB heap and >=8 cores => HIGH
        assertEquals(
            DevicePerformanceTier.HIGH,
            DevicePerformanceManager.classifyHardwareTier(
                isLowRamDevice = false,
                memoryClassMb = 512,
                cpuCores = 8,
                isPowerSaveMode = false
            )
        )
    }

    @Test
    fun `resolveRenderBudget enforces safe FPS, mesh, blur, and scroll throttling across tiers`() {
        val potatoBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.POTATO,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 120,
            isScrolling = false
        )
        assertEquals("potato", potatoBudget.effectivePerformanceMode)
        assertEquals(24, potatoBudget.targetFps)
        assertFalse(potatoBudget.enableBlurPasses)
        assertEquals(2, potatoBudget.perVertexStep)
        assertTrue(potatoBudget.glMaxEdgePx <= 360f)
        assertTrue(potatoBudget.waveMaxPoints <= 128)
        assertTrue(potatoBudget.detailScale <= 0.35f)
        assertTrue(potatoBudget.analysisDelayMs >= 40L)
        assertTrue(potatoBudget.isReducedMotion)
        assertTrue(potatoBudget.allowRgb565)
        assertFalse(potatoBudget.enableShadowElevation)
        assertTrue(potatoBudget.coilMaxBitmapPx <= 384)

        val explicitPotatoOnHigh = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "potato",
            requestedFpsLimit = 60,
            isScrolling = false
        )
        assertEquals("potato", explicitPotatoOnHigh.effectivePerformanceMode)
        assertEquals(24, explicitPotatoOnHigh.targetFps)
        assertFalse(explicitPotatoOnHigh.enableBlurPasses)
        assertEquals(2, explicitPotatoOnHigh.perVertexStep)
        assertTrue(explicitPotatoOnHigh.isReducedMotion)
        assertFalse(explicitPotatoOnHigh.enableShadowElevation)

        val highBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60,
            isScrolling = false
        )
        assertEquals("smooth_60", highBudget.effectivePerformanceMode)
        assertEquals(60, highBudget.targetFps)
        assertTrue(highBudget.enableBlurPasses)
        assertEquals(1, highBudget.perVertexStep)
        assertEquals(1.0f, highBudget.detailScale, 0.001f)
        assertFalse(highBudget.isReducedMotion)
        assertFalse(highBudget.allowRgb565)
        assertTrue(highBudget.enableShadowElevation)
        assertTrue(highBudget.coilMaxBitmapPx >= 960)

        val scrollingHighBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60,
            isScrolling = true
        )
        assertTrue(scrollingHighBudget.targetFps <= 30)
        assertFalse(scrollingHighBudget.enableBlurPasses)
        assertTrue(scrollingHighBudget.detailScale <= 0.45f)

        val disabledBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "disabled",
            requestedFpsLimit = 60,
            isScrolling = false
        )
        assertEquals("disabled", disabledBudget.effectivePerformanceMode)
        assertEquals(0f, disabledBudget.detailScale, 0.001f)
        assertFalse(disabledBudget.enableBlurPasses)
    }

    @Test
    fun `VisualizerScratchPad caches quantized strokes, path effects, and gradients accurately`() {
        val pad = VisualizerScratchPad()

        // Stroke cache deduplicates identical/quantized parameters
        val s1 = pad.getStroke(4.02f, StrokeCap.Round, StrokeJoin.Round, cornerRadius = 8f)
        val s2 = pad.getStroke(4.04f, StrokeCap.Round, StrokeJoin.Round, cornerRadius = 8f)
        val sDifferent = pad.getStroke(9.0f, StrokeCap.Butt, StrokeJoin.Miter, cornerRadius = 0f)
        assertSame(s1, s2)
        assertNotSame(s1, sDifferent)

        // CornerPathEffect cache
        val p1 = pad.getCornerPathEffect(12.1f)
        val p2 = pad.getCornerPathEffect(12.2f)
        assertSame(p1, p2)

        // RadialGradient cache hits on same center/radius and separates distinct centers
        val r1 = pad.getRadialGradient(Color.Cyan, Color.Transparent, Offset(100f, 200f), 160f)
        val r2 = pad.getRadialGradient(Color.Cyan, Color.Transparent, Offset(102f, 201f), 161f)
        val rMovedCenter = pad.getRadialGradient(Color.Cyan, Color.Transparent, Offset(400f, 600f), 160f)
        assertSame(r1, r2)
        assertNotSame(r1, rMovedCenter)

        // Vertical / Linear / Sweep gradient caches hit on repeated coordinates
        val v1 = pad.getVerticalGradient(Color.Magenta, Color.Black, 10f, 300f)
        val v2 = pad.getVerticalGradient(Color.Magenta, Color.Black, 11f, 301f)
        assertSame(v1, v2)

        val l1 = pad.getLinearGradient(Color.Red, Color.Blue, Offset(0f, 0f), Offset(200f, 200f))
        val l2 = pad.getLinearGradient(Color.Red, Color.Blue, Offset(2f, 2f), Offset(201f, 201f))
        assertSame(l1, l2)

        val sw1 = pad.getSweepGradient4(Color.Red, Color.Green, Color.Blue, Color.Yellow, Offset(250f, 250f))
        val sw2 = pad.getSweepGradient4(Color.Red, Color.Green, Color.Blue, Color.Yellow, Offset(251f, 252f))
        assertSame(sw1, sw2)
    }

    @Test
    fun `MilkdropGpuRenderer applyRenderBudget enforces hardware caps`() {
        val renderer = MilkdropGpuRenderer(meshGridX = 24, meshGridY = 18)
        val potatoBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.POTATO,
            requestedPerformanceMode = "potato",
            requestedFpsLimit = 24
        )
        renderer.applyRenderBudget(potatoBudget)
        assertFalse(renderer.enableBlurPasses)
        assertEquals(2, renderer.perVertexStep)
        assertEquals(potatoBudget.waveMaxPoints, renderer.waveMaxPointsCap)
        assertEquals(potatoBudget.maxShapeSides, renderer.maxShapeSidesCap)

        val highBudget = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60
        )
        renderer.applyRenderBudget(highBudget)
        assertTrue(renderer.enableBlurPasses)
        assertEquals(1, renderer.perVertexStep)
        assertEquals(highBudget.waveMaxPoints, renderer.waveMaxPointsCap)
    }

    @Test
    fun `ObsidianDjDeckEngine liveTelemetry tracks seek, scratch, cue, and release cleanly`() {
        ObsidianDjDeckEngine.release()
        try {
            val sampleTrack = DownloadedTrack(
                id = 999L,
                title = "Optimization Test Track",
                artist = "Test Artist",
                album = "Test Album",
                durationSeconds = 200,
                localFilePath = ""
            )
            ObsidianDjDeckEngine.loadTrackToDeck("DECK_A", sampleTrack, autoPlay = false)
            assertEquals(0L, ObsidianDjDeckEngine.liveTelemetry.value.deckAPosMs)
            assertEquals(0f, ObsidianDjDeckEngine.liveTelemetry.value.deckAVu, 0.001f)

            ObsidianDjDeckEngine.seekToFraction("DECK_A", 0.5f)
            assertEquals(100_000L, ObsidianDjDeckEngine.liveTelemetry.value.deckAPosMs)
            assertEquals(100_000L, ObsidianDjDeckEngine.mixerState.value.deckA.currentPositionMs)

            ObsidianDjDeckEngine.scratchDeck("DECK_A", 5_000L)
            assertEquals(105_000L, ObsidianDjDeckEngine.liveTelemetry.value.deckAPosMs)

            ObsidianDjDeckEngine.cueDeck("DECK_A")
            assertEquals(0L, ObsidianDjDeckEngine.liveTelemetry.value.deckAPosMs)
            assertEquals(0f, ObsidianDjDeckEngine.liveTelemetry.value.deckAVu, 0.001f)
        } finally {
            ObsidianDjDeckEngine.release()
            assertEquals(0L, ObsidianDjDeckEngine.liveTelemetry.value.deckAPosMs)
        }
    }

    @Test
    fun `runtime frame health auto-throttles on jank and degrades render budget smoothly`() {
        DevicePerformanceManager.resetRuntimeThrottle()
        // Sustained jank triggers step-up; severe jank jumps directly to level 2
        val (lvlAfterSpike, _) = DevicePerformanceManager.evaluateFrameHealth(avgFrameMs = 31f, jankRatio = 0.42f, currentLevel = 0)
        assertEquals(1, lvlAfterSpike)

        val (lvlSevere, _) = DevicePerformanceManager.evaluateFrameHealth(avgFrameMs = 40f, jankRatio = 0.65f, currentLevel = 0)
        assertEquals(2, lvlSevere)

        // Healthy frames stay throttled until 3 consecutive clean windows pass (hysteresis)
        DevicePerformanceManager.reportFrameWindow(avgFrameMs = 38f, jankRatio = 0.6f)
        val (stayLvl, streak1) = DevicePerformanceManager.evaluateFrameHealth(avgFrameMs = 15f, jankRatio = 0.02f, currentLevel = 2)
        assertEquals(2, stayLvl)
        assertEquals(1, streak1)

        // Degraded HIGH-tier budget at throttle level 2 clamps FPS, blur, and bitmap caps
        val throttledHigh = DevicePerformanceManager.resolveRenderBudget(
            tier = DevicePerformanceTier.HIGH,
            requestedPerformanceMode = "smooth_60",
            requestedFpsLimit = 60,
            isScrolling = false,
            runtimeThrottleLevel = 2
        )
        assertEquals(24, throttledHigh.targetFps)
        assertFalse(throttledHigh.enableBlurPasses)
        assertTrue(throttledHigh.isReducedMotion)
        assertFalse(throttledHigh.enableShadowElevation)
        assertTrue(throttledHigh.coilMaxBitmapPx <= 384)
        DevicePerformanceManager.resetRuntimeThrottle()
    }
}
