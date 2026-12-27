package com.anuj.obsidian.ui.visualizer

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.view.Choreographer
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.min

/**
 * Hardware capability & battery-pressure classification for adaptive rendering.
 * Evaluated cleanly without blocking the UI or GL threads.
 */
enum class DevicePerformanceTier {
    POTATO,   // Low-RAM, dual-core/weak CPU, or Android Power Saver active
    LOW,      // Mid-low RAM (<= 256MB heap) or quad-core entry hardware
    BALANCED, // Standard mid-range device
    HIGH      // Modern high-RAM multi-core hardware
}

/**
 * Immutable frame, resolution, and geometry budget resolved from device hardware + user settings.
 */
@Immutable
data class VisualizerRenderBudget(
    val tier: DevicePerformanceTier,
    val effectivePerformanceMode: String,
    val targetFps: Int,          // 0 = uncapped native VSYNC, otherwise capped FPS
    val minFrameNanos: Long,     // 0L = uncapped
    val frameDelayMs: Long,      // Cooperative Compose loop delay
    val glMaxEdgePx: Float,      // Internal FBO/SurfaceView long-edge cap in pixels
    val enableBlurPasses: Boolean,
    val detailScale: Float,      // 0f..1f geometry/particle multiplier
    val meshCols: Int,           // Warp mesh X resolution
    val meshRows: Int,           // Warp mesh Y resolution
    val perVertexStep: Int,      // 1 = full per-vertex AST, 2 = 4x faster checkerboard interpolation
    val waveMaxPoints: Int,      // Cap for custom waves sample points
    val maxShapeSides: Int,      // Cap for polygon sides
    val analysisDelayMs: Long,   // FFT analyzer loop interval
    val djTelemetryIntervalMs: Long, // DJ Studio live VU/position polling interval
    val isReducedMotion: Boolean = false,
    val isListScrolling: Boolean = false,
    val coilMaxBitmapPx: Int = 768,
    val coilThumbBitmapPx: Int = 240,
    val allowRgb565: Boolean = false,
    val enableShadowElevation: Boolean = true,
    val waveformBarCount: Int = 54,
    val maxConcurrentCoilDecodes: Int = 2
)

object DevicePerformanceManager {
    @Volatile
    private var cachedTier: DevicePerformanceTier? = null

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var lastPowerCheckMs: Long = 0L

    @Volatile
    private var lastPowerSaveActive: Boolean = false

    @Volatile
    var isAppForeground: Boolean = true
        private set

    @Volatile
    var isScreenInteractive: Boolean = true
        private set

    @Volatile
    var runtimeThrottleLevel: Int = 0
        private set

    @Volatile
    private var lastRequestedMode: String = "smooth_60"

    @Volatile
    private var lastRequestedFps: Int = 60

    @Volatile
    private var lastMasterEnabled: Boolean = true

    private var consecutiveHealthyWindows: Int = 0

    @Volatile
    var currentBudget: VisualizerRenderBudget = resolveRenderBudget(
        tier = DevicePerformanceTier.BALANCED,
        requestedPerformanceMode = "smooth_60",
        requestedFpsLimit = 60,
        isScrolling = false
    )
        private set

    private val _budgetFlow = MutableStateFlow(currentBudget)
    val budgetFlow: StateFlow<VisualizerRenderBudget> = _budgetFlow.asStateFlow()

    @Volatile
    private var lastDetectedTotalRamMb: Long = 4096L

    // Total device RAM never changes at runtime; caching avoids a binder
    // getMemoryInfo call on every tier/policy evaluation.
    @Volatile
    private var cachedTotalRamMb: Long = 0L

    fun initialize(context: Context?) {
        if (context == null) return
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        val detected = detectHardwareTierInternal(appCtx)
        cachedTier = detected
        // Publish hardware-aligned budget immediately on cold start so early Coil requests,
        // palette extraction, and initial Compose frames respect POTATO/LOW hardware caps
        // before user settings finish loading.
        val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
        val resolved = resolveRenderBudget(
            tier = detected,
            requestedPerformanceMode = effectiveReqMode,
            requestedFpsLimit = lastRequestedFps,
            isScrolling = isListScrolling,
            runtimeThrottleLevel = runtimeThrottleLevel
        )
        currentBudget = resolved
        _budgetFlow.value = resolved
    }

    fun getDeviceTier(context: Context? = null): DevicePerformanceTier {
        if (context != null && appContextRef == null) {
            initialize(context)
        }
        val baseTier = cachedTier ?: appContextRef?.let {
            detectHardwareTierInternal(it).also { detected -> cachedTier = detected }
        } ?: classifyHardwareTier(
            isLowRamDevice = false,
            memoryClassMb = 256,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            isPowerSaveMode = false,
            totalRamMb = lastDetectedTotalRamMb
        )

        val powerSave = isPowerSaveModeCached()
        return if (powerSave && baseTier != DevicePerformanceTier.POTATO) {
            DevicePerformanceTier.POTATO
        } else {
            baseTier
        }
    }

    fun getTotalRamMb(context: Context? = null): Long {
        if (cachedTotalRamMb > 0L) return cachedTotalRamMb
        val ctx = context?.applicationContext ?: context ?: appContextRef
        if (ctx != null) {
            val am = runCatching { ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
            val memInfo = ActivityManager.MemoryInfo()
            val totalMb = runCatching {
                am?.getMemoryInfo(memInfo)
                memInfo.totalMem / (1024L * 1024L)
            }.getOrDefault(0L)
            if (totalMb > 0L) {
                lastDetectedTotalRamMb = totalMb
                cachedTotalRamMb = totalMb
                return totalMb
            }
        }
        return lastDetectedTotalRamMb
    }

    private fun isPowerSaveModeCached(): Boolean {
        val ctx = appContextRef ?: return false
        val now = System.currentTimeMillis()
        if (now - lastPowerCheckMs < 2000L) {
            return lastPowerSaveActive
        }
        lastPowerCheckMs = now
        val pm = runCatching { ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val active = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)
        lastPowerSaveActive = active
        return active
    }

    private fun detectHardwareTierInternal(context: Context): DevicePerformanceTier {
        val am = runCatching { context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val memClass = runCatching { am?.memoryClass ?: 256 }.getOrDefault(256)
        val totalRamMb = getTotalRamMb(context)
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val powerSave = isPowerSaveModeCached()
        return classifyHardwareTier(
            isLowRamDevice = isLowRam,
            memoryClassMb = memClass,
            cpuCores = cpuCores,
            isPowerSaveMode = powerSave,
            totalRamMb = totalRamMb
        )
    }

    /**
     * Pure deterministic tier classifier (safe for JVM unit tests without Android services).
     * Inspects physical RAM (`totalRamMb`) in addition to `isLowRamDevice`, heap `memoryClassMb`,
     * CPU cores, and Battery Saver so 2-3 GB budget devices that do not ship Android Go still get
     * potato-safe memory and rendering ceilings.
     */
    fun classifyHardwareTier(
        isLowRamDevice: Boolean,
        memoryClassMb: Int,
        cpuCores: Int,
        isPowerSaveMode: Boolean,
        totalRamMb: Long = 0L
    ): DevicePerformanceTier {
        return when {
            isPowerSaveMode ||
                isLowRamDevice ||
                memoryClassMb <= 128 ||
                cpuCores <= 2 ||
                totalRamMb in 1L..3072L -> DevicePerformanceTier.POTATO
            memoryClassMb <= 192 ||
                cpuCores <= 4 ||
                totalRamMb in 3073L..4096L -> DevicePerformanceTier.LOW
            memoryClassMb >= 384 && cpuCores >= 8 && (totalRamMb == 0L || totalRamMb >= 6144L) -> DevicePerformanceTier.HIGH
            else -> DevicePerformanceTier.BALANCED
        }
    }

    @Volatile
    private var isListScrolling: Boolean = false

    @Volatile
    var isListScrollingActive: Boolean = false
        private set

    @Volatile
    var isSheetAnimatingActive: Boolean = false
        private set

    // Owner-keyed refcount: several lists can compose at once (e.g. Home rows); one list's
    // dispose must not clear the flag while another list is still flinging. Guarded by the
    // @Synchronized entry points below.
    private val listScrollingOwners = mutableSetOf<Any>()
    private val defaultListScrollOwner = Any()

    private val _fullPlayerOpaqueFlow = MutableStateFlow(false)
    val fullPlayerOpaqueFlow: StateFlow<Boolean> = _fullPlayerOpaqueFlow.asStateFlow()

    /**
     * Signals when the opaque Full Player sheet completely covers the background Scaffold
     * so hidden background infinite animations (e.g., Library EQ bars, Header pulse) can stop immediately.
     */
    fun setFullPlayerOpaque(opaque: Boolean) {
        if (_fullPlayerOpaqueFlow.value == opaque) return
        _fullPlayerOpaqueFlow.value = opaque
    }

    /**
     * Signals active modal/full-player sheet animation or vertical drag via lock-free volatile read
     * so GL/Canvas visualizers temporarily lower FPS/cost during sheet motion without recomposing Compose trees.
     */
    fun setSheetAnimating(animating: Boolean) {
        if (isSheetAnimatingActive == animating) return
        isSheetAnimatingActive = animating
    }

    /**
     * Updates global foreground state, clears any stuck gesture flags on backgrounding,
     * re-evaluates Battery Saver status on foreground return, and immediately scales audio FFT cadence.
     */
    @Synchronized
    fun onForegroundChanged(foreground: Boolean) {
        isAppForeground = foreground
        if (!foreground) {
            listScrollingOwners.clear()
            isListScrolling = false
            isListScrollingActive = false
            isSheetAnimatingActive = false
        } else {
            // Force fresh power-save check upon returning to foreground in case user toggled Battery Saver
            val prevPowerSave = lastPowerSaveActive
            lastPowerCheckMs = 0L
            val nextPowerSave = isPowerSaveModeCached()
            if (prevPowerSave != nextPowerSave) {
                val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
                val resolved = resolveRenderBudget(
                    tier = getDeviceTier(null),
                    requestedPerformanceMode = effectiveReqMode,
                    requestedFpsLimit = lastRequestedFps,
                    isScrolling = isListScrolling,
                    runtimeThrottleLevel = runtimeThrottleLevel
                )
                currentBudget = resolved
                _budgetFlow.value = resolved
            }
        }
        syncAudioEngineCadence()
    }

    /**
     * Immediately suspends visualizer PCM tapping and FFT loops when the display turns off
     * (even before Activity ON_STOP settles) while keeping real-time audio playback uninterrupted.
     */
    @Synchronized
    fun onScreenInteractiveChanged(interactive: Boolean) {
        if (isScreenInteractive == interactive) return
        isScreenInteractive = interactive
        if (!interactive) {
            listScrollingOwners.clear()
            isListScrolling = false
            isListScrollingActive = false
            isSheetAnimatingActive = false
        }
        syncAudioEngineCadence()
    }

    /**
     * Re-evaluates hardware render & FFT cadence immediately when Android Battery Saver toggles.
     */
    @Synchronized
    fun onPowerSaveModeChanged() {
        lastPowerCheckMs = 0L
        val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
        val resolved = resolveRenderBudget(
            tier = getDeviceTier(null),
            requestedPerformanceMode = effectiveReqMode,
            requestedFpsLimit = lastRequestedFps,
            isScrolling = isListScrolling,
            runtimeThrottleLevel = runtimeThrottleLevel
        )
        currentBudget = resolved
        _budgetFlow.value = resolved
        syncAudioEngineCadence()
    }

    /**
     * Signals active list fling/scroll state to Coil artwork decoding and GL visualizers
     * via lock-free volatile read WITHOUT emitting [_budgetFlow], eliminating simultaneous
     * Compose recomposition storms on frame 1 and end of every scroll gesture.
     */
    @Synchronized
    fun setListScrolling(scrolling: Boolean) = setListScrolling(defaultListScrollOwner, scrolling)

    /**
     * Owner-keyed variant: [owner] should be a stable per-list identity (e.g. its
     * `LazyListState`/`LazyGridState`). The effective flag stays true while any owner
     * is scrolling, so one list disposing cannot re-enable animations mid-fling of another.
     */
    @Synchronized
    fun setListScrolling(owner: Any, scrolling: Boolean) {
        val wasScrolling = listScrollingOwners.isNotEmpty()
        if (scrolling) listScrollingOwners.add(owner) else listScrollingOwners.remove(owner)
        val nowScrolling = listScrollingOwners.isNotEmpty()
        isListScrolling = nowScrolling
        isListScrollingActive = nowScrolling
        if (wasScrolling == nowScrolling) return
        val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
        val resolved = resolveRenderBudget(
            tier = getDeviceTier(null),
            requestedPerformanceMode = effectiveReqMode,
            requestedFpsLimit = lastRequestedFps,
            isScrolling = nowScrolling,
            runtimeThrottleLevel = runtimeThrottleLevel
        )
        currentBudget = resolved
        if (AudioAnalysisEngine.shouldProcessAudioPcm()) {
            syncAudioEngineCadence()
        }
    }

    /**
     * Syncs active user settings into [currentBudget] and [AudioAnalysisEngine].
     */
    @Synchronized
    fun applySettings(
        performanceMode: String,
        fpsLimit: Int,
        visualizerMasterEnabled: Boolean = true,
        context: Context? = null
    ): VisualizerRenderBudget {
        lastRequestedMode = performanceMode
        lastRequestedFps = fpsLimit
        lastMasterEnabled = visualizerMasterEnabled
        val tier = getDeviceTier(context)
        val effectiveReqMode = if (!visualizerMasterEnabled) "disabled" else performanceMode
        val resolved = resolveRenderBudget(
            tier = tier,
            requestedPerformanceMode = effectiveReqMode,
            requestedFpsLimit = fpsLimit,
            isScrolling = isListScrolling,
            runtimeThrottleLevel = runtimeThrottleLevel
        )
        currentBudget = resolved
        _budgetFlow.value = resolved
        syncAudioEngineCadence()
        return resolved
    }

    /**
     * Evaluates observed frame pacing telemetry with hysteresis and returns the next throttle level (0..2).
     * Pure and deterministic for unit testing.
     */
    fun evaluateFrameHealth(
        avgFrameMs: Float,
        jankRatio: Float,
        currentLevel: Int
    ): Pair<Int, Int> {
        val clampedCurrent = currentLevel.coerceIn(0, 2)
        val isHeavyJank = jankRatio >= 0.30f || avgFrameMs >= 26.5f
        val isSevereJank = jankRatio >= 0.55f || avgFrameMs >= 36.0f
        if (isSevereJank) {
            consecutiveHealthyWindows = 0
            return 2 to 0
        }
        if (isHeavyJank) {
            consecutiveHealthyWindows = 0
            return (clampedCurrent + 1).coerceAtMost(2) to 0
        }
        val isHealthy = jankRatio < 0.08f && avgFrameMs < 18.5f
        return if (isHealthy && clampedCurrent > 0) {
            val nextStreak = consecutiveHealthyWindows + 1
            if (nextStreak >= 3) {
                (clampedCurrent - 1).coerceAtLeast(0) to 0
            } else {
                clampedCurrent to nextStreak
            }
        } else {
            clampedCurrent to 0
        }
    }

    /**
     * Called by [RuntimeFrameWatchdog] every ~2.5s window to dynamically adapt render budgets on thermal/CPU pressure.
     */
    @Synchronized
    fun reportFrameWindow(avgFrameMs: Float, jankRatio: Float) {
        if (!isAppForeground || !lastMasterEnabled || lastRequestedMode.equals("disabled", ignoreCase = true)) {
            return
        }
        val (nextLevel, nextStreak) = evaluateFrameHealth(avgFrameMs, jankRatio, runtimeThrottleLevel)
        consecutiveHealthyWindows = nextStreak
        if (nextLevel != runtimeThrottleLevel) {
            runtimeThrottleLevel = nextLevel
            val tier = getDeviceTier(null)
            val resolved = resolveRenderBudget(
                tier = tier,
                requestedPerformanceMode = lastRequestedMode,
                requestedFpsLimit = lastRequestedFps,
                isScrolling = isListScrolling,
                runtimeThrottleLevel = nextLevel
            )
            currentBudget = resolved
            _budgetFlow.value = resolved
            syncAudioEngineCadence()
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun onMemoryPressure(level: Int) {
        val nextThrottle = when {
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= 80 -> 2
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> maxOf(runtimeThrottleLevel, 1)
            else -> runtimeThrottleLevel
        }
        if (nextThrottle != runtimeThrottleLevel) {
            consecutiveHealthyWindows = 0
            runtimeThrottleLevel = nextThrottle
            val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
            val resolved = resolveRenderBudget(
                tier = getDeviceTier(null),
                requestedPerformanceMode = effectiveReqMode,
                requestedFpsLimit = lastRequestedFps,
                isScrolling = isListScrolling,
                runtimeThrottleLevel = runtimeThrottleLevel
            )
            currentBudget = resolved
            _budgetFlow.value = resolved
            syncAudioEngineCadence()
        }
    }

    @Synchronized
    fun resetRuntimeThrottle() {
        consecutiveHealthyWindows = 0
        if (runtimeThrottleLevel != 0) {
            runtimeThrottleLevel = 0
            val effectiveReqMode = if (!lastMasterEnabled) "disabled" else lastRequestedMode
            val resolved = resolveRenderBudget(
                tier = getDeviceTier(null),
                requestedPerformanceMode = effectiveReqMode,
                requestedFpsLimit = lastRequestedFps,
                isScrolling = isListScrolling,
                runtimeThrottleLevel = 0
            )
            currentBudget = resolved
            _budgetFlow.value = resolved
            syncAudioEngineCadence()
        }
    }

    private fun syncAudioEngineCadence() {
        val budget = currentBudget
        val enabled = isAppForeground && isScreenInteractive && budget.effectivePerformanceMode != "disabled"
        AudioAnalysisEngine.updatePerformanceCadence(
            enabled = enabled,
            frameDelayMs = budget.analysisDelayMs
        )
    }

    /**
     * Pure budget resolver combining hardware [tier], user [requestedPerformanceMode],
     * user [requestedFpsLimit], scroll state, and live [runtimeThrottleLevel] (0..2).
     */
    fun resolveRenderBudget(
        tier: DevicePerformanceTier,
        requestedPerformanceMode: String,
        requestedFpsLimit: Int,
        isScrolling: Boolean = false,
        runtimeThrottleLevel: Int = 0
    ): VisualizerRenderBudget {
        val normalizedMode = requestedPerformanceMode.trim().lowercase().ifBlank { "smooth_60" }

        if (normalizedMode == "disabled") {
            return VisualizerRenderBudget(
                tier = tier,
                effectivePerformanceMode = "disabled",
                targetFps = 0,
                minFrameNanos = 0L,
                frameDelayMs = 200L,
                glMaxEdgePx = 256f,
                enableBlurPasses = false,
                detailScale = 0f,
                meshCols = 12,
                meshRows = 8,
                perVertexStep = 2,
                waveMaxPoints = 64,
                maxShapeSides = 8,
                analysisDelayMs = 200L,
                djTelemetryIntervalMs = 66L,
                isReducedMotion = true,
                isListScrolling = isScrolling,
                coilMaxBitmapPx = if (tier == DevicePerformanceTier.POTATO) 384 else 600,
                coilThumbBitmapPx = if (tier == DevicePerformanceTier.POTATO) 160 else 192,
                allowRgb565 = tier <= DevicePerformanceTier.BALANCED,
                enableShadowElevation = false,
                waveformBarCount = if (tier == DevicePerformanceTier.POTATO) 36 else 48,
                maxConcurrentCoilDecodes = if (tier == DevicePerformanceTier.POTATO) 1 else 2
            )
        }

        // User explicit ultra-economy modes take priority, while POTATO hardware enforces safe ceilings
        val resolvedMode = when {
            normalizedMode == "potato" -> "potato"
            normalizedMode == "minimalist" -> "minimalist"
            normalizedMode == "ultra_low_power" -> if (tier == DevicePerformanceTier.POTATO) "potato" else "ultra_low_power"
            normalizedMode == "low_30" -> if (tier == DevicePerformanceTier.POTATO) "potato" else "ultra_low_power"
            tier == DevicePerformanceTier.POTATO -> "potato"
            tier == DevicePerformanceTier.LOW -> "ultra_low_power"
            else -> "smooth_60"
        }

        val requestedPositiveFps = if (requestedFpsLimit > 0) requestedFpsLimit else 120

        var targetFps = when (resolvedMode) {
            "potato" -> min(requestedPositiveFps, 24)
            "minimalist" -> min(requestedPositiveFps, 30)
            "ultra_low_power" -> min(requestedPositiveFps, 30)
            else -> when {
                requestedFpsLimit <= 0 -> if (tier == DevicePerformanceTier.HIGH) 0 else 60
                tier == DevicePerformanceTier.BALANCED -> min(requestedFpsLimit, 60)
                else -> requestedFpsLimit
            }
        }

        var detailScale = when (resolvedMode) {
            "potato" -> 0.30f
            "minimalist" -> 0.25f
            "ultra_low_power" -> 0.45f
            else -> if (tier == DevicePerformanceTier.HIGH) 1.0f else 0.78f
        }

        if (isScrolling) {
            targetFps = if (targetFps == 0) 30 else min(targetFps, 30)
            detailScale = min(detailScale, 0.45f)
        }

        val minFrameNanos = if (targetFps > 0) 1_000_000_000L / targetFps else 0L
        val frameDelayMs = when {
            isScrolling -> 33L
            targetFps in 1..24 -> 42L
            targetFps in 25..35 -> 33L
            targetFps in 36..65 -> 0L // Pure VSYNC pacing via withFrameNanos
            else -> 0L
        }

        val glMaxEdgePx = when (resolvedMode) {
            "potato" -> 360f
            "minimalist" -> 420f
            "ultra_low_power" -> 440f
            else -> when {
                isScrolling -> 480f
                targetFps in 1..30 -> 540f
                tier == DevicePerformanceTier.BALANCED -> 600f
                else -> 720f
            }
        }

        val enableBlurPasses = resolvedMode == "smooth_60" &&
            !isScrolling &&
            (targetFps == 0 || targetFps >= 45) &&
            tier >= DevicePerformanceTier.BALANCED

        val (meshCols, meshRows, perVertexStep) = when (resolvedMode) {
            "potato" -> Triple(16, 12, 2)
            "minimalist" -> Triple(18, 14, 2)
            "ultra_low_power" -> Triple(22, 16, 2)
            else -> if (isScrolling || tier == DevicePerformanceTier.BALANCED) {
                Triple(28, 20, 1)
            } else {
                Triple(32, 24, 1)
            }
        }

        val waveMaxPoints = when (resolvedMode) {
            "potato" -> 128
            "minimalist" -> 128
            "ultra_low_power" -> 256
            else -> if (tier == DevicePerformanceTier.BALANCED) 512 else 1024
        }

        val maxShapeSides = when (resolvedMode) {
            "potato" -> 16
            "minimalist" -> 16
            "ultra_low_power" -> 24
            else -> if (tier == DevicePerformanceTier.BALANCED) 36 else 64
        }

        val analysisDelayMs = when (resolvedMode) {
            "potato" -> 42L
            "minimalist" -> 40L
            "ultra_low_power" -> 33L
            else -> if (targetFps in 1..30) 33L else 16L
        }

        val djTelemetryIntervalMs = when (tier) {
            DevicePerformanceTier.POTATO -> 50L
            DevicePerformanceTier.LOW -> 45L
            else -> 32L
        }

        val isEffectiveThrottled = runtimeThrottleLevel >= 1
        val isSevereThrottle = runtimeThrottleLevel >= 2

        val isReducedMotion = resolvedMode == "potato" ||
            resolvedMode == "minimalist" ||
            tier == DevicePerformanceTier.POTATO ||
            isSevereThrottle

        val throttledTargetFps = when {
            isSevereThrottle -> if (targetFps == 0) 24 else min(targetFps, 24)
            isEffectiveThrottled -> if (targetFps == 0) 30 else min(targetFps, 30)
            else -> targetFps
        }
        val finalMinFrameNanos = if (throttledTargetFps > 0) 1_000_000_000L / throttledTargetFps else 0L
        val finalFrameDelayMs = when {
            isSevereThrottle -> maxOf(frameDelayMs, 42L)
            isEffectiveThrottled -> maxOf(frameDelayMs, 33L)
            else -> frameDelayMs
        }
        val finalGlMaxEdgePx = when {
            isSevereThrottle -> min(glMaxEdgePx, 360f)
            isEffectiveThrottled -> min(glMaxEdgePx, 480f)
            else -> glMaxEdgePx
        }
        val finalEnableBlur = enableBlurPasses && !isEffectiveThrottled
        val finalDetailScale = when {
            isSevereThrottle -> min(detailScale, 0.30f)
            isEffectiveThrottled -> min(detailScale, 0.50f)
            else -> detailScale
        }
        val finalMeshCols = if (isSevereThrottle) min(meshCols, 16) else if (isEffectiveThrottled) min(meshCols, 22) else meshCols
        val finalMeshRows = if (isSevereThrottle) min(meshRows, 12) else if (isEffectiveThrottled) min(meshRows, 16) else meshRows
        val finalPerVertexStep = if (isEffectiveThrottled) 2 else perVertexStep
        val finalWaveMaxPoints = if (isSevereThrottle) min(waveMaxPoints, 128) else if (isEffectiveThrottled) min(waveMaxPoints, 256) else waveMaxPoints
        val finalMaxShapeSides = if (isSevereThrottle) min(maxShapeSides, 16) else if (isEffectiveThrottled) min(maxShapeSides, 24) else maxShapeSides
        val finalAnalysisDelayMs = if (isSevereThrottle) maxOf(analysisDelayMs, 42L) else if (isEffectiveThrottled) maxOf(analysisDelayMs, 33L) else analysisDelayMs

        val coilMaxBitmapPx = when {
            tier == DevicePerformanceTier.POTATO || isSevereThrottle -> 384
            tier == DevicePerformanceTier.LOW || isEffectiveThrottled -> 512
            tier == DevicePerformanceTier.BALANCED -> 768
            else -> 960
        }
        val coilThumbBitmapPx = when {
            tier == DevicePerformanceTier.POTATO || isSevereThrottle -> 160
            tier == DevicePerformanceTier.LOW || isEffectiveThrottled -> 192
            else -> 240
        }
        val allowRgb565 = tier <= DevicePerformanceTier.BALANCED || isEffectiveThrottled
        val enableShadowElevation = !isReducedMotion && !isEffectiveThrottled && tier >= DevicePerformanceTier.BALANCED
        val waveformBarCount = when {
            tier == DevicePerformanceTier.POTATO || isSevereThrottle -> 36
            tier == DevicePerformanceTier.LOW || isEffectiveThrottled -> 44
            else -> 54
        }
        val maxConcurrentCoilDecodes = when {
            tier == DevicePerformanceTier.POTATO || isSevereThrottle -> 1
            tier == DevicePerformanceTier.HIGH && !isEffectiveThrottled -> 3
            else -> 2
        }

        return VisualizerRenderBudget(
            tier = tier,
            effectivePerformanceMode = if (isSevereThrottle && resolvedMode == "smooth_60") "potato" else resolvedMode,
            targetFps = throttledTargetFps,
            minFrameNanos = finalMinFrameNanos,
            frameDelayMs = finalFrameDelayMs,
            glMaxEdgePx = finalGlMaxEdgePx,
            enableBlurPasses = finalEnableBlur,
            detailScale = finalDetailScale,
            meshCols = finalMeshCols,
            meshRows = finalMeshRows,
            perVertexStep = finalPerVertexStep,
            waveMaxPoints = finalWaveMaxPoints,
            maxShapeSides = finalMaxShapeSides,
            analysisDelayMs = finalAnalysisDelayMs,
            djTelemetryIntervalMs = djTelemetryIntervalMs,
            isReducedMotion = isReducedMotion,
            isListScrolling = isScrolling,
            coilMaxBitmapPx = coilMaxBitmapPx,
            coilThumbBitmapPx = coilThumbBitmapPx,
            allowRgb565 = allowRgb565,
            enableShadowElevation = enableShadowElevation,
            waveformBarCount = waveformBarCount,
            maxConcurrentCoilDecodes = maxConcurrentCoilDecodes
        )
    }
}

/**
 * Lightweight, zero-allocation Choreographer watchdog that detects real-time UI/GPU stutter
 * and triggers [DevicePerformanceManager.reportFrameWindow] without any background threads.
 */
object RuntimeFrameWatchdog : Choreographer.FrameCallback {
    private const val JANK_THRESHOLD_NS = 24_000_000L // >24ms (~<42fps)
    private const val MAX_FRAME_GAP_NS = 250_000_000L // Ignore idle gaps >250ms
    private const val WINDOW_SIZE_FRAMES = 90

    private var active = false
    private var lastFrameNanos = 0L
    private var totalFrameNanos = 0L
    private var sampledFrames = 0
    private var jankyFrames = 0

    fun start() {
        // Intentionally passive: posting a permanent Choreographer.FrameCallback wakes the UI thread
        // at 60-120Hz even during completely idle playback and causes frame-pacing contention on OEM phones.
        active = false
    }

    fun stop() {
        if (!active) return
        active = false
        lastFrameNanos = 0L
        runCatching { Choreographer.getInstance().removeFrameCallback(this) }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!active) return
        val prev = lastFrameNanos
        lastFrameNanos = frameTimeNanos
        if (prev > 0L) {
            val delta = frameTimeNanos - prev
            if (delta in 1L..MAX_FRAME_GAP_NS) {
                totalFrameNanos += delta
                sampledFrames++
                if (delta > JANK_THRESHOLD_NS) {
                    jankyFrames++
                }
                if (sampledFrames >= WINDOW_SIZE_FRAMES) {
                    val avgMs = (totalFrameNanos.toDouble() / sampledFrames.toDouble() / 1_000_000.0).toFloat()
                    val ratio = jankyFrames.toFloat() / sampledFrames.toFloat()
                    DevicePerformanceManager.reportFrameWindow(avgMs, ratio)
                    totalFrameNanos = 0L
                    sampledFrames = 0
                    jankyFrames = 0
                }
            }
        }
        runCatching { Choreographer.getInstance().postFrameCallback(this) }
    }
}
