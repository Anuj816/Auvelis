package com.anuj.obsidian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.TrendingChart
import com.anuj.obsidian.ui.viewmodel.HomeDiscoveryCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TrendingChartsDailyRefreshTest {

    private fun track(id: String, title: String): SearchResultItem = SearchResultItem(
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

    @Test
    fun calendarDayRollover_triggersForcedLiveNetworkRefreshAndInvalidatesOtherCharts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_daily_charts_${System.nanoTime()}", Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val settingsFlow = MutableStateFlow(AppSettings(offlineMode = false))
        val selectedChartId = MutableStateFlow("india_top_50")
        val queryFlow = MutableStateFlow("")
        val indiaFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val featuredFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val dailyMixFlow = MutableStateFlow<List<DownloadedTrack>>(emptyList())
        val chartsFlow = MutableStateFlow(
            listOf(
                TrendingChart("india_top_50", "Trending India", "Live India", coverUrl = "", provider = "Auvelis"),
                TrendingChart("global_top_50", "Global Top 50", "Live Global", coverUrl = "", provider = "Auvelis"),
                TrendingChart("viral_hits", "Viral Hits", "Live Viral", coverUrl = "", provider = "Auvelis")
            )
        )
        val suggestionsFlow = MutableStateFlow<List<String>>(emptyList())
        val isRefreshing = MutableStateFlow(false)
        val isChartsLoading = MutableStateFlow(false)

        val fakeClockMs = AtomicLong(1_765_000_000_000L)
        val fakeDayKey = AtomicReference("2026-12-06")
        val indiaCalls = AtomicInteger(0)
        val lastForceFlag = AtomicBoolean(false)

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
                val callNum = indiaCalls.incrementAndGet()
                lastForceFlag.set(force)
                listOf(track("in_$callNum", "Day $callNum Top Hit"))
            },
            fetchFeatured = { listOf(track("feat_1", "Featured Hit")) },
            fetchChart = { id, _ -> listOf(track("${id}_1", "Chart $id Hit")) },
            isNetworkAvailableProvider = { true },
            clockProvider = { fakeClockMs.get() },
            dayKeyProvider = { fakeDayKey.get() }
        )

        try {
            // Day 1 initial load
            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals(1, indiaCalls.get())
            assertEquals("Day 1 Top Hit", indiaFlow.value.first().title)
            assertTrue(coordinator.isChartFreshToday("india_top_50"))

            // Mark viral_hits fresh on Day 1
            coordinator.markChartRefreshedToday("viral_hits")
            assertTrue(coordinator.isChartFreshToday("viral_hits"))

            // Same day, 2 hours later -> cached, no redundant network hit
            fakeClockMs.addAndGet(2L * 3600L * 1000L)
            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals(1, indiaCalls.get())

            // Next calendar day (even only 2 hours later across midnight!) -> MUST auto-refresh with force=true!
            fakeClockMs.addAndGet(2L * 3600L * 1000L)
            fakeDayKey.set("2026-12-07")
            assertFalse("Yesterday's viral_hits chart must be marked stale on new day", coordinator.isChartFreshToday("viral_hits"))

            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals("Day rollover must trigger automatic live refresh", 2, indiaCalls.get())
            assertTrue("Day rollover must force-bypass HTTP/memory caches", lastForceFlag.get())
            assertEquals("Day 2 Top Hit", indiaFlow.value.first().title)
            assertTrue(coordinator.isChartFreshToday("india_top_50"))
            assertFalse("Unfetched chart stays stale until selected", coordinator.isChartFreshToday("viral_hits"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun failedEmptyFetch_doesNotStampDayKeySoNextRetryRecoversAutomatically() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_daily_retry_${System.nanoTime()}", Context.MODE_PRIVATE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val settingsFlow = MutableStateFlow(AppSettings(offlineMode = false))
        val selectedChartId = MutableStateFlow("india_top_50")
        val queryFlow = MutableStateFlow("")
        val indiaFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val featuredFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
        val dailyMixFlow = MutableStateFlow<List<DownloadedTrack>>(emptyList())
        val chartsFlow = MutableStateFlow(
            listOf(TrendingChart("india_top_50", "Trending India", "Live India", coverUrl = "", provider = "Auvelis"))
        )
        val suggestionsFlow = MutableStateFlow<List<String>>(emptyList())
        val isRefreshing = MutableStateFlow(false)
        val isChartsLoading = MutableStateFlow(false)

        val attempt = AtomicInteger(0)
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
                if (attempt.incrementAndGet() == 1) emptyList() else listOf(track("ok_1", "Recovered Hit"))
            },
            fetchFeatured = { emptyList() },
            fetchChart = { _, _ -> emptyList() },
            isNetworkAvailableProvider = { true },
            clockProvider = { 1_765_000_000_000L },
            dayKeyProvider = { "2026-12-06" }
        )

        try {
            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertTrue(indiaFlow.value.isEmpty())
            assertFalse(coordinator.isChartFreshToday("india_top_50"))

            // Immediate retry succeeds because failed attempt did not stamp today's day key
            coordinator.refreshHomeDiscovery(forceRefresh = false).join()
            assertEquals("Recovered Hit", indiaFlow.value.first().title)
            assertTrue(coordinator.isChartFreshToday("india_top_50"))
        } finally {
            scope.cancel()
        }
    }
}
