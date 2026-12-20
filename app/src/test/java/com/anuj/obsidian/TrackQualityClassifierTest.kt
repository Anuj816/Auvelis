package com.anuj.obsidian

import com.anuj.obsidian.util.TrackQualityClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackQualityClassifierTest {
    @Test
    fun `classifies apple music style lossless tiers from stored metadata`() {
        val cd = TrackQualityClassifier.classify("FLAC", "44.1 kHz", "16-bit", 1411)
        assertEquals("Lossless", cd.label)
        assertTrue(cd.isLossless)
        assertFalse(cd.isHiRes)

        val hiRes = TrackQualityClassifier.classify("FLAC", "96 kHz", "24-bit", 4608)
        assertEquals("Hi-Res Lossless", hiRes.label)
        assertTrue(hiRes.isLossless)
        assertTrue(hiRes.isHiRes)

        val dsd = TrackQualityClassifier.classify("DSF", "2.8 MHz", "1-bit", 5645)
        assertEquals("Hi-Res Lossless", dsd.label)

        val alac48 = TrackQualityClassifier.classify("ALAC", "48 kHz", "24-bit", 2304)
        assertEquals("Lossless", alac48.label)

        val m4aAlac = TrackQualityClassifier.classify("M4A", "48 kHz", "24-bit", 2304)
        assertEquals("Lossless", m4aAlac.label)

        val m4aAac = TrackQualityClassifier.classify("M4A", "44.1 kHz", "16-bit", 256)
        assertFalse(m4aAac.isLossless)
        assertEquals("M4A 256", m4aAac.label)

        val mp3 = TrackQualityClassifier.classify("MP3", "44.1 kHz", "16-bit", 320)
        assertFalse(mp3.isLossless)
        assertEquals("MP3 320", mp3.label)
    }

    @Test
    fun `parses sample rate units`() {
        assertEquals(44_100, TrackQualityClassifier.parseSampleRateHz("44.1 kHz"))
        assertEquals(48_000, TrackQualityClassifier.parseSampleRateHz("48000 Hz"))
        assertEquals(96_000, TrackQualityClassifier.parseSampleRateHz("96kHz"))
        assertEquals(2_822_400, TrackQualityClassifier.parseSampleRateHz("2.8224 MHz"))
        assertEquals(null, TrackQualityClassifier.parseSampleRateHz(""))
    }
}
