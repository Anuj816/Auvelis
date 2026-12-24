package com.anuj.obsidian

import com.anuj.obsidian.data.repository.PlayEventRecord
import com.anuj.obsidian.data.repository.aggregateListeningEvents
import com.anuj.obsidian.data.repository.buildListeningHabitSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure JVM tests for Wrapped aggregation, song identity and local-day boundaries.
 */
class ListeningAggregationTest {

    private val tz: TimeZone = TimeZone.getTimeZone("Asia/Taipei")

    private fun calendar(): Calendar = Calendar.getInstance(tz)

    private fun event(
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        timestamp: Long = 0L,
        hour: Int = 20,
        durationMs: Long = 180_000L
    ) = PlayEventRecord(
        trackId = 1L,
        title = title,
        artist = artist,
        album = album,
        genre = "Genre",
        durationMs = durationMs,
        isLossless = false,
        hour = hour,
        timestamp = timestamp
    )

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(tz)
        cal.clear()
        cal.set(year, month - 1, day, hour, minute, 0)
        return cal.timeInMillis
    }

    @Test
    fun featCreditMergesIntoOneSong() {
        val aggregates = aggregateListeningEvents(
            listOf(
                event("Song (feat. Guest)", artist = "Artist A"),
                event("Song", artist = "Artist A"),
                event("Song [ft. Other]", artist = "Artist A feat. Other")
            ),
            sinceTimestampMs = 0L,
            cal = calendar()
        )

        assertEquals(1, aggregates.topTracks.size)
        assertEquals(3, aggregates.topTracks[0].playCount)
        assertEquals("Song (feat. Guest)", aggregates.topTracks[0].title)
        assertEquals(1, aggregates.topArtists.size)
        assertEquals("Artist A" to 3, aggregates.topArtists[0])
    }

    @Test
    fun sameTitleDifferentArtistStaysSeparate() {
        val aggregates = aggregateListeningEvents(
            listOf(
                event("Intro", artist = "Alpha"),
                event("Intro", artist = "Beta"),
                event("Intro", artist = "Alpha")
            ),
            sinceTimestampMs = 0L,
            cal = calendar()
        )

        assertEquals(2, aggregates.topTracks.size)
        assertEquals("Intro", aggregates.topTracks[0].title)
        assertEquals(2, aggregates.topTracks[0].playCount)
        assertEquals(2, aggregates.uniqueArtistsCount)
    }

    @Test
    fun remasterTagMergesButLiveVariantDoesNot() {
        val aggregates = aggregateListeningEvents(
            listOf(
                event("Song (Remastered 2011)"),
                event("Song"),
                event("Song (Live)")
            ),
            sinceTimestampMs = 0L,
            cal = calendar()
        )

        assertEquals(2, aggregates.topTracks.size)
        assertEquals(2, aggregates.topTracks[0].playCount)
    }

    @Test
    fun sinceFilterIsInclusive() {
        val aggregates = aggregateListeningEvents(
            listOf(
                event("Old", timestamp = 1_000L),
                event("Edge", timestamp = 2_000L),
                event("New", timestamp = 3_000L)
            ),
            sinceTimestampMs = 2_000L,
            cal = calendar()
        )

        assertEquals(2, aggregates.matchingEventCount)
        assertEquals(listOf("Edge", "New"), aggregates.topTracks.map { it.title })
    }

    @Test
    fun hourIsDerivedFromTimestampInLocalTimeNotStoredHour() {
        val ts = millis(2024, 1, 1, 23, 30)
        val aggregates = aggregateListeningEvents(
            listOf(event("Late", timestamp = ts, hour = 0)),
            sinceTimestampMs = 0L,
            cal = calendar()
        )

        assertEquals(1, aggregates.hourly[23])
        assertEquals(0, aggregates.hourly[0])
    }

    @Test
    fun legacyEventWithoutTimestampFallsBackToStoredHour() {
        val aggregates = aggregateListeningEvents(
            listOf(event("Legacy", timestamp = 0L, hour = 6)),
            sinceTimestampMs = 0L,
            cal = calendar()
        )

        assertEquals(1, aggregates.hourly[6])
    }

    @Test
    fun streakSurvivesMidnightAndLeapDay() {
        // Today is 2024-03-01 (the day after a leap day), played on Feb 27, 28 and 29.
        val now = millis(2024, 3, 1, 10, 0)
        val events = listOf(
            event("D27", timestamp = millis(2024, 2, 27, 20, 0)),
            event("D28", timestamp = millis(2024, 2, 28, 20, 0)),
            event("D29", timestamp = millis(2024, 2, 29, 20, 0))
        )

        val snapshot = buildListeningHabitSnapshot(events, now, calendar())
        assertEquals(3, snapshot.currentStreakDays)
        assertEquals(3, snapshot.listeningDaysLast30)
        assertEquals(3, snapshot.playsLast30Days)
        // 14-day strip, oldest first: Feb 29 is two days before today -> index 12.
        assertEquals(1, snapshot.dailyPlaysLast14[12])
        assertEquals(0, snapshot.dailyPlaysLast14[13])
    }

    @Test
    fun midnightBoundarySplitsTwoDaysAndKeepsStreak() {
        val now = millis(2024, 3, 2, 0, 30)
        val events = listOf(
            event("Just before midnight", timestamp = millis(2024, 3, 1, 23, 59)),
            event("Just after midnight", timestamp = millis(2024, 3, 2, 0, 10))
        )

        val snapshot = buildListeningHabitSnapshot(events, now, calendar())
        assertEquals(2, snapshot.currentStreakDays)
        assertEquals(2, snapshot.listeningDaysLast30)
        assertEquals(1, snapshot.dailyPlaysLast14[13])
        assertEquals(1, snapshot.dailyPlaysLast14[12])
    }

    @Test
    fun thirtyDayWindowIsCalendarBasedNotTwentyNineHours() {
        val now = millis(2024, 3, 1, 10, 0)
        // 2024 is a leap year: the 30-day calendar window ending Mar 1 starts Feb 1.
        val events = listOf(
            event("Inside", timestamp = millis(2024, 2, 1, 0, 30)),
            event("Outside", timestamp = millis(2024, 1, 31, 23, 30))
        )

        val snapshot = buildListeningHabitSnapshot(events, now, calendar())
        assertEquals(1, snapshot.playsLast30Days)
        assertEquals(1, snapshot.listeningDaysLast30)
    }

    @Test
    fun untimedLegacyEventsDoNotInventDays() {
        val now = millis(2024, 3, 1, 10, 0)
        val snapshot = buildListeningHabitSnapshot(
            listOf(event("Legacy", timestamp = 0L)),
            now,
            calendar()
        )
        assertEquals(0, snapshot.currentStreakDays)
        assertEquals(0, snapshot.playsLast30Days)
        assertTrue(snapshot.dailyPlaysLast14.all { it == 0 })
    }
}
