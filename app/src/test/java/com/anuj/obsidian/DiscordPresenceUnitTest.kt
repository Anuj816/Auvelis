package com.anuj.obsidian

import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.DiscordArtResolver
import com.anuj.obsidian.util.DiscordPresencePayload
import com.anuj.obsidian.util.MAX_DISCORD_ART_URL_LENGTH
import com.anuj.obsidian.util.buildDiscordActivityJson
import com.anuj.obsidian.util.buildDiscordRpcFrame
import com.anuj.obsidian.util.isRejectedDiscordCloseCode
import com.anuj.obsidian.util.lookupDiscordOnlineArt
import com.anuj.obsidian.util.normalizeDiscordArtUrl
import com.anuj.obsidian.util.shouldClearDiscordPresenceBeforeUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiscordPresenceUnitTest {

    private fun payload(
        state: String = "Playing Get Lucky",
        details: String = "Daft Punk • Random Access Memories",
        start: Long = 1_700_000_000_000L,
        end: Long = 1_700_000_180_000L,
        art: String? = "https://img.example/art.jpg",
        playing: Boolean = true
    ) = DiscordPresencePayload(
        state = state,
        details = details,
        trackId = 42L,
        startTimestampMs = start,
        endTimestampMs = end,
        albumArtUrl = art,
        deepLink = "auvelis://track/42",
        isPlaying = playing
    )

    @Test
    fun `playing activity mirrors listening presence with timestamps and artwork`() {
        val json = buildDiscordActivityJson(payload())
        assertEquals("Auvelis", json.getString("name"))
        assertEquals(2, json.getInt("type"))
        assertEquals("Playing Get Lucky", json.getString("details"))
        assertEquals("Daft Punk • Random Access Memories", json.getString("state"))
        val timestamps = json.getJSONObject("timestamps")
        assertEquals(1_700_000_000_000L, timestamps.getLong("start"))
        assertEquals(1_700_000_180_000L, timestamps.getLong("end"))
        val assets = json.getJSONObject("assets")
        assertEquals("https://img.example/art.jpg", assets.getString("large_image"))
        assertFalse(assets.has("large_text"))
        assertFalse(json.has("buttons"))
    }

    @Test
    fun `paused activity omits timestamps and unknown duration omits end`() {
        assertFalse(buildDiscordActivityJson(payload(playing = false)).has("timestamps"))

        val openEnded = buildDiscordActivityJson(payload(end = 0L))
        val timestamps = openEnded.getJSONObject("timestamps")
        assertTrue(timestamps.has("start"))
        assertFalse(timestamps.has("end"))
    }

    @Test
    fun `missing artwork omits assets and long lines truncate to 128 chars`() {
        assertFalse(buildDiscordActivityJson(payload(art = null)).has("assets"))

        val longTitle = "T".repeat(200)
        val longMeta = "A".repeat(200)
        val json = buildDiscordActivityJson(payload(state = longTitle, details = longMeta))
        assertEquals(128, json.getString("details").length)
        assertEquals(128, json.getString("state").length)
    }

    @Test
    fun `rpc frame wraps the activity in a SET_ACTIVITY command`() {
        val activity = buildDiscordActivityJson(payload())
        val frame = JSONObject(buildDiscordRpcFrame(activity))
        assertEquals("SET_ACTIVITY", frame.getString("cmd"))
        assertEquals(0, frame.getJSONObject("args").getInt("pid"))
        assertEquals(activity.getString("details"), frame.getJSONObject("args").getJSONObject("activity").getString("details"))
        assertTrue(frame.getString("nonce").isNotBlank())
        assertNotEquals(
            frame.getString("nonce"),
            JSONObject(buildDiscordRpcFrame(activity)).getString("nonce")
        )
    }

    @Test
    fun `rpc frame clears the activity with a null payload`() {
        val args = JSONObject(buildDiscordRpcFrame(null)).getJSONObject("args")
        assertTrue(args.isNull("activity"))
    }

    @Test
    fun `rejected close codes use the long retry path`() {
        assertTrue(isRejectedDiscordCloseCode(1003))
        (4000..4005).forEach { assertTrue(isRejectedDiscordCloseCode(it)) }
        assertFalse(isRejectedDiscordCloseCode(1000))
        assertFalse(isRejectedDiscordCloseCode(4006))
        assertFalse(isRejectedDiscordCloseCode(0))
    }

    private fun track(
        id: Long = 1L,
        title: String = "Get Lucky",
        artist: String = "Daft Punk",
        albumArtUrl: String = "",
        localFilePath: String = ""
    ) = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Random Access Memories",
        durationSeconds = 180,
        albumArtUrl = albumArtUrl,
        localFilePath = localFilePath
    )

    @Test
    fun `art url normalization accepts public https and rejects unusable values`() {
        assertEquals("https://img.example/art.jpg", normalizeDiscordArtUrl(" https://img.example/art.jpg "))
        assertEquals("https://img.example/art.jpg", normalizeDiscordArtUrl("http://img.example/art.jpg"))
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/x/1200x1200bb.jpg",
            normalizeDiscordArtUrl("https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg")
        )

        assertNull(normalizeDiscordArtUrl(null))
        assertNull(normalizeDiscordArtUrl(""))
        assertNull(normalizeDiscordArtUrl("   "))
        assertNull(normalizeDiscordArtUrl("NO_ART"))
        assertNull(normalizeDiscordArtUrl("no_art"))
        assertNull(normalizeDiscordArtUrl("https://picsum.photos/seed/auvelis/300"))
        assertNull(normalizeDiscordArtUrl("/data/user/0/art.jpg"))
        assertNull(normalizeDiscordArtUrl("file:///data/user/0/art.jpg"))
        assertNull(normalizeDiscordArtUrl("content://media/external/images/1"))
        assertNull(normalizeDiscordArtUrl("ftp://img.example/art.jpg"))
        assertNull(normalizeDiscordArtUrl("https://img.example/a b.jpg"))

        val prefix = "https://img.example/"
        val atLimit = prefix + "a".repeat(MAX_DISCORD_ART_URL_LENGTH - prefix.length)
        assertEquals(atLimit, normalizeDiscordArtUrl(atLimit))
        val overLimit = prefix + "a".repeat(MAX_DISCORD_ART_URL_LENGTH - prefix.length + 1)
        assertNull(normalizeDiscordArtUrl(overLimit))
    }

    @Test
    fun `presence is cleared before update only on playing to paused transition`() {
        assertTrue(shouldClearDiscordPresenceBeforeUpdate(hadPresence = true, wasPlaying = true, isPlaying = false))
        assertFalse(shouldClearDiscordPresenceBeforeUpdate(hadPresence = false, wasPlaying = true, isPlaying = false))
        assertFalse(shouldClearDiscordPresenceBeforeUpdate(hadPresence = true, wasPlaying = false, isPlaying = false))
        assertFalse(shouldClearDiscordPresenceBeforeUpdate(hadPresence = true, wasPlaying = false, isPlaying = true))
        assertFalse(shouldClearDiscordPresenceBeforeUpdate(hadPresence = true, wasPlaying = true, isPlaying = true))
    }

    @Test
    fun `online lookup retries busy slots and surfaces exhaustion`() = runBlocking {
        var calls = 0
        val recovered = lookupDiscordOnlineArt(
            title = "Get Lucky",
            artist = "Daft Punk",
            lookup = { _, _ ->
                calls++
                if (calls < 2) FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL else " https://img.example/art.jpg "
            },
            maxAttempts = 3,
            retryDelayMs = 0L
        )
        assertEquals("https://img.example/art.jpg", recovered)
        assertEquals(2, calls)

        var busyCalls = 0
        val exhausted = lookupDiscordOnlineArt(
            title = "Get Lucky",
            artist = "Daft Punk",
            lookup = { _, _ ->
                busyCalls++
                FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL
            },
            maxAttempts = 3,
            retryDelayMs = 0L
        )
        assertEquals(FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL, exhausted)
        assertEquals(3, busyCalls)

        val thrown = lookupDiscordOnlineArt(
            title = "Get Lucky",
            artist = "Daft Punk",
            lookup = { _, _ -> throw IllegalStateException("boom") },
            retryDelayMs = 0L
        )
        assertEquals(FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL, thrown)

        var skippedCalls = 0
        assertEquals(
            "",
            lookupDiscordOnlineArt(
                title = " ",
                artist = "",
                lookup = { _, _ ->
                    skippedCalls++
                    "https://img.example/art.jpg"
                }
            )
        )
        assertEquals(0, skippedCalls)

        var cancelled = false
        try {
            lookupDiscordOnlineArt(
                title = "Get Lucky",
                artist = "Daft Punk",
                lookup = { _, _ -> throw CancellationException("stop") },
                retryDelayMs = 0L
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun `art resolver caches direct and online results and reports arrivals`() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val resolved = mutableListOf<String>()
        var calls = 0
        val resolver = DiscordArtResolver(
            scope = scope,
            lookup = { _, _ ->
                calls++
                "https://img.example/resolved.jpg"
            },
            onArtResolved = { resolved += it },
            retryDelayMs = 0L
        )

        val direct = track(id = 2L, albumArtUrl = "http://img.example/direct.jpg")
        assertEquals("https://img.example/direct.jpg", resolver.resolve(direct))
        assertEquals(0, calls)

        val remote = track(id = 1L, albumArtUrl = "NO_ART")
        assertNull(resolver.resolve(remote))
        assertEquals(listOf("https://img.example/resolved.jpg"), resolved)
        assertEquals("https://img.example/resolved.jpg", resolver.resolve(remote))
        assertEquals(1, calls)

        val local = track(id = 3L, albumArtUrl = "/data/art.jpg", localFilePath = "/storage/emulated/0/Music/song.mp3")
        assertNull(resolver.resolve(local))
        assertEquals(1, calls)
    }

    @Test
    fun `art resolver does not cache busy results and caches empty results`() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var busyCalls = 0
        val busyResolver = DiscordArtResolver(
            scope = scope,
            lookup = { _, _ ->
                busyCalls++
                FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL
            },
            onArtResolved = {},
            maxAttempts = 2,
            retryDelayMs = 0L
        )
        val local = track(id = 1L, albumArtUrl = "NO_ART")
        assertNull(busyResolver.resolve(local))
        assertEquals(2, busyCalls)
        assertNull(busyResolver.resolve(local))
        assertEquals(4, busyCalls)

        var emptyCalls = 0
        val emptyResolver = DiscordArtResolver(
            scope = scope,
            lookup = { _, _ ->
                emptyCalls++
                "  "
            },
            onArtResolved = {},
            retryDelayMs = 0L
        )
        assertNull(emptyResolver.resolve(local))
        assertNull(emptyResolver.resolve(local))
        assertEquals(1, emptyCalls)
    }

    @Test
    fun `art resolver cancels stale lookup and suppresses stale art callback`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<String>()
        val resolved = mutableListOf<String>()
        var calls = 0
        val resolver = DiscordArtResolver(
            scope = scope,
            lookup = { title, _ ->
                calls++
                if (title == "First") {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                } else {
                    "https://img.example/second.jpg"
                }
            },
            onArtResolved = { resolved += it },
            retryDelayMs = 0L
        )

        val first = track(id = 1L, title = "First", albumArtUrl = "")
        val second = track(id = 2L, title = "Second", albumArtUrl = "")
        assertNull(resolver.resolve(first))
        assertTrue(firstStarted.isCompleted)
        assertNull(resolver.resolve(second))
        assertEquals(listOf("https://img.example/second.jpg"), resolved)
        releaseFirst.complete("https://img.example/first.jpg")
        assertEquals(2, calls)
        assertEquals(listOf("https://img.example/second.jpg"), resolved)
        assertEquals("https://img.example/second.jpg", resolver.resolve(second))
    }
}
