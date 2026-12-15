package com.anuj.obsidian

import com.anuj.obsidian.data.remote.MusicApiChartsModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class YouTubeChartFeedParserTest {

    @Test
    fun atomPlaylistFeed_parsesEntriesInOrderAndSkipsUnavailableVideos() {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
              <title>Top 100 Songs Global</title>
              <entry>
                <id>yt:video:vid00000001</id>
                <yt:videoId>vid00000001</yt:videoId>
                <title>Artist One - Song One</title>
                <author><name>Artist One - Topic</name></author>
                <published>2026-12-14T10:00:00+00:00</published>
                <media:group>
                  <media:title>Ignored media title</media:title>
                  <media:thumbnail url="https://i1.ytimg.com/vi/vid00000001/hqdefault.jpg" width="480" height="360"/>
                </media:group>
              </entry>
              <entry>
                <yt:videoId>vid00000002</yt:videoId>
                <title>[Private video]</title>
                <author><name>Hidden</name></author>
              </entry>
              <entry>
                <yt:videoId>vid00000003</yt:videoId>
                <title>Third Song</title>
                <author><name>Third Channel</name></author>
                <published>2026-12-12T08:30:00+00:00</published>
              </entry>
            </feed>
        """.trimIndent()

        val parsed = MusicApiChartsModule.parseYouTubePlaylistAtomFeed(feed, limit = 10)
        assertEquals(2, parsed.size)
        assertEquals("vid00000001", parsed[0].videoId)
        assertEquals("Artist One - Song One", parsed[0].title)
        assertEquals("Artist One - Topic", parsed[0].artist)
        assertEquals("https://www.youtube.com/watch?v=vid00000001", parsed[0].webpageUrl)
        assertEquals("https://i1.ytimg.com/vi/vid00000001/hqdefault.jpg", parsed[0].thumbnailUrl)
        assertEquals("2026", parsed[0].releaseYear)
        assertEquals("vid00000003", parsed[1].videoId)
        assertEquals("Third Channel", parsed[1].channel)
        assertEquals("2026", parsed[1].releaseYear)
        assertEquals(1, MusicApiChartsModule.parseYouTubePlaylistAtomFeed(feed, limit = 1).size)
    }

    @Test
    fun playlistIdExtraction_handlesPlaylistAndFeedUrls() {
        val id = "PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i"
        assertEquals(id, MusicApiChartsModule.extractYouTubePlaylistId("https://www.youtube.com/playlist?list=$id"))
        assertEquals(id, MusicApiChartsModule.extractYouTubePlaylistId("https://www.youtube.com/feeds/videos.xml?playlist_id=$id"))
        assertEquals(id, MusicApiChartsModule.extractYouTubePlaylistId(id))
        assertNull(MusicApiChartsModule.extractYouTubePlaylistId(""))
        assertNull(MusicApiChartsModule.extractYouTubePlaylistId("https://www.youtube.com/watch?v=abc"))
    }
}
