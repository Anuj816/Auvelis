package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import com.anuj.obsidian.ui.viewmodel.HomeDiscoveryCoordinator
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.NetworkReachabilityObserver
import com.anuj.obsidian.util.NetworkReachabilityState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OnlineLagAndResponsivenessTest {

    @After
    fun tearDown() {
        ObsidianHttpClient.isAppOfflineMode = false
        NetworkReachabilityObserver.resetForTesting()
    }

    @Test
    fun networkReachabilityObserver_deduplicatesIdenticalProfilesAndDebouncesRapidToggles() = runBlocking {
        val initialOffline = NetworkReachabilityState(
            isConnected = false,
            isValidated = false,
            transportType = "NONE",
            lastUpdatedEpochMs = 1000L
        )
        NetworkReachabilityObserver.resetForTesting(initialState = initialOffline, debounceMs = 140L)

        val emissions = mutableListOf<NetworkReachabilityState>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            NetworkReachabilityObserver.debouncedReachabilityState.collect { emissions.add(it) }
        }
        try {
            assertEquals(1, emissions.size)
            assertFalse(emissions.last().hasActiveInternet)

            // Rapid Wi-Fi -> Lost -> Cellular -> Wi-Fi handoff storm within 140ms debounce window
            NetworkReachabilityObserver.publishStateForTesting(
                NetworkReachabilityState(isConnected = true, isValidated = true, transportType = "WIFI", lastUpdatedEpochMs = 1010L),
                "onAvailable"
            )
            delay(25L)
            NetworkReachabilityObserver.publishStateForTesting(
                NetworkReachabilityState(isConnected = false, isValidated = false, transportType = "NONE", lastUpdatedEpochMs = 1035L),
                "onLost"
            )
            delay(25L)
            NetworkReachabilityObserver.publishStateForTesting(
                NetworkReachabilityState(isConnected = true, isValidated = true, transportType = "CELLULAR", isMetered = true, lastUpdatedEpochMs = 1060L),
                "onAvailable"
            )
            delay(25L)
            NetworkReachabilityObserver.publishStateForTesting(
                NetworkReachabilityState(isConnected = true, isValidated = true, transportType = "WIFI", isMetered = false, lastUpdatedEpochMs = 1085L),
                "onCapabilitiesChanged"
            )

            // Wait past debounce window
            delay(240L)

            // Only ONE coalesced transition should have emitted after initial offline state
            assertEquals("Rapid toggles should coalesce into 1 debounced transition", 2, emissions.size)
            assertEquals("WIFI", emissions.last().transportType)
            assertTrue(emissions.last().hasActiveInternet)

            // Repeated identical Wi-Fi capability callbacks with newer timestamps must be ignored completely
            repeat(10) { idx ->
                NetworkReachabilityObserver.publishStateForTesting(
                    NetworkReachabilityState(
                        isConnected = true,
                        isValidated = true,
                        transportType = "WIFI",
                        isMetered = false,
                        lastUpdatedEpochMs = 2000L + idx * 100L
                    ),
                    "onCapabilitiesChanged"
                )
            }
            delay(200L)
            assertEquals("Semantically identical RSSI/capability updates must emit 0 times", 2, emissions.size)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun homeDiscoveryCoordinator_singleFlightMutexDeduplicatesConcurrentCallsAndRespectsOfflineModeAndTtl() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_home_discovery_${System.nanoTime()}", Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val settingsFlow = MutableStateFlow(AppSettings(offlineMode = false))
        val selectedChartId = MutableStateFlow("india_top_50")
        val queryFlow = MutableStateFlow("")
        val indiaFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val featuredFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val dailyMixFlow = MutableStateFlow<List<DownloadedTrack>>(emptyList())
        val chartsFlow = MutableStateFlow(
            listOf(
                TrendingChart("india_top_50", "India Top 50", "Top in India", coverUrl = "", provider = "JioSaavn"),
                TrendingChart("global_top_50", "Global Top 50", "Top Global", coverUrl = "", provider = "Deezer")
            )
        )
        val suggestionsFlow = MutableStateFlow<List<String>>(emptyList())
        val isRefreshing = MutableStateFlow(false)
        val isChartsLoading = MutableStateFlow(false)

        val indiaFetchCount = AtomicInteger(0)
        val featuredFetchCount = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val sampleItem = SearchResultItem(
            id = "track_1",
            title = "Midnight Echo",
            artist = "Obsidian Artist",
            album = "Single",
            durationSeconds = 210,
            coverUrl = "",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "JioSaavn",
            streamUrl = "https://example.com/audio.mp4"
        )

        val coordinator = HomeDiscoveryCoordinator(
            scope = scope,
            uiPrefsProvider = { prefs },
            settingsFlow = settingsFlow,
            selectedChartIdFlow = selectedChartId,
            urlOrSearchQueryFlow = queryFlow,
            trendingInIndia = indiaFlow,
            featuredThisWeek = featuredFlow,
            onlineDailyMixFallback = dailyMixFlow,
            trendingCharts = chartsFlow,
            onlineSearchSuggestions = suggestionsFlow,
            isRefreshingHome = isRefreshing,
            isChartsLoading = isChartsLoading,
            onDefaultSuggestionsUpdated = {},
            registerPlayableStreams = { emptyList() },
            fetchIndiaTrending = {
                indiaFetchCount.incrementAndGet()
                gate.await()
                listOf(sampleItem)
            },
            fetchFeatured = {
                featuredFetchCount.incrementAndGet()
                gate.await()
                listOf(sampleItem.copy(id = "track_2", title = "Dawn Horizon"))
            },
            fetchChart = { _, _ -> emptyList() },
            isNetworkAvailableProvider = { true }
        )

        try {
            // 1. Fire 5 concurrent non-forced refreshes -> single-flight Mutex must execute upstream ONCE
            val jobs = (1..5).map { coordinator.refreshHomeDiscovery(forceRefresh = false) }
            delay(80L)
            gate.complete(Unit)
            jobs.joinAll()

            assertEquals("Single-flight must execute India fetch exactly once", 1, indiaFetchCount.get())
            assertEquals("Single-flight must execute Featured fetch exactly once", 1, featuredFetchCount.get())
            assertEquals(1, indiaFlow.value.size)
            assertEquals(1, featuredFlow.value.size)

            // 2. Subsequent non-forced call within 12h TTL must hit cache with 0 network calls
            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals("TTL cache should prevent redundant refresh", 1, indiaFetchCount.get())

            // 3. Offline mode must block discovery even when physical internet is available
            settingsFlow.value = AppSettings(offlineMode = true)
            coordinator.refreshHomeDiscovery(forceRefresh = true).join()
            assertEquals("offlineMode=true must never trigger network fetch", 1, indiaFetchCount.get())
            assertFalse(isRefreshing.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun obsidianHttpClient_boundsConcurrencyByDeviceTierAndHonorsAppOfflineMode() {
        ObsidianHttpClient.applyDeviceTierLimits(DevicePerformanceTier.POTATO)
        assertEquals(8, ObsidianHttpClient.sharedDispatcher.maxRequests)
        assertEquals(3, ObsidianHttpClient.sharedDispatcher.maxRequestsPerHost)

        ObsidianHttpClient.applyDeviceTierLimits(DevicePerformanceTier.LOW)
        assertEquals(12, ObsidianHttpClient.sharedDispatcher.maxRequests)
        assertEquals(4, ObsidianHttpClient.sharedDispatcher.maxRequestsPerHost)

        ObsidianHttpClient.applyDeviceTierLimits(DevicePerformanceTier.BALANCED)
        assertEquals(16, ObsidianHttpClient.sharedDispatcher.maxRequests)
        assertEquals(5, ObsidianHttpClient.sharedDispatcher.maxRequestsPerHost)

        ObsidianHttpClient.applyDeviceTierLimits(DevicePerformanceTier.HIGH)
        assertEquals(24, ObsidianHttpClient.sharedDispatcher.maxRequests)
        assertEquals(6, ObsidianHttpClient.sharedDispatcher.maxRequestsPerHost)

        // App offline mode must fast-fail public requests in <1ms even if network is online
        NetworkReachabilityObserver.resetForTesting(
            initialState = NetworkReachabilityState(isConnected = true, isValidated = true, transportType = "WIFI"),
            debounceMs = 0L
        )
        ObsidianHttpClient.isAppOfflineMode = true
        val req = Request.Builder().url("https://api.deezer.com/search?q=test").build()
        try {
            ObsidianHttpClient.baseClient.newCall(req).execute()
            fail("Expected OfflineFastFailException when isAppOfflineMode = true")
        } catch (e: ObsidianHttpClient.OfflineFastFailException) {
            assertTrue(e.message?.contains("api.deezer.com") == true)
        }
    }
}
