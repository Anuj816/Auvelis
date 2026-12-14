package com.anuj.obsidian

import android.content.Intent
import android.net.Uri
import com.anuj.obsidian.util.DeepLinkAction
import com.anuj.obsidian.util.DeepLinkHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeepLinkHandlerTest {

    private fun parse(url: String?) =
        DeepLinkHandler.parseIntent(url?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) })

    @Test
    fun parsesCustomSchemeTrackAndPlaylistLinks() {
        assertEquals(DeepLinkAction.PlayTrack(42L), parse("auvelis://track/42"))
        assertEquals(DeepLinkAction.OpenPlaylist(7L), parse("auvelis://playlist/7"))
    }

    @Test
    fun parsesHttpsAndDecodedNameLinks() {
        assertEquals(DeepLinkAction.PlayTrack(5L), parse("https://auvelis.app/track/5"))
        assertEquals(DeepLinkAction.SearchArtist("Daft Punk"), parse("auvelis://artist/Daft%20Punk"))
        assertEquals(DeepLinkAction.SearchAlbum("Discovery"), parse("https://www.auvelis.app/album/Discovery"))
    }

    @Test
    fun rejectsMalformedOrForeignLinks() {
        assertTrue(parse("auvelis://track/abc") is DeepLinkAction.Invalid)
        assertTrue(parse("auvelis://track/0") is DeepLinkAction.Invalid)
        assertTrue(parse("https://example.com/track/5") is DeepLinkAction.Invalid)
        assertTrue(parse(null) is DeepLinkAction.Invalid)
    }
}
