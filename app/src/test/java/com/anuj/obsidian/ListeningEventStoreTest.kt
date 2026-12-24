package com.anuj.obsidian

import com.anuj.obsidian.data.repository.ListeningEventStore
import com.anuj.obsidian.data.repository.PlayEventRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the bounded play-event log: append/evict, round-trip and
 * corrupt-entry tolerance. No Android or Robolectric involved.
 */
class ListeningEventStoreTest {

    private fun event(title: String, timestamp: Long = 0L, artist: String = "Artist") = PlayEventRecord(
        trackId = timestamp,
        title = title,
        artist = artist,
        album = "Album",
        genre = "Genre",
        durationMs = 200_000L,
        isLossless = true,
        hour = 21,
        timestamp = timestamp
    )

    @Test
    fun appendAtCap_evictsOldestAndAlwaysKeepsNewest() {
        val existing = (1..5).map { event("T$it", timestamp = it.toLong()) }
        val out = ListeningEventStore.append(existing, event("New", timestamp = 6L), max = 5)

        assertEquals(5, out.size)
        assertEquals("T2", out.first().title)
        assertEquals("New", out.last().title)
        assertTrue(out.none { it.title == "T1" })
    }

    @Test
    fun appendBelowCap_keepsEverythingInOrder() {
        val existing = listOf(event("A"), event("B"))
        val out = ListeningEventStore.append(existing, event("C"), max = 5)
        assertEquals(listOf("A", "B", "C"), out.map { it.title })
    }

    @Test
    fun appendToCorruptOversizedList_trimsToCap() {
        val existing = (1..10).map { event("T$it") }
        val out = ListeningEventStore.append(existing, event("New"), max = 3)
        assertEquals(3, out.size)
        assertEquals(listOf("T9", "T10", "New"), out.map { it.title })
    }

    @Test
    fun serializeParse_roundTripsQuotesSlashesNewlinesAndUnicode() {
        val original = listOf(
            event("Midnight \"City\" \\ Tokyo\nLine"),
            event("東京の夜", artist = "坂本龍一")
        )
        val restored = ListeningEventStore.parse(ListeningEventStore.serialize(original))
        assertEquals(original, restored)
    }

    @Test
    fun parse_skipsMalformedEntriesButKeepsValidOnes() {
        val raw = """
            [
              {"title":"Good","timestamp":1},
              {"bad":},
              {"title":"","timestamp":2},
              {"title":"NoTimestamp"},
              42,
              {"title":"Last","timestamp":3}
            ]
        """.trimIndent()

        val parsed = ListeningEventStore.parse(raw)
        assertEquals(listOf("Good", "NoTimestamp", "Last"), parsed.map { it.title })
    }

    @Test
    fun parse_salvagesCompleteEntriesFromTruncatedTail() {
        val raw = "[{\"title\":\"A\",\"timestamp\":1},{\"title\":\"B\",\"timestamp\":2},{\"title\":\"C\""
        val parsed = ListeningEventStore.parse(raw)
        assertEquals(listOf("A", "B"), parsed.map { it.title })
    }

    @Test
    fun parse_acceptsSingleLegacyObject() {
        val parsed = ListeningEventStore.parse("{\"title\":\"Solo\",\"artist\":\"X\",\"hour\":7}")
        assertEquals(1, parsed.size)
        assertEquals("Solo", parsed[0].title)
        assertEquals("X", parsed[0].artist)
        assertEquals(7, parsed[0].hour)
    }

    @Test
    fun parse_fillsDefaultsForMissingFields() {
        val parsed = ListeningEventStore.parse("[{\"title\":\"Only Title\"}]")
        assertEquals(1, parsed.size)
        val ev = parsed[0]
        assertEquals("Unknown Artist", ev.artist)
        assertEquals("Single", ev.album)
        assertEquals(180_000L, ev.durationMs)
        assertEquals(20, ev.hour)
        assertEquals(0L, ev.timestamp)
    }

    @Test
    fun parse_garbageReturnsEmptyInsteadOfThrowing() {
        assertTrue(ListeningEventStore.parse("{corrupted_not_an_array").isEmpty())
        assertTrue(ListeningEventStore.parse("").isEmpty())
        assertTrue(ListeningEventStore.parse("not json at all").isEmpty())
    }

    @Test
    fun parse_bracesAndCommasInsideStringsDoNotSplitEntries() {
        val raw = "[{\"title\":\"{Intro}, [feat. X]\",\"timestamp\":1},{\"title\":\"B\"}]"
        val parsed = ListeningEventStore.parse(raw)
        assertEquals(2, parsed.size)
        assertEquals("{Intro}, [feat. X]", parsed[0].title)
        assertNotNull(parsed[1])
    }
}
