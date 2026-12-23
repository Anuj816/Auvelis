package com.anuj.obsidian

import com.anuj.obsidian.data.model.AlbumListeningStat
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.ArtistListeningStat
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreListeningStat
import com.anuj.obsidian.data.model.WrappedPeriod
import com.anuj.obsidian.ui.screens.WrappedSlideKind
import com.anuj.obsidian.ui.screens.WrappedStorySlide
import com.anuj.obsidian.ui.screens.buildWrappedStorySlides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedStorySlidesTest {

    private fun track(
        id: Long,
        title: String,
        artist: String,
        album: String = "Test Album"
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = 210,
        albumArtUrl = "https://art.test/$id.jpg"
    )

    private fun fullSummary(): AnalyticsSummary {
        val first = track(1, "Night Drive", "Aurora Lane")
        val second = track(2, "Glass Hours", "Aurora Lane", album = "Neon Rooms")
        val third = track(3, "Low Tide", "Kite Museum")
        val fourth = track(4, "Static Bloom", "Velvet Static")
        return AnalyticsSummary(
            hasEnoughData = true,
            period = WrappedPeriod.LAST_30_DAYS,
            topArtist = "Aurora Lane",
            topArtistPlays = 21,
            topGenre = "Dream Pop",
            topGenrePlays = 18,
            topTrack = (first to 12),
            totalListeningDurationMinutes = 1234L,
            totalPlays = 96,
            uniqueTracksPlayed = 42,
            uniqueArtistsPlayed = 11,
            peakListeningHourLabel = "21:00 – 22:00",
            losslessPurityPercent = 64,
            personaTitle = "Reference Studio Master Architect",
            personaSubtitle = "Prioritizes uncompressed lossless masters.",
            hourlyDistribution = List(24) { hour -> if (hour == 21) 30 else hour % 4 },
            currentStreakDays = 5,
            listeningDaysLast30 = 17,
            topArtists = listOf(
                ArtistListeningStat("Aurora Lane", 21, 2),
                ArtistListeningStat("Kite Museum", 7, 1),
                ArtistListeningStat("Velvet Static", 4, 1)
            ),
            topAlbums = listOf(AlbumListeningStat("Neon Rooms", "Aurora Lane", 15, 2)),
            topGenres = listOf(GenreListeningStat("Dream Pop", 18)),
            topTracks = listOf(first to 12, second to 9, third to 7, fourth to 4)
        )
    }

    private fun kinds(slides: List<WrappedStorySlide>) = slides.map { it.kind }

    @Test
    fun emptySummary_buildsNoSlides() {
        assertTrue(buildWrappedStorySlides(AnalyticsSummary()).isEmpty())
    }

    @Test
    fun fullSummary_buildsTheWholeNarrativeInOrder() {
        assertEquals(
            listOf(
                WrappedSlideKind.INTRO,
                WrappedSlideKind.MINUTES,
                WrappedSlideKind.NUMBERS,
                WrappedSlideKind.TOP_ARTIST,
                WrappedSlideKind.ARTISTS,
                WrappedSlideKind.TOP_TRACK,
                WrappedSlideKind.TRACKS,
                WrappedSlideKind.ALBUM,
                WrappedSlideKind.GENRE,
                WrappedSlideKind.RHYTHM,
                WrappedSlideKind.PURITY,
                WrappedSlideKind.PERSONA,
                WrappedSlideKind.OUTRO
            ),
            kinds(buildWrappedStorySlides(fullSummary()))
        )
    }

    @Test
    fun sparseSummary_skipsSlidesWithoutData() {
        val slides = buildWrappedStorySlides(
            AnalyticsSummary(
                hasEnoughData = true,
                period = WrappedPeriod.LAST_7_DAYS,
                totalListeningDurationMinutes = 5L,
                totalPlays = 2
            )
        )
        assertEquals(
            listOf(WrappedSlideKind.INTRO, WrappedSlideKind.MINUTES, WrappedSlideKind.OUTRO),
            kinds(slides)
        )
    }

    @Test
    fun minutesSlide_formatsTheRealNumber() {
        val minutes = buildWrappedStorySlides(fullSummary())
            .first { it.kind == WrappedSlideKind.MINUTES }
        assertEquals("1,234", minutes.value)
        assertEquals("20h 34m of music", minutes.detail)
        assertEquals("96 plays", minutes.pill)
    }

    @Test
    fun topArtistSlide_reusesArtworkFromTopTracks() {
        val summary = fullSummary()
        val artistSlide = buildWrappedStorySlides(summary)
            .first { it.kind == WrappedSlideKind.TOP_ARTIST }
        assertEquals("Aurora Lane", artistSlide.title)
        assertEquals("21 plays", artistSlide.pill)
        assertEquals(summary.topTracks.first().first, artistSlide.artwork)
    }

    @Test
    fun trackList_needsThreeTracks() {
        val summary = fullSummary()

        val twoTracks = summary.copy(topTracks = summary.topTracks.take(2))
        assertTrue(buildWrappedStorySlides(twoTracks).none { it.kind == WrappedSlideKind.TRACKS })

        val threeTracks = summary.copy(topTracks = summary.topTracks.take(3))
        val listSlide = buildWrappedStorySlides(threeTracks)
            .first { it.kind == WrappedSlideKind.TRACKS }
        assertEquals(3, listSlide.rows.size)
        assertEquals(listOf(1, 2, 3), listSlide.rows.map { it.rank })
    }

    @Test
    fun everySlide_isRenderableAndNeverBlank() {
        buildWrappedStorySlides(fullSummary()).forEach { slide ->
            assertTrue("blank eyebrow on ${slide.kind}", slide.eyebrow.isNotBlank())
            assertTrue("blank title on ${slide.kind}", slide.title.isNotBlank())
            slide.facts.forEach { (label, value) ->
                assertTrue(label.isNotBlank())
                assertTrue(value.isNotBlank())
            }
            slide.rows.forEach { row ->
                assertTrue(row.title.isNotBlank())
                assertTrue(row.subtitle.isNotBlank())
            }
        }
    }

    @Test
    fun noDataSlides_neverInventNumbers() {
        val slides = buildWrappedStorySlides(
            AnalyticsSummary(hasEnoughData = true, totalPlays = 1)
        )
        // One play: no minutes, fewer than two number facts, no artist or track slides.
        assertEquals(listOf(WrappedSlideKind.INTRO, WrappedSlideKind.OUTRO), kinds(slides))
        assertNull(slides.first().value)
    }
}
