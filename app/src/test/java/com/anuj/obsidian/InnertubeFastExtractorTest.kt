package com.anuj.obsidian

import com.anuj.obsidian.data.remote.ytdlp.YouTubeInnertubeFastExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Pure parser tests for the Innertube fast extractor (fixture JSON, no network). */
@RunWith(RobolectricTestRunner::class)
class InnertubeFastExtractorTest {

    private val okJson = """
        {
          "playabilityStatus": {"status": "OK"},
          "streamingData": {"adaptiveFormats": [
            {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "audioSampleRate": "44100", "contentLength": "9000000", "url": "https://rr1.googlevideo.com/videoplayback?itag=140"},
            {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 136000, "audioSampleRate": "48000", "contentLength": "3400000", "url": "https://rr1.googlevideo.com/videoplayback?itag=251"},
            {"itag": 137, "mimeType": "video/mp4; codecs=\"avc\"", "bitrate": 4000000, "url": "https://rr1.googlevideo.com/videoplayback?itag=137"}
          ]},
          "videoDetails": {
            "title": "Rick Astley - Never Gonna Give You Up (Official Video)",
            "author": "Rick Astley",
            "lengthSeconds": "213",
            "viewCount": "1500000000",
            "isLiveContent": false,
            "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/default.jpg"}]}
          }
        }
    """.trimIndent()

    @Test
    fun parsesBestAudioFirstAndDetails() {
        val track = YouTubeInnertubeFastExtractor.parsePlayerResponse(okJson, "dQw4w9WgXcQ")
        assertNotNull(track)
        track!!
        assertEquals("dQw4w9WgXcQ", track.videoId)
        assertEquals("Rick Astley", track.artist)
        assertEquals(213, track.durationSeconds)
        assertEquals(2, track.formats.size)
        // Highest bitrate first (opus 136k beats mp4a 128k).
        assertEquals("251", track.bestAudioFormat?.formatId)
        assertEquals("webm", track.bestAudioFormat?.ext)
        assertTrue(track.bestAudioFormat!!.url.startsWith("https://"))
    }

    @Test
    fun rejectsNonOkAndLive() {
        assertNull(
            YouTubeInnertubeFastExtractor.parsePlayerResponse(
                """{"playabilityStatus":{"status":"UNPLAYABLE"}}""", "dQw4w9WgXcQ"
            )
        )
        assertNull(
            YouTubeInnertubeFastExtractor.parsePlayerResponse(
                okJson.replace("\"isLiveContent\": false", "\"isLiveContent\": true"),
                "dQw4w9WgXcQ"
            )
        )
        assertNull(YouTubeInnertubeFastExtractor.parsePlayerResponse("not json", "dQw4w9WgXcQ"))
    }

    @Test
    fun parsesCompactSearchRenderers() {
        val json = """
            {"contents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[
              {"compactVideoRenderer":{
                "videoId":"Umqb9KENgmk",
                "title":{"runs":[{"text":"Tum Hi Ho song"}]},
                "longBylineText":{"runs":[{"text":"T-Series"}]},
                "lengthText":{"simpleText":"5:20"},
                "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/Umqb9KENgmk/default.jpg"}]}
              }},
              {"compactVideoRenderer":{
                "videoId":"Umqb9KENgmk",
                "title":{"runs":[{"text":"duplicate id"}]},
                "lengthText":{"simpleText":"5:20"}
              }},
              {"compactVideoRenderer":{
                "videoId":"abcDEF12345",
                "title":{"runs":[{"text":"Hour long mix"}]},
                "longBylineText":{"runs":[{"text":"DJ Mixes"}]},
                "lengthText":{"simpleText":"1:02:03"},
                "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg"}]}
              }}
            ]}}]}}}
        """.trimIndent()
        val tracks = YouTubeInnertubeFastExtractor.parseSearchResponse(json, 10)
        assertNotNull(tracks)
        tracks!!
        assertEquals(2, tracks.size)
        assertEquals("Tum Hi Ho song", tracks[0].title)
        assertEquals("T-Series", tracks[0].artist)
        assertEquals(320, tracks[0].durationSeconds)
        assertEquals(3723, tracks[1].durationSeconds)
    }

    @Test
    fun videoIdExtraction() {
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnertubeFastExtractor.videoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10s")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnertubeFastExtractor.videoIdFromUrl("https://youtu.be/dQw4w9WgXcQ?si=xyz")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnertubeFastExtractor.videoIdFromUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YouTubeInnertubeFastExtractor.videoIdFromUrl("dQw4w9WgXcQ")
        )
        assertNull(YouTubeInnertubeFastExtractor.videoIdFromUrl("https://example.com/nope"))
    }
}
