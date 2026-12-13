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
    private val dayKeyProvider: () -> String = { currentLocalDayKey(System.currentTimeMillis()) },
    private val onRefreshPersonalizedPool: suspend (Boolean) -> Unit = {}
) {
    private val discoveryMutex = Mutex()
    private val chartRefreshedDayKeys = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var activeJob: Job? = null

    companion object {
        private const val PREF_LAST_TRENDING_REFRESH = "last_trending_refresh"
        private const val PREF_LAST_TRENDING_DAY_KEY = "last_trending_day_key"
        private const val REFRESH_TTL_MS = 12L * 3600L * 1000L

        internal fun currentLocalDayKey(epochMs: Long): String {
            val cal = java.util.Calendar.getInstance()
            cal.timeInMillis = epochMs
            return com.anuj.obsidian.util.formatIsoDateYmd(
                year = cal.get(java.util.Calendar.YEAR),
                month1Based = cal.get(java.util.Calendar.MONTH) + 1,
                day = cal.get(java.util.Calendar.DAY_OF_MONTH)
            )
        }
    }

    fun isChartFreshToday(chartId: String): Boolean {
        val todayKey = dayKeyProvider()
        return chartRefreshedDayKeys[chartId] == todayKey
    }

    fun markChartRefreshedToday(chartId: String) {
        chartRefreshedDayKeys[chartId] = dayKeyProvider()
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

                val prefs = uiPrefsProvider()
                val lastRefresh = prefs.getLong(PREF_LAST_TRENDING_REFRESH, 0L)
                val lastDayKey = prefs.getString(PREF_LAST_TRENDING_DAY_KEY, "") ?: ""
                val now = clockProvider()
                val todayKey = dayKeyProvider()
                val isDayRollover = lastDayKey != todayKey
                val isTtlExpired = (now - lastRefresh) >= REFRESH_TTL_MS
                val hasLoadedData = trendingInIndia.value.isNotEmpty() ||
                    featuredThisWeek.value.isNotEmpty() ||
                    trendingCharts.value.any { it.tracks.isNotEmpty() }

                if (!forceRefresh && hasLoadedData && !isDayRollover && !isTtlExpired) {
                    isRefreshingHome.value = false
                    isChartsLoading.value = false
                    return@withLock null
                }

                // Bypass memory and HTTP disk caches when forced OR when a new calendar day / TTL rollover occurs.
                val effectiveForceNetwork = forceRefresh || isDayRollover || isTtlExpired
                if (effectiveForceNetwork) {
                    chartRefreshedDayKeys.clear()
                }

                val launched = scope.launch(Dispatchers.IO) {
                    executeProgressiveDiscovery(
                        forceRefresh = effectiveForceNetwork,
                        prefs = prefs,
                        todayKey = todayKey,
                        startedAtMs = now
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
        prefs: SharedPreferences,
        todayKey: String,
        startedAtMs: Long
    ) {
        isRefreshingHome.value = true
        isChartsLoading.value = true
        var didFetchFreshData = false

        val tier = DevicePerformanceManager.getDeviceTier(null)
        val isPotatoOrLow = tier <= DevicePerformanceTier.LOW || DevicePerformanceManager.runtimeThrottleLevel > 0
        val concurrencyLimit = if (isPotatoOrLow) 2 else 3
        val stageSemaphore = Semaphore(permits = concurrencyLimit)

        try {
            val enabledIds = MusicApiService.getEnabledExtensionIds()

            // STAGE 1: Visible above-the-fold feeds (India Trending + Featured This Week)
            // Executed with bounded concurrency; normalized & stream-registered OFF the Main thread.
            val (resolvedIndia, resolvedFeatured) = supervisorScope {
                val indiaDef = async {
                    stageSemaphore.withPermit {
                        runCatching { fetchIndiaTrending(forceRefresh) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrDefault(emptyList())
                    }
                }
                val featuredDef = async {
                    stageSemaphore.withPermit {
                        runCatching { fetchFeatured(forceRefresh) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrDefault(emptyList())
                    }
                }
                indiaDef.await() to featuredDef.await()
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
                didFetchFreshData = true
                chartRefreshedDayKeys["india_top_50"] = todayKey
                trendingInIndia.value = normalizedIndia.take(16)
                if (onlineDailyMixFallback.value.isEmpty() && convertedIndia.isNotEmpty()) {
                    onlineDailyMixFallback.value = convertedIndia.take(10)
                }
                trendingCharts.update { charts ->
                    charts.map { chart ->
                        if (chart.id == "india_top_50") chart.copy(tracks = normalizedIndia) else chart
                    }
                }
            }
            if (normalizedFeatured.isNotEmpty()) {
                didFetchFreshData = true
                featuredThisWeek.value = normalizedFeatured.take(12)
                if (convertedFeatured.isNotEmpty()) {
                    onlineDailyMixFallback.update { current ->
                        (convertedFeatured.take(6) + current).distinctBy { t -> t.id }.take(12)
                    }
                }
                if (normalizedIndia.isEmpty()) {
                    chartRefreshedDayKeys["india_top_50"] = todayKey
                    trendingCharts.update { charts ->
                        charts.map { chart ->
                            if (chart.id == "india_top_50") chart.copy(tracks = normalizedFeatured) else chart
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
            if (activeChartId == "india_top_50" && (normalizedIndia.isNotEmpty() || normalizedFeatured.isNotEmpty())) {
                isChartsLoading.value = false
            }

            // Cooperative pause before Stage 2 so Compose finishes laying out Stage 1 frames smoothly
            delay(if (isPotatoOrLow) 550L else 220L)
            if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) return

            // STAGE 2: Currently selected non-India chart (on-demand for others)
            val chartToLoad = selectedChartIdFlow.value
            val activeChartTracks = if (chartToLoad == "india_top_50") {
                emptyList()
            } else {
                stageSemaphore.withPermit {
                    runCatching { fetchChart(chartToLoad, forceRefresh) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                }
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
                didFetchFreshData = true
                val chartToUpdate = selectedChartIdFlow.value
                chartRefreshedDayKeys[chartToUpdate] = todayKey
                trendingCharts.update { charts ->
                    charts.map { chart ->
                        if (chart.id == chartToUpdate) chart.copy(tracks = normalizedActiveChart) else chart
                    }
                }
            }

            // On non-potato devices only, gently pre-warm Global Top 50 after an idle yield
            // (other charts load on demand in selectChart() with per-endpoint caching).
            if (!isPotatoOrLow &&
                !settingsFlow.value.offlineMode &&
                isNetworkAvailableProvider() &&
                selectedChartIdFlow.value != "global_top_50"
            ) {
                delay(750L)
                if (!settingsFlow.value.offlineMode && isNetworkAvailableProvider()) {
                    val globalRaw = stageSemaphore.withPermit {
                        runCatching { fetchChart("global_top_50", forceRefresh) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrDefault(emptyList())
                    }
                    if (globalRaw.isNotEmpty()) {
                        val normGlobal = withContext(Dispatchers.Default) {
                            val n = MusicApiService.normalizeItemsPlayability(globalRaw, enabledIds)
                            registerPlayableStreams(n)
                            n
                        }
                        didFetchFreshData = true
                        chartRefreshedDayKeys["global_top_50"] = todayKey
                        trendingCharts.update { charts ->
                            charts.map { chart ->
                                if (chart.id == "global_top_50") chart.copy(tracks = normGlobal) else chart
                            }
                        }
                    }
                }
            }

            if (!settingsFlow.value.offlineMode && isNetworkAvailableProvider()) {
                runCatching { onRefreshPersonalizedPool(forceRefresh) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("HomeDiscoveryCoord", "refreshHomeDiscovery failed: ${e.message}")
        } finally {
            if (didFetchFreshData) {
                prefs.edit()
                    .putLong(PREF_LAST_TRENDING_REFRESH, startedAtMs)
                    .putString(PREF_LAST_TRENDING_DAY_KEY, todayKey)
                    .apply()
            }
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
