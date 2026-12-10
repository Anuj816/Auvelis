package com.anuj.obsidian.data.remote.unified

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Lightweight, lock-free in-memory tracker for historical provider response latency and
 * extraction reliability. Enables [UnifiedExtractionCoordinator] and [com.anuj.obsidian.data.remote.MusicApiService]
 * to prefer faster, healthier providers while automatically recovering via time-based decay
 * so transient outages never permanently blacklist a provider.
 */
object ProviderPerformanceTracker {
    const val PROVIDER_CATALOG = "catalog"
    const val PROVIDER_YT_DLP = "yt-dlp"

    private const val RECOVERY_DECAY_MS = 120_000L // 2 minutes to naturally recover from transient failures
    private const val DEFAULT_LATENCY_MS = 900L

    data class ProviderMetricsSnapshot(
        val providerId: String,
        val emaLatencyMs: Long,
        val successCount: Int,
        val failureCount: Int,
        val consecutiveFailures: Int,
        val healthScore: Double
    )

    private data class MutableProviderState(
        var emaLatencyMs: Double = DEFAULT_LATENCY_MS.toDouble(),
        var successCount: Int = 0,
        var failureCount: Int = 0,
        var consecutiveFailures: Int = 0,
        var lastFailureAtMs: Long = 0L,
        var lastSuccessAtMs: Long = 0L
    )

    private val states = ConcurrentHashMap<String, MutableProviderState>()

    @Volatile
    internal var nowMsProvider: () -> Long = { System.currentTimeMillis() }

    private fun normalizeKey(providerId: String): String =
        providerId.trim().lowercase().ifBlank { PROVIDER_CATALOG }

    fun recordSuccess(providerId: String, latencyMs: Long) {
        val key = normalizeKey(providerId)
        val clampedLatency = latencyMs.coerceIn(1L, 30_000L).toDouble()
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            state.emaLatencyMs = if (state.successCount == 0) {
                clampedLatency
            } else {
                (state.emaLatencyMs * 0.65) + (clampedLatency * 0.35)
            }
            state.successCount++
            state.consecutiveFailures = 0
            state.lastSuccessAtMs = now
        }
    }

    fun recordFailure(providerId: String, latencyMs: Long = 0L) {
        val key = normalizeKey(providerId)
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            if (latencyMs > 0L) {
                val clamped = latencyMs.coerceIn(1L, 30_000L).toDouble()
                state.emaLatencyMs = (state.emaLatencyMs * 0.70) + (clamped * 0.30)
            }
            state.failureCount++
            state.consecutiveFailures = (state.consecutiveFailures + 1).coerceAtMost(10)
            state.lastFailureAtMs = now
        }
    }

    /**
     * Computes a normalized [0.0 .. 1.0] provider health & speed score:
     * - 1.0 = fast & reliable
     * - Decays temporarily on consecutive failures, recovering automatically after [RECOVERY_DECAY_MS]
     */
    fun getSnapshot(providerId: String): ProviderMetricsSnapshot {
        val key = normalizeKey(providerId)
        val state = states[key] ?: return ProviderMetricsSnapshot(
            providerId = key,
            emaLatencyMs = DEFAULT_LATENCY_MS,
            successCount = 0,
            failureCount = 0,
            consecutiveFailures = 0,
            healthScore = 0.75
        )
        val now = nowMsProvider()
        return synchronized(state) {
            val effectiveConsecFail = if (state.consecutiveFailures > 0 &&
                state.lastFailureAtMs > 0L &&
                (now - state.lastFailureAtMs) >= RECOVERY_DECAY_MS
            ) {
                0
            } else {
                state.consecutiveFailures
            }
            val total = state.successCount + state.failureCount
            val reliability = if (total == 0) {
                0.80
            } else {
                (state.successCount + 2.0) / (total + 2.5)
            }
            // Fast (<500ms) -> ~1.0; slow (5000ms+) -> ~0.25
            val speedFactor = (1.0 / (1.0 + (state.emaLatencyMs / 2500.0))).coerceIn(0.20, 1.0)
            val streakPenalty = (effectiveConsecFail * 0.18).coerceAtMost(0.60)
            val score = ((reliability * 0.65) + (speedFactor * 0.35) - streakPenalty).coerceIn(0.05, 1.0)
            ProviderMetricsSnapshot(
                providerId = key,
                emaLatencyMs = state.emaLatencyMs.roundToLong(),
                successCount = state.successCount,
                failureCount = state.failureCount,
                consecutiveFailures = effectiveConsecFail,
                healthScore = score
            )
        }
    }

    /**
     * Returns true if [candidateProvider] currently has meaningfully stronger health/speed
     * than [fallbackProvider] (used to pick extraction order when neither source has a local cache hit).
     */
    fun shouldPreferProvider(candidateProvider: String, fallbackProvider: String): Boolean {
        val cand = getSnapshot(candidateProvider)
        val fb = getSnapshot(fallbackProvider)
        return cand.healthScore >= fb.healthScore
    }

    fun clear() {
        states.clear()
    }
}
