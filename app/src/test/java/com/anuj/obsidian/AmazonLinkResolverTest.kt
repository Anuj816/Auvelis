package com.anuj.obsidian

import com.anuj.obsidian.data.remote.MusicApiLinkResolvers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure JVM tests for Amazon Music crawler-title parsing (no network). */
class AmazonLinkResolverTest {

    private fun html(title: String) = "<html><head><title data-rh=\"true\">$title</title></head></html>"

    @Test
    fun albumTitleParsesTitleAndArtist() {
        assertEquals(
            "21" to "Adele",
            MusicApiLinkResolvers.parseAmazonMusicTitleArtist(html("Play 21 by Adele on Amazon Music"))
        )
    }

    @Test
    fun trackTitleStripsSongSuffixAndAlbum() {
        assertEquals(
            "Rolling in the Deep" to "Adele",
            MusicApiLinkResolvers.parseAmazonMusicTitleArtist(
                html("Rolling in the Deep song by Adele from 21 on Amazon Music")
            )
        )
        assertEquals(
            "Someone Like You" to "Adele",
            MusicApiLinkResolvers.parseAmazonMusicTitleArtist(
                html("Someone Like You song by Adele from 21 on Amazon Music")
            )
        )
    }

    @Test
    fun embedTitleParsesTrackOnly() {
        assertEquals(
            "Rolling in the Deep" to "",
            MusicApiLinkResolvers.parseAmazonMusicTitleArtist(
                html("Amazon Music - Track Rolling in the Deep [Explicit]")
            )
        )
    }

    @Test
    fun genericShellTitlesReturnNull() {
        assertNull(MusicApiLinkResolvers.parseAmazonMusicTitleArtist(html("Amazon Music")))
        assertNull(
            MusicApiLinkResolvers.parseAmazonMusicTitleArtist(
                html("Amazon Music | Listen to songs, podcasts, &amp; more")
            )
        )
        assertNull(MusicApiLinkResolvers.parseAmazonMusicTitleArtist("<html></html>"))
    }
}
