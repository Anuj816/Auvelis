package com.anuj.obsidian

import com.anuj.obsidian.data.remote.parseDeezerPlaylistSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnlinePlaylistCatalogTest {

    @Test
    fun `deezer playlist search parses rows and skips malformed entries`() {
        val body = """
            {"data":[
              {"id":111,"title":"  Focus Flow  ","nb_tracks":42,"user":{"name":"Lo-Fi Lab"}},
              {"id":0,"title":"No id"},
              {"id":222,"title":"   "},
              {"id":333,"title":"Night Drive","user":{"name":"Auvelis"}}
            ],"total":4}
        """.trimIndent()
        val parsed = parseDeezerPlaylistSearch(body)
        assertEquals(2, parsed.size)
        assertEquals("Focus Flow", parsed[0].title)
        assertEquals("Deezer", parsed[0].provider)
        assertEquals("Lo-Fi Lab", parsed[0].owner)
        assertEquals(42, parsed[0].trackCount)
        assertEquals("https://www.deezer.com/playlist/111", parsed[0].playUrl)
        assertEquals("deezer_333", parsed[1].id)
    }

    @Test
    fun `deezer playlist search tolerates empty and malformed bodies`() {
        assertTrue(parseDeezerPlaylistSearch("").isEmpty())
        assertTrue(parseDeezerPlaylistSearch("not json").isEmpty())
        assertTrue(parseDeezerPlaylistSearch("{}").isEmpty())
        assertTrue(parseDeezerPlaylistSearch("{\"data\":[]}").isEmpty())
    }
}
