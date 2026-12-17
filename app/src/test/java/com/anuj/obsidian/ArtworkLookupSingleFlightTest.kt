package com.anuj.obsidian

import com.anuj.obsidian.data.local.FastAlbumArtOnlineAndFallbackHelper
import com.anuj.obsidian.data.local.OnlineCoverLookupSingleFlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ArtworkLookupSingleFlightTest {

    @Test
    fun concurrentLookupsForSameKeyShareOneLeaderCall() {
        val singleFlight = OnlineCoverLookupSingleFlight(waitMs = 2000L)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val leaderResult = AtomicReference<String>()
        val followerResult = AtomicReference<String>()

        val leader = Thread {
            leaderResult.set(singleFlight.joinOrLead("same key", waitIfBusy = true) {
                calls.incrementAndGet()
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                "https://img.example/art.jpg"
            })
        }
        leader.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))

        val follower = Thread {
            followerResult.set(singleFlight.joinOrLead("same key", waitIfBusy = true) {
                calls.incrementAndGet()
                "https://img.example/other.jpg"
            })
        }
        follower.start()
        val stateDeadline = System.currentTimeMillis() + 2000L
        while (follower.state != Thread.State.TIMED_WAITING && follower.state != Thread.State.WAITING &&
            System.currentTimeMillis() < stateDeadline
        ) {
            Thread.sleep(5)
        }

        assertEquals(
            FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL,
            singleFlight.joinOrLead("same key", waitIfBusy = false) {
                calls.incrementAndGet()
                "https://img.example/non-waiter.jpg"
            }
        )

        release.countDown()
        leader.join(2000L)
        follower.join(2000L)

        assertEquals("https://img.example/art.jpg", leaderResult.get())
        assertEquals("https://img.example/art.jpg", followerResult.get())
        assertEquals(1, calls.get())
    }

    @Test
    fun waiterReturnsBusyWhenLeaderExceedsWaitWindowAndMapClearsAfterward() {
        val singleFlight = OnlineCoverLookupSingleFlight(waitMs = 30L)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val leader = Thread {
            singleFlight.joinOrLead("slow key", waitIfBusy = true) {
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                "https://img.example/slow.jpg"
            }
        }
        leader.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertEquals(
            FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL,
            singleFlight.joinOrLead("slow key", waitIfBusy = true) { "unused" }
        )
        release.countDown()
        leader.join(2000L)
        assertEquals("https://img.example/fresh.jpg", singleFlight.joinOrLead("slow key", waitIfBusy = true) { "https://img.example/fresh.jpg" })
    }
}
