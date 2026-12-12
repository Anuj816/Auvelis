package com.anuj.obsidian.data.remote.unified

import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Lightweight, lock-free in-memory tracker for historical provider response latency,
 * failure categories, and actual Media3 playback outcomes. Enables
 * [UnifiedExtractionCoordinator] and [com.anuj.obsidian.data.remote.MusicApiService]
 * to prefer fast, verified sources while shielding reliable providers from being
 * penalized by a single temporary error or user-local failures.
 */
object ProviderPerformanceTracker {
    const val PROVIDER_CATALOG = "catalog"
    const val PROVIDER_YT_DLP = "yt-dlp"

    private const val TRANSIENT_RECOVERY_DECAY_MS = 60_000L
    private const val RECOVERY_DECAY_MS = 120_000L
    private const val RATE_LIMIT_DECAY_MS = 180_000L
    private const val RATE_LIMIT_COOLDOWN_MS = 30_000L
    private const val DEFAULT_LATENCY_MS = 900L

    data class ProviderMetricsSnapshot(
        val providerId: String,
        val emaLatencyMs: Long,
        val successCount: Int,
        val failureCount: Int,
        val consecutiveFailures: Int,
        val healthScore: Double,
        val playbackVerifiedCount: Int = 0,
        val playbackFailureCount: Int = 0,
        val lastFailureCategory: DownloadErrorCategory = DownloadErrorCategory.NONE
    )

    private data class MutableProviderState(
        var emaLatencyMs: Double = DEFAULT_LATENCY_MS.toDouble(),
        var successCount: Int = 0,
        var failureCount: Int = 0,
        var playbackVerifiedCount: Int = 0,
        var playbackFailureCount: Int = 0,
        var consecutiveFailures: Int = 0,
        var lastFailureAtMs: Long = 0L,
        var lastSuccessAtMs: Long = 0L,
        var lastFailureCategory: DownloadErrorCategory = DownloadErrorCategory.NONE,
        val failureByCategory: EnumMap<DownloadErrorCategory, Int> = EnumMap(DownloadErrorCategory::class.java)
    )

    private val states = ConcurrentHashMap<String, MutableProviderState>()

    @Volatile
    internal var nowMsProvider: () -> Long = { System.currentTimeMillis() }

    private fun normalizeKey(providerId: String): String =
        providerId.trim().lowercase().ifBlank { PROVIDER_CATALOG }

    fun inferProviderId(providerLabelOrUrl: String?): String {
        val raw = providerLabelOrUrl?.trim()?.lowercase().orEmpty()
        if (raw.isBlank()) return PROVIDER_CATALOG
        return if (raw.contains("yt-dlp") ||
            raw.contains("youtube") ||
            raw.contains("googlevideo") ||
            raw.contains("youtu.be")
        ) {
            PROVIDER_YT_DLP
        } else {
            PROVIDER_CATALOG
        }
    }

    private fun isLocalOrUserFault(category: DownloadErrorCategory): Boolean {
        return category == DownloadErrorCategory.USER_CANCELLED ||
            category == DownloadErrorCategory.INSUFFICIENT_STORAGE
    }

    private fun decayWindowForCategory(category: DownloadErrorCategory): Long {
        return when (category) {
            DownloadErrorCategory.HTTP_429 -> RATE_LIMIT_DECAY_MS
            DownloadErrorCategory.HTTP_403,
            DownloadErrorCategory.HTTP_404,
            DownloadErrorCategory.HTTP_5XX,
            DownloadErrorCategory.CLIENT_RELOAD_REQUIRED,
            DownloadErrorCategory.INVALID_MEDIA_URL,
            DownloadErrorCategory.CONNECTION_TIMEOUT -> TRANSIENT_RECOVERY_DECAY_MS
            else -> RECOVERY_DECAY_MS
        }
    }

    /**
     * Returns true when [providerId] recently hit HTTP 429 rate limiting and is still within
     * its active cooldown window so callers respect provider rate limits and fail over cleanly.
     */
    fun isProviderRateLimited(providerId: String): Boolean {
        val key = normalizeKey(providerId)
        val state = states[key] ?: return false
        val now = nowMsProvider()
        return synchronized(state) {
            state.consecutiveFailures > 0 &&
                state.lastFailureCategory == DownloadErrorCategory.HTTP_429 &&
                state.lastFailureAtMs > 0L &&
                (now - state.lastFailureAtMs).coerceAtLeast(0L) < RATE_LIMIT_COOLDOWN_MS
        }
    }

    @JvmOverloads
    fun recordSuccess(
        providerId: String,
        latencyMs: Long,
        playbackVerified: Boolean = false
    ) {
        val key = normalizeKey(providerId)
        val clampedLatency = latencyMs.coerceIn(1L, 30_000L).toDouble()
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            state.emaLatencyMs = if (state.successCount == 0 && state.playbackVerifiedCount == 0) {
                clampedLatency
            } else {
                (state.emaLatencyMs * 0.65) + (clampedLatency * 0.35)
            }
            state.successCount++
            if (playbackVerified) {
                state.playbackVerifiedCount++
            }
            state.consecutiveFailures = 0
            state.lastFailureCategory = DownloadErrorCategory.NONE
            state.lastSuccessAtMs = now
        }
    }

    fun recordPlaybackStartSuccess(providerId: String, latencyMs: Long = 0L) {
        val key = normalizeKey(providerId)
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            if (latencyMs > 0L) {
                val clamped = latencyMs.coerceIn(1L, 30_000L).toDouble()
                state.emaLatencyMs = (state.emaLatencyMs * 0.70) + (clamped * 0.30)
            }
            state.playbackVerifiedCount++
            state.consecutiveFailures = 0
            state.lastFailureCategory = DownloadErrorCategory.NONE
            state.lastSuccessAtMs = now
        }
    }

    @JvmOverloads
    fun recordFailure(
        providerId: String,
        latencyMs: Long = 0L,
        category: DownloadErrorCategory = DownloadErrorCategory.UNKNOWN
    ) {
        if (isLocalOrUserFault(category)) return
        val key = normalizeKey(providerId)
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            if (latencyMs > 0L && category != DownloadErrorCategory.CONNECTION_TIMEOUT) {
                val clamped = latencyMs.coerceIn(1L, 30_000L).toDouble()
                state.emaLatencyMs = (state.emaLatencyMs * 0.75) + (clamped * 0.25)
            }
            state.failureCount++
            state.consecutiveFailures = (state.consecutiveFailures + 1).coerceAtMost(10)
            state.lastFailureAtMs = now
            state.lastFailureCategory = category
            state.failureByCategory[category] = (state.failureByCategory[category] ?: 0) + 1
        }
    }

    fun recordPlaybackFailure(
        providerId: String,
        category: DownloadErrorCategory = DownloadErrorCategory.UNKNOWN
    ) {
        if (isLocalOrUserFault(category)) return
        val key = normalizeKey(providerId)
        val now = nowMsProvider()
        val state = states.computeIfAbsent(key) { MutableProviderState() }
        synchronized(state) {
            state.playbackFailureCount++
            state.failureCount++
            state.consecutiveFailures = (state.consecutiveFailures + 1).coerceAtMost(10)
            state.lastFailureAtMs = now
            state.lastFailureCategory = category
            state.failureByCategory[category] = (state.failureByCategory[category] ?: 0) + 1
        }
    }

    /**
     * Computes a normalized [0.0 .. 1.0] provider health & speed score:
     * - Historical extraction + Media3 verified playback success carry higher confidence
     * - A single temporary failure causes only a mild dip so proven providers remain prioritized
     * - Consecutive failures apply category-aware cooldown decay and heal automatically
     */
    fun getSnapshot(providerId: String): ProviderMetricsSnapshot {
        val key = normalizeKey(providerId)
        val state = states[key] ?: return ProviderMetricsSnapshot(
            providerId = key,
            emaLatencyMs = DEFAULT_LATENCY_MS,
            successCount = 0,
            failureCount = 0,
            consecutiveFailures = 0,
            healthScore = 0.78
        )
        val now = nowMsProvider()
        return synchronized(state) {
            val decayWindow = decayWindowForCategory(state.lastFailureCategory)
            val elapsedSinceFail = if (state.lastFailureAtMs > 0L) (now - state.lastFailureAtMs).coerceAtLeast(0L) else decayWindow
            val effectiveConsecFail = when {
                state.consecutiveFailures <= 0 -> 0
                elapsedSinceFail >= decayWindow -> 0
                elapsedSinceFail >= decayWindow / 2L -> (state.consecutiveFailures / 2)
                else -> state.consecutiveFailures
            }
            val effectiveCategory = if (effectiveConsecFail == 0) DownloadErrorCategory.NONE else state.lastFailureCategory

            val weightedSuccesses = state.successCount + (state.playbackVerifiedCount * 0.5)
            val weightedFailures = state.failureCount.toDouble() + (state.playbackFailureCount * 0.35)
            val total = weightedSuccesses + weightedFailures
            val reliability = if (total <= 0.0) {
                0.80
            } else {
                // Smooth Bayesian prior (+3.0 / +3.5) keeps a single temporary blip non-catastrophic.
                (weightedSuccesses + 3.0) / (total + 3.5)
            }
            val speedFactor = (1.0 / (1.0 + (state.emaLatencyMs / 2500.0))).coerceIn(0.20, 1.0)
            val streakPenalty = when (effectiveConsecFail) {
                0 -> 0.0
                1 -> when (effectiveCategory) {
                    DownloadErrorCategory.HTTP_429,
                    DownloadErrorCategory.DNS_FAILURE -> 0.08
                    else -> 0.04 // Gentle nudge on a single temporary error
                }
                else -> {
                    val multiplier = when (effectiveCategory) {
                        DownloadErrorCategory.HTTP_429 -> 0.17
                        DownloadErrorCategory.DNS_FAILURE -> 0.15
                        else -> 0.13
                    }
                    (0.05 + ((effectiveConsecFail - 1) * multiplier)).coerceAtMost(0.55)
                }
            }
            val score = ((reliability * 0.68) + (speedFactor * 0.32) - streakPenalty).coerceIn(0.05, 1.0)
            ProviderMetricsSnapshot(
                providerId = key,
                emaLatencyMs = state.emaLatencyMs.roundToLong(),
                successCount = state.successCount,
                failureCount = state.failureCount,
                consecutiveFailures = effectiveConsecFail,
                healthScore = score,
                playbackVerifiedCount = state.playbackVerifiedCount,
                playbackFailureCount = state.playbackFailureCount,
                lastFailureCategory = effectiveCategory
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
