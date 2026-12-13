package com.anuj.obsidian.data.remote.lyrics

import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks per-provider rate limits (`Retry-After` / HTTP 429 / 503 backoff),
 * consecutive network/5xx circuit-breaker cooldowns, adaptive EMA latency health scoring,
 * and short-TTL negative caches so failing/missing tracks aren't redundantly re-queried
 * while legitimate force-refresh retries bypass cleanly.
 */
internal class ProviderRateLimitTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val negativeCacheTtlMs: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS
) {
    companion object {
        const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 5 * 60_000L
        private const val MIN_COOLDOWN_MS = 5_000L
        private const val MAX_COOLDOWN_MS = 120_000L
        private const val DEFAULT_429_COOLDOWN_MS = 30_000L
        private const val CIRCUIT_BREAKER_BASE_MS = 20_000L
        private const val CIRCUIT_BREAKER_THRESHOLD = 3
    }

    private data class ProviderHealth(
        @Volatile var successCount: Int = 0,
        @Volatile var failureCount: Int = 0,
        @Volatile var consecutiveFailures: Int = 0,
        @Volatile var emaLatencyMs: Long = 1_500L
    )

    private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val negativeCacheExpiresAtMs = ConcurrentHashMap<String, Long>()
    private val healthByProvider = ConcurrentHashMap<String, ProviderHealth>()

    fun isProviderCoolingDown(providerId: String): Boolean {
        val until = providerCooldownUntilMs[providerId] ?: return false
        if (clockMs() >= until) {
            providerCooldownUntilMs.remove(providerId, until)
            return false
        }
        return true
    }

    fun recordRateLimit(providerId: String, retryAfterMs: Long = DEFAULT_429_COOLDOWN_MS) {
        val bounded = retryAfterMs.coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
        providerCooldownUntilMs[providerId] = clockMs() + bounded
    }

    fun parseRetryAfterMs(response: Response): Long {
        if (response.code != 429 && response.code != 503) return 0L
        val rawHeader = response.header("Retry-After")?.trim()
        val parsedSec = rawHeader?.toLongOrNull()
        return if (parsedSec != null && parsedSec > 0L) {
            (parsedSec * 1000L).coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
        } else {
            DEFAULT_429_COOLDOWN_MS
        }
    }

    fun recordOutcome(
        providerId: String,
        hasCandidates: Boolean,
        latencyMs: Long,
        httpStatus: Int,
        hadError: Boolean
    ) {
        val stats = healthByProvider.getOrPut(providerId) { ProviderHealth() }
        val boundedLatency = latencyMs.coerceIn(20L, 12_000L)
        stats.emaLatencyMs = (stats.emaLatencyMs * 7L + boundedLatency * 3L) / 10L

        val isNetworkOrServerFailure = (hadError && httpStatus == 0) || httpStatus >= 500 || httpStatus == 403
        if (hasCandidates || httpStatus in 200..299 || httpStatus == 404) {
            stats.consecutiveFailures = 0
            if (hasCandidates) {
                stats.successCount++
            }
        } else if (isNetworkOrServerFailure) {
            stats.failureCount++
            stats.consecutiveFailures++
            if (stats.consecutiveFailures >= CIRCUIT_BREAKER_THRESHOLD) {
                val shift = (stats.consecutiveFailures - CIRCUIT_BREAKER_THRESHOLD).coerceAtMost(2)
                val cooldown = (CIRCUIT_BREAKER_BASE_MS shl shift).coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
                providerCooldownUntilMs[providerId] = clockMs() + cooldown
            }
        }
    }

    /**
     * Ranks providers in a tier so reliable, fast-responding providers run first while preserving
     * configured priority among untried providers.
     */
    fun sortByHealth(batch: List<LyricsProviderClient>): List<LyricsProviderClient> {
        if (batch.size <= 1 || healthByProvider.isEmpty()) return batch
        return batch.withIndex()
            .sortedByDescending { (idx, provider) ->
                val h = healthByProvider[provider.providerId]
                val healthBonus = if (h == null) {
                    0.0
                } else {
                    (h.successCount * 20.0) -
                        (h.consecutiveFailures * 35.0) -
                        (h.emaLatencyMs / 250.0)
                }
                // Slight tie-breaker preserving declared priority order
                healthBonus - idx * 0.05
            }
            .map { it.value }
    }

    fun isNegativelyCached(canonicalCacheKey: String): Boolean {
        if (canonicalCacheKey.isBlank()) return false
        val expiresAt = negativeCacheExpiresAtMs[canonicalCacheKey] ?: return false
        if (clockMs() >= expiresAt) {
            negativeCacheExpiresAtMs.remove(canonicalCacheKey, expiresAt)
            return false
        }
        return true
    }

    fun markNegative(canonicalCacheKey: String) {
        if (canonicalCacheKey.isBlank()) return
        negativeCacheExpiresAtMs[canonicalCacheKey] = clockMs() + negativeCacheTtlMs
    }

    fun clearNegative(canonicalCacheKey: String) {
        if (canonicalCacheKey.isNotBlank()) {
            negativeCacheExpiresAtMs.remove(canonicalCacheKey)
        }
    }

    fun pruneExpired() {
        val now = clockMs()
        val cooldownIt = providerCooldownUntilMs.entries.iterator()
        while (cooldownIt.hasNext()) {
            if (now >= cooldownIt.next().value) {
                cooldownIt.remove()
            }
        }
        val negIt = negativeCacheExpiresAtMs.entries.iterator()
        while (negIt.hasNext()) {
            if (now >= negIt.next().value) {
                negIt.remove()
            }
        }
    }

    fun clearAll() {
        providerCooldownUntilMs.clear()
        negativeCacheExpiresAtMs.clear()
        healthByProvider.clear()
    }
}
