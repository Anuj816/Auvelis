package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.ui.viewmodel.HomeDiscoveryCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private fun chartTrack(id: String, title: String): SearchResultItem = SearchResultItem(
    id = id,
    title = title,
    artist = "Live Artist",
    album = "Chart Album",
    durationSeconds = 200,
    coverUrl = "",
    bitDepth = "16-bit",
    sampleRate = "44.1 kHz",
    provider = "JioSaavn",
    streamUrl = "https://example.com/$id.mp4"
)

/**
 * Timestamp-based chart freshness: a chart is refreshed when its own last successful refresh is
 * older than 60 min, when selected stale, or when explicitly forced. Failures never advance it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TrendingChartsRefreshTest {

    private class Fixture(context: Context, sharedPrefs: android.content.SharedPreferences? = null) {
        val prefs = sharedPrefs
            ?: context.getSharedPreferences("test_charts_refresh_${System.nanoTime()}", Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsFlow = MutableStateFlow(AppSettings(offlineMode = false))
        val selectedChartId = MutableStateFlow(HomeDiscoveryCoordinator.INDIA_CHART_ID)
        val queryFlow = MutableStateFlow("")
        val indiaFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val featuredFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val dailyMixFlow = MutableStateFlow<List<DownloadedTrack>>(emptyList())
        val chartsFlow = MutableStateFlow(
            listOf(
                TrendingChart(HomeDiscoveryCoordinator.INDIA_CHART_ID, "Trending India", "Live India", coverUrl = "", provider = "Auvelis"),
                TrendingChart(HomeDiscoveryCoordinator.GLOBAL_CHART_ID, "Global Top 50", "Live Global", coverUrl = "", provider = "Auvelis"),
                TrendingChart("viral_hits", "Viral Hits", "Live Viral", coverUrl = "", provider = "Auvelis")
            )
        )
        val suggestionsFlow = MutableStateFlow<List<String>>(emptyList())
        val isRefreshing = MutableStateFlow(false)
        val isChartsLoading = MutableStateFlow(false)

        val clockMs = AtomicLong(1_765_000_000_000L)
        val indiaCalls = AtomicInteger(0)
        val featuredCalls = AtomicInteger(0)
        val chartCalls = ConcurrentHashMap<String, AtomicInteger>()
        val lastIndiaForceFlag = AtomicBoolean(false)

        @Volatile
        var indiaResult: suspend () -> List<SearchResultItem> = { listOf(chartTrack("in_1", "India Hit")) }

        @Volatile
        var featuredResult: () -> List<SearchResultItem> = { listOf(chartTrack("feat_1", "Featured Hit")) }

        @Volatile
        var chartResult: suspend (String) -> List<SearchResultItem> = { id ->
            listOf(chartTrack("${id}_1", "Chart $id Hit"))
        }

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
            fetchIndiaTrending = { force ->
                indiaCalls.incrementAndGet()
                lastIndiaForceFlag.set(force)
                indiaResult()
            },
            fetchFeatured = { featuredCalls.incrementAndGet(); featuredResult() },
            fetchChart = { id, _ ->
                chartCalls.getOrPut(id) { AtomicInteger() }.incrementAndGet()
                chartResult(id)
            },
            isNetworkAvailableProvider = { true },
            clockProvider = { clockMs.get() },
            stageDelayMs = 0L,
            prewarmDelayMs = 0L
        )

        fun advanceMinutes(minutes: Long) {
            clockMs.addAndGet(minutes * 60_000L)
        }

        fun chartCallCount(id: String): Int = chartCalls[id]?.get() ?: 0

        fun close() {
            scope.cancel()
        }
    }

    @Test
    fun firstLaunch_refreshesAndStampsPerChartTimestamps() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            assertFalse(fixture.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID))
            assertNull(fixture.coordinator.lastRefreshMs(HomeDiscoveryCoordinator.INDIA_CHART_ID))

            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals(1, fixture.indiaCalls.get())
            assertEquals(1, fixture.featuredCalls.get())
            assertTrue(fixture.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID))
            assertTrue(fixture.coordinator.isChartFresh(HomeDiscoveryCoordinator.SECTION_FEATURED))
            assertEquals(
                fixture.clockMs.get(),
                fixture.coordinator.lastRefreshMs(HomeDiscoveryCoordinator.INDIA_CHART_ID)!!
            )
            assertNotNull(fixture.coordinator.lastUpdatedAt.value[HomeDiscoveryCoordinator.INDIA_CHART_ID])
        } finally {
            fixture.close()
        }
    }

    @Test
    fun homeAfter30Minutes_servesCachedChartsWithoutRefetching() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            fixture.advanceMinutes(30)
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals(1, fixture.indiaCalls.get())
            assertEquals(1, fixture.featuredCalls.get())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun homeAfter60Minutes_refreshesWithoutForcingHttpCacheBypass() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            fixture.advanceMinutes(61)
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals(2, fixture.indiaCalls.get())
            assertEquals(2, fixture.featuredCalls.get())
            assertFalse("TTL refresh must honour the 15-min HTTP cache minimum", fixture.lastIndiaForceFlag.get())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun staleSectionDoesNotForceOtherSectionsToRefresh() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            fixture.advanceMinutes(59)
            fixture.coordinator.markChartRefreshed(HomeDiscoveryCoordinator.SECTION_FEATURED)
            fixture.advanceMinutes(2)
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals("India is 61 min old and must refresh", 2, fixture.indiaCalls.get())
            assertEquals("Featured is 2 min old and must be skipped", 1, fixture.featuredCalls.get())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun manualPullToRefresh_forcesNetworkEvenWhenFresh() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            fixture.advanceMinutes(5)
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = true).join()

            assertEquals(2, fixture.indiaCalls.get())
            assertTrue(fixture.lastIndiaForceFlag.get())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun networkFailure_neverAdvancesLastSuccessfulTimestamp_andNextAttemptRecovers() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            val firstSuccessMs = fixture.coordinator.lastRefreshMs(HomeDiscoveryCoordinator.INDIA_CHART_ID)!!

            fixture.advanceMinutes(61)
            fixture.indiaResult = { emptyList() }
            fixture.featuredResult = { emptyList() }
            fixture.chartResult = { emptyList() }
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals(firstSuccessMs, fixture.coordinator.lastRefreshMs(HomeDiscoveryCoordinator.INDIA_CHART_ID))
            assertFalse(fixture.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID))

            fixture.indiaResult = { listOf(chartTrack("in_recovered", "Recovered Hit")) }
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            assertEquals("Recovered Hit", fixture.indiaFlow.value.first().title)
            assertTrue(fixture.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun selectedChartRefreshed20MinutesAgo_isNotRefetched() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.selectedChartId.value = "viral_hits"
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals(1, fixture.chartCallCount("viral_hits"))

            fixture.advanceMinutes(20)
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals(1, fixture.chartCallCount("viral_hits"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun selectedChartRefreshed90MinutesAgo_keepsOldTracksVisibleWhileRefreshing() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            fixture.selectedChartId.value = "viral_hits"
            fixture.coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            val oldTitle = fixture.chartsFlow.value.first { it.id == "viral_hits" }.tracks.first().title

            fixture.advanceMinutes(90)
            val gate = CompletableDeferred<Unit>()
            fixture.chartResult = { id ->
                gate.await()
                listOf(chartTrack("${id}_v2", "Refreshed $id"))
            }
            val refreshJob = fixture.coordinator.refreshHomeDiscovery(forceRefresh = false)
            delay(1_000L)

            assertEquals(
                "Old tracks must stay visible while the stale chart revalidates",
                oldTitle,
                fixture.chartsFlow.value.first { it.id == "viral_hits" }.tracks.first().title
            )
            assertEquals(2, fixture.chartCallCount("viral_hits"))

            gate.complete(Unit)
            refreshJob.join()
            assertEquals(
                "Refreshed viral_hits",
                fixture.chartsFlow.value.first { it.id == "viral_hits" }.tracks.first().title
            )
        } finally {
            fixture.close()
        }
    }

    @Test
    fun timestampsPersistAcrossCoordinatorRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = Fixture(context)
        try {
            first.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            // Fresh instance (process restart) restores the per-chart timestamps from prefs.
            val second = Fixture(context, first.prefs)
            second.clockMs.set(first.clockMs.get())
            try {
                assertTrue(
                    "A restarted coordinator must restore per-chart timestamps from prefs",
                    second.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID)
                )
            } finally {
                second.close()
            }
        } finally {
            first.close()
        }
    }

    @Test
    fun freshPersistedTimestampWithoutInMemoryTracks_stillRefreshesAfterRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = Fixture(context)
        try {
            first.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

            // Process restart: timestamps are restored from prefs, but the chart tracks they
            // describe were only ever held in memory.
            val second = Fixture(context, first.prefs)
            try {
                assertTrue(second.coordinator.isChartFresh(HomeDiscoveryCoordinator.INDIA_CHART_ID))

                second.coordinator.refreshHomeDiscovery(forceRefresh = false).join()

                assertEquals(
                    "A fresh persisted timestamp must not suppress the first fetch after restart",
                    1,
                    second.indiaCalls.get()
                )
                assertEquals(1, second.featuredCalls.get())
            } finally {
                second.close()
            }
        } finally {
            first.close()
        }
    }

    @Test
    fun simultaneousRefreshCalls_executeUpstreamOnce() = runBlocking {
        val fixture = Fixture(ApplicationProvider.getApplicationContext())
        try {
            val gate = CompletableDeferred<Unit>()
            fixture.indiaResult = {
                gate.await()
                listOf(chartTrack("in_gate", "Gated Hit"))
            }

            val first = fixture.coordinator.refreshHomeDiscovery(forceRefresh = false)
            delay(100L)
            val second = fixture.coordinator.refreshHomeDiscovery(forceRefresh = false)
            delay(100L)
            gate.complete(Unit)
            first.join()
            second.join()

            assertEquals(1, fixture.indiaCalls.get())
        } finally {
            fixture.close()
        }
    }
}
