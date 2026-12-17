package com.anuj.obsidian.data.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMetadataMatcherTest {

    private fun matches(
        requestedTitle: String,
        requestedArtist: String,
        candidateTitle: String,
        candidateArtist: String
    ): Boolean = TrackMetadataMatcher.matches(requestedTitle, requestedArtist, candidateTitle, candidateArtist)

    @Test
    fun `exact title and artist match`() {
        assertTrue(matches("Blinding Lights", "The Weeknd", "Blinding Lights", "The Weeknd"))
    }

    @Test
    fun `same artist different song is rejected`() {
        assertFalse(matches("Blinding Lights", "The Weeknd", "Save Your Tears", "The Weeknd"))
    }

    @Test
    fun `wrong artist with same title is rejected`() {
        assertFalse(matches("Stay", "The Kid LAROI", "Stay", "Rihanna"))
        assertFalse(matches("Blinding Lights", "The Weeknd", "Blinding Lights", ""))
    }

    @Test
    fun `blank requested artist accepts title match`() {
        assertTrue(matches("Blinding Lights", "", "Blinding Lights", "The Weeknd"))
    }

    @Test
    fun `live and remix versions must match exactly`() {
        assertFalse(matches("Blinding Lights", "The Weeknd", "Blinding Lights (Live)", "The Weeknd"))
        assertFalse(matches("Blinding Lights (Remix)", "The Weeknd", "Blinding Lights (Live)", "The Weeknd"))
        assertTrue(matches("Blinding Lights (Live)", "The Weeknd", "Blinding Lights - Live", "The Weeknd"))
        assertTrue(matches("Blinding Lights (Remix)", "The Weeknd", "Blinding Lights - Remix", "The Weeknd"))
    }

    @Test
    fun `remaster parenthesis and punctuation noise are accepted`() {
        assertTrue(matches("Blinding Lights", "The Weeknd", "Blinding Lights (Remastered 2011)", "The Weeknd"))
        assertTrue(matches("Blinding Lights - 2011 Remaster", "The Weeknd", "BLINDING LIGHTS!", "The Weeknd"))
        assertTrue(matches("Song (Official Video)", "Artist", "Song", "Artist"))
    }

    @Test
    fun `version words in the actual title are not stripped`() {
        assertFalse(matches("Live Forever", "Oasis", "Forever (Live)", "Oasis"))
        assertFalse(matches("Stereo Hearts", "Gym Class Heroes", "Hearts (Stereo)", "Gym Class Heroes"))
    }

    @Test
    fun `featuring and multi artist metadata match cooperatively`() {
        assertTrue(matches("Stay", "The Kid LAROI", "Stay", "The Kid LAROI & Justin Bieber"))
        assertTrue(matches("Stay (feat. Justin Bieber)", "The Kid LAROI", "Stay", "The Kid LAROI"))
        assertTrue(matches("Stay", "Ariana Grande feat. The Weeknd", "Stay", "The Weeknd"))
        assertTrue(matches("Song feat. Guest", "Main Artist", "Song", "Main Artist"))
    }

    @Test
    fun `hyphenated title with version suffix matches bracket form`() {
        assertTrue(matches("Love - Part 1 (Live)", "Artist", "Love - Part 1 - Live", "Artist"))
        assertTrue(matches("Love - Part 1", "Artist", "Love - Part 1 (Remastered 2020)", "Artist"))
    }
}
