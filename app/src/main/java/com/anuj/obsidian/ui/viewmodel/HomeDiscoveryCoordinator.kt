package com.anuj.obsidian.ui.viewmodel

import android.content.SharedPreferences
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-flight, Mutex-guarded, progressive Home Discovery coordinator extracted from ObsidianViewModel.
 *
 * Online-mode lag protections:
 * - Guarded by a [Mutex] + shared [activeJob] reference so concurrent connectivity transitions,
 *   startup timers, and UI pulls NEVER launch overlapping discovery jobs.
 * - Non-forced calls join/reuse an in-flight job; forced calls cancel obsolete work cleanly.
 * - Progressive 2-stage fetching with bounded concurrency ([Semaphore]) publishes above-the-fold
 *   India Trending & Featured This Week immediately, then yields cooperatively before loading
 *   the selected chart, eliminating cold-online CPU/network spikes.
 * - All SharedPreferences reads, playability normalizations, and stream registrations execute off
 *   the Main thread so scrolling and touch gestures stay 100% responsive.
 *
 * Freshness model:
 * - Every section/chart keeps its own last-successful-refresh timestamp (wall clock, persisted).
 * - A section is refreshed only when its own timestamp is older than [chartRefreshIntervalMs]
 *   (default [DEFAULT_CHART_REFRESH_INTERVAL_MS]) or when the user explicitly forces a refresh.
 * - Failed or empty fetches never advance a timestamp, so the next Home visit retries.
 */
internal class HomeDiscoveryCoordinator(
    private val scope: CoroutineScope,
    private val uiPrefsProvider: () -> SharedPreferences,
    private val settingsFlow: StateFlow<AppSettings>,
    private val selectedChartIdFlow: StateFlow<String>,
    private val urlOrSearchQueryFlow: StateFlow<String>,
    private val trendingInIndia: MutableStateFlow<List<SearchResultItem>>,
    private val featuredThisWeek: MutableStateFlow<List<SearchResultItem>>,
    private val onlineDailyMixFallback: MutableStateFlow<List<DownloadedTrack>>,
    private val trendingCharts: MutableStateFlow<List<TrendingChart>>,
    private val onlineSearchSuggestions: MutableStateFlow<List<String>>,
    private val isRefreshingHome: MutableStateFlow<Boolean>,
    private val isChartsLoading: MutableStateFlow<Boolean>,
    private val onDefaultSuggestionsUpdated: (List<String>) -> Unit,
    private val registerPlayableStreams: (List<SearchResultItem>) -> List<DownloadedTrack>,
    private val fetchIndiaTrending: suspend (Boolean) -> List<SearchResultItem> = { MusicApiService.fetchLiveTrendingIndia(it) },
    private val fetchFeatured: suspend (Boolean) -> List<SearchResultItem> = { MusicApiService.fetchLiveFeaturedThisWeek(it) },
    private val fetchChart: suspend (String, Boolean) -> List<SearchResultItem> = { id, force -> MusicApiService.fetchLiveTrendingChart(id, force) },
    private val isNetworkAvailableProvider: () -> Boolean = { NetworkReachabilityObserver.isNetworkAvailable },
    private val clockProvider: () -> Long = { System.currentTimeMillis() },
    private val chartRefreshIntervalMs: () -> Long = { DEFAULT_CHART_REFRESH_INTERVAL_MS },
    private val onRefreshPersonalizedPool: suspend (Boolean) -> Unit = {},
    // Cooperative UI yields between stages. stageDelayMs < 0 keeps production values
    // (220ms / 550ms on low tiers); tests pass 0 so refreshes don't sleep for real.
    private val stageDelayMs: Long = -1L,
    private val prewarmDelayMs: Long = 750L
) {
    private val discoveryMutex = Mutex()
    @Volatile
    private var activeJob: Job? = null

    /** Last successful refresh per chart/section key (wall-clock ms). Never advanced by failures. */
    private val lastSuccessAtMs = ConcurrentHashMap<String, Long>()

    private val _lastUpdatedAt = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lastUpdatedAt: StateFlow<Map<String, Long>> = _lastUpdatedAt

    init {
        val prefs = uiPrefsProvider()
        var restored = false
        for ((key, value) in prefs.all) {
            if (key.startsWith(PREF_LAST_REFRESH_PREFIX) && value is Long) {
                lastSuccessAtMs[key.removePrefix(PREF_LAST_REFRESH_PREFIX)] = value
                restored = true
            }
        }
        if (restored) _lastUpdatedAt.value = lastSuccessAtMs.toMap()
    }

    companion object {
        internal const val INDIA_CHART_ID = "india_top_50"
        internal const val GLOBAL_CHART_ID = "global_top_50"
        internal const val SECTION_FEATURED = "featured_this_week"
        internal const val SECTION_PERSONALIZED = "personalized_pool"

        /** How often Auvelis checks upstream charts. This is a check interval, not a YouTube publish cadence. */
        internal const val DEFAULT_CHART_REFRESH_INTERVAL_MS = 60L * 60L * 1000L
        internal const val PERSONALIZED_REFRESH_INTERVAL_MS = 15L * 60L * 1000L
        internal const val PREF_CHART_REFRESH_INTERVAL_MS = "chart_refresh_interval_ms"
        private const val PREF_LAST_REFRESH_PREFIX = "last_refresh_at_"
    }

    /** Optional runtime override (remote config / debug), defaulting to 60 min. */
    private fun refreshIntervalMs(): Long =
        uiPrefsProvider().getLong(PREF_CHART_REFRESH_INTERVAL_MS, 0L)
            .takeIf { it > 0L }
            ?: chartRefreshIntervalMs()

    fun isChartFresh(key: String): Boolean {
        val last = lastSuccessAtMs[key] ?: return false
        val age = clockProvider() - last
        return age in 0 until refreshIntervalMs()
    }

    /**
     * A persisted timestamp only describes work done in an earlier process: chart tracks live in
     * memory and are never persisted, so a "fresh" timestamp must not suppress the fetch that
     * repopulates an empty chart after a restart.
     */
    private fun needsRefresh(key: String, forceRefresh: Boolean): Boolean =
        forceRefresh || !isChartFresh(key) || !hasInMemoryData(key)

    // Recommendations refresh on their own faster cycle than charts so the
    // pool picks up latest/trending internet tracks regularly.
    private fun needsPersonalizedRefresh(forceRefresh: Boolean): Boolean {
        if (forceRefresh) return true
        val last = lastSuccessAtMs[SECTION_PERSONALIZED] ?: return true
        val age = clockProvider() - last
        return age !in 0L until PERSONALIZED_REFRESH_INTERVAL_MS
    }

    private fun hasInMemoryData(key: String): Boolean = when (key) {
        INDIA_CHART_ID -> trendingInIndia.value.isNotEmpty() ||
            trendingCharts.value.any { it.id == INDIA_CHART_ID && it.tracks.isNotEmpty() }
        SECTION_FEATURED -> featuredThisWeek.value.isNotEmpty()
        // The personalized pool hydrates from its own persisted cache and re-checks freshness.
        SECTION_PERSONALIZED -> true
        else -> trendingCharts.value.any { it.id == key && it.tracks.isNotEmpty() }
    }

    fun lastRefreshMs(key: String): Long? = lastSuccessAtMs[key]

    fun markChartRefreshed(key: String) {
        val now = clockProvider()
        lastSuccessAtMs[key] = now
        _lastUpdatedAt.value = lastSuccessAtMs.toMap()
        uiPrefsProvider().edit().putLong(PREF_LAST_REFRESH_PREFIX + key, now).apply()
    }

    fun isDiscoveryRunning(): Boolean = activeJob?.isActive == true

    fun cancelActiveDiscovery() {
        activeJob?.cancel()
        activeJob = null
        isRefreshingHome.value = false
        isChartsLoading.value = false
    }

    fun refreshHomeDiscovery(forceRefresh: Boolean = false): Job {
        if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) {
            isRefreshingHome.value = false
            isChartsLoading.value = false
            return Job().apply { complete() }
        }

        return scope.launch(Dispatchers.IO) {
            val jobToJoin: Job? = discoveryMutex.withLock {
                // Re-check offline / network under lock
                if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) {
                    isRefreshingHome.value = false
                    isChartsLoading.value = false
                    return@withLock null
                }

                val existing = activeJob
                if (existing != null && existing.isActive) {
                    if (!forceRefresh) {
                        // Single-flight reuse: do not spawn duplicate discovery jobs
                        return@withLock existing
                    }
                    // Cancel obsolete in-flight job on explicit force refresh
                    existing.cancel()
                }

                val selectedChartId = selectedChartIdFlow.value
                // Each section decides independently from its own timestamp, so one stale chart
                // never forces every other section to re-fetch.
                val supportsGlobalPrewarm =
                    DevicePerformanceManager.getDeviceTier(null) > DevicePerformanceTier.LOW &&
                        DevicePerformanceManager.runtimeThrottleLevel == 0
                val refreshIndia = needsRefresh(INDIA_CHART_ID, forceRefresh)
                val refreshFeatured = needsRefresh(SECTION_FEATURED, forceRefresh)
                val refreshSelected = selectedChartId != INDIA_CHART_ID &&
                    needsRefresh(selectedChartId, forceRefresh)
                val refreshGlobalPrewarm = supportsGlobalPrewarm &&
                    selectedChartId != GLOBAL_CHART_ID &&
                    needsRefresh(GLOBAL_CHART_ID, forceRefresh)
                val refreshPersonalized = needsPersonalizedRefresh(forceRefresh)

                if (!refreshIndia && !refreshFeatured && !refreshSelected &&
                    !refreshGlobalPrewarm && !refreshPersonalized
                ) {
                    isRefreshingHome.value = false
                    isChartsLoading.value = false
                    return@withLock null
                }

                val launched = scope.launch(Dispatchers.IO) {
                    executeProgressiveDiscovery(
                        forceRefresh = forceRefresh,
                        refreshIndia = refreshIndia,
                        refreshFeatured = refreshFeatured,
                        refreshSelected = refreshSelected,
                        refreshGlobalPrewarm = refreshGlobalPrewarm,
                        refreshPersonalized = refreshPersonalized
                    )
                }
                activeJob = launched
                launched
            }
            jobToJoin?.join()
        }
    }

    private suspend fun executeProgressiveDiscovery(
        forceRefresh: Boolean,
        refreshIndia: Boolean,
        refreshFeatured: Boolean,
        refreshSelected: Boolean,
        refreshGlobalPrewarm: Boolean,
        refreshPersonalized: Boolean
    ) {
        isRefreshingHome.value = true
        isChartsLoading.value = true

        val tier = DevicePerformanceManager.getDeviceTier(null)
        val isPotatoOrLow = tier <= DevicePerformanceTier.LOW || DevicePerformanceManager.runtimeThrottleLevel > 0
        val concurrencyLimit = if (isPotatoOrLow) 2 else 3
        val stageSemaphore = Semaphore(permits = concurrencyLimit)

        try {
            val enabledIds = MusicApiService.getEnabledExtensionIds()

            // STAGE 1: Visible above-the-fold feeds (India Trending + Featured This Week)
            // Executed with bounded concurrency; normalized & stream-registered OFF the Main thread.
            val (resolvedIndia, resolvedFeatured) = supervisorScope {
                val indiaDef: Deferred<List<SearchResultItem>>? = if (refreshIndia) {
                    async {
                        stageSemaphore.withPermit {
                            runCatching { fetchIndiaTrending(forceRefresh || !isChartFresh(INDIA_CHART_ID)) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrDefault(emptyList())
                        }
                    }
                } else null
                val featuredDef: Deferred<List<SearchResultItem>>? = if (refreshFeatured) {
                    async {
                        stageSemaphore.withPermit {
                            runCatching { fetchFeatured(forceRefresh || !isChartFresh(SECTION_FEATURED)) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrDefault(emptyList())
                        }
                    }
                } else null
                (indiaDef?.await() ?: emptyList()) to (featuredDef?.await() ?: emptyList())
            }

            if (settingsFlow.value.offlineMode) return

            val (normalizedIndia, convertedIndia, normalizedFeatured, convertedFeatured, derivedSuggestions) =
                withContext(Dispatchers.Default) {
                    val normIndia = MusicApiService.normalizeItemsPlayability(resolvedIndia, enabledIds)
                    val convIndia = if (normIndia.isNotEmpty()) registerPlayableStreams(normIndia) else emptyList()
                    val normFeatured = MusicApiService.normalizeItemsPlayability(resolvedFeatured, enabledIds)
                    val convFeatured = if (normFeatured.isNotEmpty()) registerPlayableStreams(normFeatured) else emptyList()
                    val suggestions = (normIndia.take(5) + normFeatured.take(5))
                        .map { "${it.artist} - ${it.title}" }
                        .distinct()
                        .take(10)
                    StageOneResult(normIndia, convIndia, normFeatured, convFeatured, suggestions)
                }

            // Publish Stage 1 immediately so the Home screen populates fast without waiting for secondary carousels
            if (normalizedIndia.isNotEmpty()) {
                markChartRefreshed(INDIA_CHART_ID)
                trendingInIndia.value = normalizedIndia.take(16)
                if (convertedIndia.isNotEmpty()) {
                    onlineDailyMixFallback.update { current ->
                        (convertedIndia.take(12) + current).distinctBy { t -> t.id }.take(24)
                    }
                }
                trendingCharts.update { charts ->
                    charts.map { chart ->
                        if (chart.id == INDIA_CHART_ID) chart.copy(tracks = normalizedIndia) else chart
                    }
                }
            }
            if (normalizedFeatured.isNotEmpty()) {
                markChartRefreshed(SECTION_FEATURED)
                featuredThisWeek.value = normalizedFeatured.take(12)
                if (convertedFeatured.isNotEmpty()) {
                    onlineDailyMixFallback.update { current ->
                        (convertedFeatured.take(8) + current).distinctBy { t -> t.id }.take(24)
                    }
                }
                if (normalizedIndia.isEmpty()) {
                    // UI fallback only: do NOT advance India's timestamp, its fetch failed.
                    trendingCharts.update { charts ->
                        charts.map { chart ->
                            if (chart.id == INDIA_CHART_ID) chart.copy(tracks = normalizedFeatured) else chart
                        }
                    }
                }
            }
            if (derivedSuggestions.isNotEmpty()) {
                onDefaultSuggestionsUpdated(derivedSuggestions)
                if (urlOrSearchQueryFlow.value.isBlank()) {
                    onlineSearchSuggestions.value = derivedSuggestions
                }
            }

            // Release primary chart spinner early if the active chart already has tracks
            val activeChartId = selectedChartIdFlow.value
            if (activeChartId == INDIA_CHART_ID && (normalizedIndia.isNotEmpty() || normalizedFeatured.isNotEmpty())) {
                isChartsLoading.value = false
            }

            // Cooperative pause before Stage 2 so Compose finishes laying out Stage 1 frames smoothly
            val stagePauseMs = if (stageDelayMs >= 0L) stageDelayMs else if (isPotatoOrLow) 550L else 220L
            if (stagePauseMs > 0L) delay(stagePauseMs)
            if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) return

            // STAGE 2: Currently selected non-India chart (on-demand for others)
            val chartToLoad = selectedChartIdFlow.value
            val activeChartTracks = if (refreshSelected && chartToLoad != INDIA_CHART_ID) {
                stageSemaphore.withPermit {
                    runCatching { fetchChart(chartToLoad, forceRefresh || !isChartFresh(chartToLoad)) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }
            } else {
                emptyList()
            }

            if (settingsFlow.value.offlineMode) return

            val normalizedActiveChart = if (activeChartTracks.isNotEmpty()) {
                withContext(Dispatchers.Default) {
                    val n = MusicApiService.normalizeItemsPlayability(activeChartTracks, enabledIds)
                    registerPlayableStreams(n)
                    n
                }
            } else {
                emptyList()
            }

            if (normalizedActiveChart.isNotEmpty()) {
                markChartRefreshed(chartToLoad)
                trendingCharts.update { charts ->
                    charts.map { chart ->
                        if (chart.id == chartToLoad) chart.copy(tracks = normalizedActiveChart) else chart
                    }
                }
            }

            // On non-potato devices only, gently pre-warm Global Top 50 after an idle yield
            // (other charts load on demand in selectChart() with per-endpoint caching).
            if (refreshGlobalPrewarm &&
                !isPotatoOrLow &&
                !settingsFlow.value.offlineMode &&
                isNetworkAvailableProvider() &&
                selectedChartIdFlow.value != GLOBAL_CHART_ID
            ) {
                if (prewarmDelayMs > 0L) delay(prewarmDelayMs)
                if (!settingsFlow.value.offlineMode && isNetworkAvailableProvider()) {
                    val globalRaw = stageSemaphore.withPermit {
                        runCatching { fetchChart(GLOBAL_CHART_ID, forceRefresh || !isChartFresh(GLOBAL_CHART_ID)) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrDefault(emptyList())
                    }
                    if (globalRaw.isNotEmpty()) {
                        val normGlobal = withContext(Dispatchers.Default) {
                            val n = MusicApiService.normalizeItemsPlayability(globalRaw, enabledIds)
                            registerPlayableStreams(n)
                            n
                        }
                        if (normGlobal.isNotEmpty()) {
                            markChartRefreshed(GLOBAL_CHART_ID)
                            trendingCharts.update { charts ->
                                charts.map { chart ->
                                    if (chart.id == GLOBAL_CHART_ID) chart.copy(tracks = normGlobal) else chart
                                }
                            }
                        }
                    }
                }
            }

            if (refreshPersonalized && !settingsFlow.value.offlineMode && isNetworkAvailableProvider()) {
                runCatching { onRefreshPersonalizedPool(forceRefresh) }
                    .onSuccess { markChartRefreshed(SECTION_PERSONALIZED) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("HomeDiscoveryCoord", "refreshHomeDiscovery failed: ${e.message}")
        } finally {
            isChartsLoading.value = false
            isRefreshingHome.value = false
        }
    }

    private data class StageOneResult(
        val normalizedIndia: List<SearchResultItem>,
        val convertedIndia: List<DownloadedTrack>,
        val normalizedFeatured: List<SearchResultItem>,
        val convertedFeatured: List<DownloadedTrack>,
        val derivedSuggestions: List<String>
    )
}
