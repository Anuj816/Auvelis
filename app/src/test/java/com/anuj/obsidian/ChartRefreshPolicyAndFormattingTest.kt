package com.anuj.obsidian

import com.anuj.obsidian.ui.viewmodel.ChartRefreshPolicy
import com.anuj.obsidian.util.formatUpdatedAgo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartRefreshPolicyAndFormattingTest {

    @Test
    fun populatedChartRefreshed20MinutesAgo_isSkipped() {
        assertFalse(
            ChartRefreshPolicy.shouldFetch(
                existingTrackCount = 20,
                isFresh = true,
                offlineOrNoNetwork = false
            )
        )
    }

    @Test
    fun populatedChartRefreshed90MinutesAgo_isRefreshedEvenWithOldTracks() {
        assertTrue(
            ChartRefreshPolicy.shouldFetch(
                existingTrackCount = 20,
                isFresh = false,
                offlineOrNoNetwork = false
            )
        )
    }

    @Test
    fun emptyChart_isFetchedEvenWhenMarkedFresh() {
        assertTrue(
            ChartRefreshPolicy.shouldFetch(
                existingTrackCount = 0,
                isFresh = true,
                offlineOrNoNetwork = false
            )
        )
    }

    @Test
    fun offlineOrNoNetwork_neverFetches() {
        assertFalse(ChartRefreshPolicy.shouldFetch(0, isFresh = false, offlineOrNoNetwork = true))
        assertFalse(ChartRefreshPolicy.shouldFetch(20, isFresh = false, offlineOrNoNetwork = true))
    }

    @Test
    fun updatedAgoLabel_readsMinutesThenHours() {
        val now = 1_765_000_000_000L
        assertEquals("Updated just now", formatUpdatedAgo(now - 20_000L, now))
        assertEquals("Updated 1 minute ago", formatUpdatedAgo(now - 60_000L, now))
        assertEquals("Updated 12 minutes ago", formatUpdatedAgo(now - 12L * 60_000L, now))
        assertEquals("Updated 1 hour ago", formatUpdatedAgo(now - 60L * 60_000L, now))
        assertEquals("Updated 3 hours ago", formatUpdatedAgo(now - 3L * 60L * 60_000L, now))
    }
}
