package com.anuj.obsidian.ui.animation

import android.os.Build
import android.util.Log
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.metrics.performance.JankStats
import androidx.metrics.performance.PerformanceMetricsState
import com.anuj.obsidian.BuildConfig

@androidx.compose.runtime.Immutable
data class JankWindowReport(
    val refreshRateHz: Float = 60f,
    val frameBudgetMs: Float = 16.67f,
    val sampledFrames: Int = 0,
    val jankyFrames: Int = 0,
    val jankPercent: Float = 0f,
    val avgFrameMs: Float = 0f,
    val p50FrameMs: Float = 0f,
    val p90FrameMs: Float = 0f,
    val p95FrameMs: Float = 0f,
    val p99FrameMs: Float = 0f,
    val timestampMs: Long = 0L
)

/**
 * Thread-safe, zero-allocation JankStats instrumentation + PerformanceMetricsState tagging
 * with refresh-rate-aware (60/90/120 Hz) frame budgets and P50/P90/P95/P99 percentile telemetry,
 * plus Android 15 (API 35+) high-frame-rate category hint helper during active gestures.
 */
object ObsidianJankMonitor {
    private const val TAG = "ObsidianJankStats"
    private const val WINDOW_SIZE_FRAMES = 90
    private const val MAX_FRAME_GAP_NS = 250_000_000L

    private val _latestReport = kotlinx.coroutines.flow.MutableStateFlow(JankWindowReport())
    val latestReport: kotlinx.coroutines.flow.StateFlow<JankWindowReport> = _latestReport

    fun computePercentilesMs(samplesNs: LongArray, count: Int, scratch: LongArray): JankWindowReport {
        val safeCount = count.coerceIn(0, minOf(samplesNs.size, scratch.size))
        if (safeCount <= 0) return JankWindowReport()
        System.arraycopy(samplesNs, 0, scratch, 0, safeCount)
        java.util.Arrays.sort(scratch, 0, safeCount)
        var sumNs = 0L
        for (i in 0 until safeCount) sumNs += scratch[i]
        fun pctMs(p: Float): Float {
            val idx = ((safeCount - 1) * p).toInt().coerceIn(0, safeCount - 1)
            return (scratch[idx] / 1_000_000.0).toFloat()
        }
        return JankWindowReport(
            sampledFrames = safeCount,
            avgFrameMs = (sumNs.toDouble() / safeCount.toDouble() / 1_000_000.0).toFloat(),
            p50FrameMs = pctMs(0.50f),
            p90FrameMs = pctMs(0.90f),
            p95FrameMs = pctMs(0.95f),
            p99FrameMs = pctMs(0.99f),
            timestampMs = System.currentTimeMillis()
        )
    }

    @Suppress("DEPRECATION")
    private fun queryDisplayRefreshRateHz(activity: ComponentActivity): Float {
        return runCatching {
            val rate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display?.refreshRate
            } else {
                activity.windowManager?.defaultDisplay?.refreshRate
            }
            if (rate != null && rate.isFinite() && rate >= 30f) rate else 60f
        }.getOrDefault(60f)
    }

    /**
     * Attaches passive [JankStats] tracking to [activity]'s window (OnFrameMetricsAvailableListener,
     * zero idle wakeups) to feed synchronized sliding-window percentile telemetry into
     * [com.anuj.obsidian.ui.visualizer.DevicePerformanceManager] without per-frame logcat allocations.
     */
    fun attachIfDebug(activity: ComponentActivity) {
        val window = activity.window ?: return
        val frameLock = Any()
        val sampleBufferNs = LongArray(WINDOW_SIZE_FRAMES)
        val sortScratchNs = LongArray(WINDOW_SIZE_FRAMES)
        var sampledFrames = 0
        var jankyFrames = 0
        var refreshRateHz = queryDisplayRefreshRateHz(activity)
        var deadlineNs = ((1_000_000_000.0 / refreshRateHz.toDouble()) * 1.05).toLong()

        val jankStats = runCatching {
            JankStats.createAndTrack(window) { frameData ->
                val durNs = frameData.frameDurationUiNanos
                if (durNs !in 1L..MAX_FRAME_GAP_NS) return@createAndTrack

                var completedReport: JankWindowReport? = null
                var adaptiveMetricMs = 0f
                var jankRatio = 0f
                synchronized(frameLock) {
                    sampleBufferNs[sampledFrames] = durNs
                    sampledFrames++
                    if (frameData.isJank || durNs > deadlineNs) {
                        jankyFrames++
                    }
                    if (sampledFrames >= WINDOW_SIZE_FRAMES) {
                        val base = computePercentilesMs(sampleBufferNs, sampledFrames, sortScratchNs)
                        jankRatio = jankyFrames.toFloat() / sampledFrames.toFloat()
                        val budgetMs = (1000.0 / refreshRateHz.toDouble()).toFloat()
                        completedReport = base.copy(
                            refreshRateHz = refreshRateHz,
                            frameBudgetMs = budgetMs,
                            jankyFrames = jankyFrames,
                            jankPercent = jankRatio * 100f
                        )
                        // Use P90/avg blend so tail jank triggers adaptation without false-positive single-frame spikes
                        adaptiveMetricMs = maxOf(base.avgFrameMs, base.p90FrameMs * 0.85f)
                        sampledFrames = 0
                        jankyFrames = 0
                    }
                }

                completedReport?.let { report ->
                    _latestReport.value = report
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.reportFrameWindow(
                        avgFrameMs = adaptiveMetricMs,
                        jankRatio = jankRatio
                    )
                    if (BuildConfig.DEBUG && report.jankPercent >= 5f) {
                        Log.w(
                            TAG,
                            "Window ${com.anuj.obsidian.util.formatFixed(report.refreshRateHz, 0)}Hz " +
                                "(budget ${com.anuj.obsidian.util.formatFixed(report.frameBudgetMs, 1)}ms): " +
                                "p50=${com.anuj.obsidian.util.formatFixed(report.p50FrameMs, 1)}ms " +
                                "p90=${com.anuj.obsidian.util.formatFixed(report.p90FrameMs, 1)}ms " +
                                "p95=${com.anuj.obsidian.util.formatFixed(report.p95FrameMs, 1)}ms " +
                                "p99=${com.anuj.obsidian.util.formatFixed(report.p99FrameMs, 1)}ms " +
                                "jank=${com.anuj.obsidian.util.formatFixed(report.jankPercent, 1)}%"
                        )
                    }
                }
            }
        }.getOrNull() ?: return

        val observer = object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                synchronized(frameLock) {
                    sampledFrames = 0
                    jankyFrames = 0
                    refreshRateHz = queryDisplayRefreshRateHz(activity)
                    deadlineNs = ((1_000_000_000.0 / refreshRateHz.toDouble()) * 1.05).toLong()
                }
                jankStats.isTrackingEnabled = true
            }

            override fun onPause(owner: LifecycleOwner) {
                jankStats.isTrackingEnabled = false
            }

            override fun onDestroy(owner: LifecycleOwner) {
                jankStats.isTrackingEnabled = false
                owner.lifecycle.removeObserver(this)
            }
        }
        activity.lifecycle.addObserver(observer)
    }
}

/**
 * Tags the current Compose hierarchy in [PerformanceMetricsState] during debug builds
 * so logged janky frames carry screen/interaction context (Home, Library, FullPlayerOpen,
 * QueueReorder, VisualizerSelector).
 */
@Composable
fun JankStateTag(key: String, value: String, active: Boolean = true) {
    if (!BuildConfig.DEBUG) return
    val view = LocalView.current
    DisposableEffect(view, key, value, active) {
        val holder = runCatching { PerformanceMetricsState.getHolderForHierarchy(view) }.getOrNull()
        val state = holder?.state
        if (active && state != null) {
            state.putState(key, value)
        }
        onDispose {
            if (active && state != null) {
                state.removeState(key)
            }
        }
    }
}

/**
 * On Android 15 (API 35+), hints the system surface compositor to promote to the high
 * refresh-rate category while [active] is true (e.g., player sheet drag, pager swipe,
 * queue drag) and cleanly drops back to default when idle.
 */
@Composable
fun RequestHighFrameRateEffect(active: Boolean) {
    if (Build.VERSION.SDK_INT < 35) return
    val view = LocalView.current
    DisposableEffect(view, active) {
        if (active) {
            runCatching {
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
            }
        }
        onDispose {
            if (active) {
                runCatching {
                    view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
                }
            }
        }
    }
}
