package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.TrackSourceResolver
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.util.ArtworkPaletteCache
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class Pass7WholeAppOptimizationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        SyncedLyricsParser.trimMemoryCache(evictAll = true)
        ArtworkPaletteCache.clear()
    }

    @Test
    fun zeroAllocPrivateHostClassifier_handlesIpv4Ipv6HostnamesAndBoundaries() {
        // Local hostnames (case-insensitive & whitespace trimmed)
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("localhost"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("  LOCALHOST  "))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("nas.local"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("MEDIA.LOCAL"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("server.lan"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("router.home.arpa"))

        // RFC1918 & loopback/link-local IPv4
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("10.0.0.1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("10.255.255.254"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("127.0.0.1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("127.1.2.3"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("169.254.1.9"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("172.16.0.1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("172.31.255.255"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("192.168.0.10"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("192.168.255.1"))

        // IPv4 boundary rejections & malformed octets
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("172.15.255.255"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("172.32.0.1"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("192.167.1.1"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("169.253.0.1"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("8.8.8.8"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("10.0.0.256"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("10.0.0"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("10.0.0.1.2"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("10..0.1"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost(""))

        // IPv6 literals (with and without brackets)
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("::1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("[::1]"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("fc00::1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("[FD12:3456::1]"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("fe80::1"))
        assertTrue(TrackSourceResolver.isLiteralPrivateOrLocalHost("[FE80::abcd]"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("2001:4860:4860::8888"))
        assertFalse(TrackSourceResolver.isLiteralPrivateOrLocalHost("example.com"))

        // Upgrade logic keeps private HTTP intact and upgrades public HTTP to HTTPS
        assertEquals(
            "http://192.168.1.50:8080/track.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://192.168.1.50:8080/track.flac")
        )
        assertEquals(
            "http://nas.local/music/song.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://nas.local/music/song.flac")
        )
        assertEquals(
            "https://cdn.example.com/music/song.flac",
            TrackSourceResolver.upgradePublicHttpToHttps("http://cdn.example.com/music/song.flac")
        )
    }

    @Test
    fun libraryBuilders_groupSortAndCountAlbumsAccurately() {
        val tracks = listOf(
            makeTrack(id = 1, title = "Song Z", artist = "Zeta", album = "Beta Album", genre = "Electronic", releaseDate = "2023"),
            makeTrack(id = 2, title = "Song A", artist = "Alpha", album = "Alpha Album", genre = "Jazz", releaseDate = ""),
            makeTrack(id = 3, title = "Song B", artist = "Alpha", album = "Alpha Album", genre = "Jazz"),
            makeTrack(id = 4, title = "Song C", artist = "Alpha", album = "Gamma Album", genre = ""),
            makeTrack(id = 5, title = "Song D", artist = "", album = "", genre = "Ambient")
        )

        val albums = ViewModelLibraryFlows.buildAlbums(tracks)
        assertEquals(listOf("Alpha Album", "Beta Album", "Gamma Album", "Unknown Album"), albums.map { it.title })
        assertEquals(2, albums.first { it.title == "Alpha Album" }.tracks.size)
        assertEquals("2024", albums.first { it.title == "Alpha Album" }.year)
        assertEquals("2023", albums.first { it.title == "Beta Album" }.year)

        val artists = ViewModelLibraryFlows.buildArtists(tracks)
        assertEquals(listOf("Alpha", "Unknown Artist", "Zeta"), artists.map { it.name })
        assertEquals(2, artists.first { it.name == "Alpha" }.albumCount)
        assertEquals(1, artists.first { it.name == "Zeta" }.albumCount)
        assertEquals(1, artists.first { it.name == "Unknown Artist" }.albumCount)

        val genres = ViewModelLibraryFlows.buildGenres(tracks)
        assertEquals(listOf("Ambient", "Electronic", "Jazz", "Lossless"), genres.map { it.name })
        assertEquals(2, genres.first { it.name == "Jazz" }.tracks.size)
    }

    @Test
    fun syncedLyricsParser_handlesMultiTimestampsOffsetKaraokeAndWhitespace() {
        SyncedLyricsParser.trimMemoryCache(evictAll = true)
        val lrc = """
            [ar:Test Artist]
            [ti:Test Song]
            [offset:+250]
            [00:01.00][00:10.50]Hello    world   again
            [00:05.00]<00:05.00>Sing <00:05.80>along <00:06.50>now
        """.trimIndent()

        val parsed = SyncedLyricsParser.parse(lrc)
        assertEquals(3, parsed.size)

        // Sorted chronologically with +250ms offset applied
        assertEquals(1250L, parsed[0].startMs)
        assertEquals(5250L, parsed[1].startMs)
        assertEquals(10750L, parsed[2].startMs)

        // Synthesized word timings preserve exact tokens without empty whitespace tokens
        assertEquals(listOf("Hello", "world", "again"), parsed[0].words.map { it.word })
        assertFalse(parsed[0].hasExplicitWordTimings)
        assertTrue(parsed[0].words.first().startMs == parsed[0].startMs)
        assertTrue(parsed[0].words.last().endMs == parsed[0].endMs)

        // Explicit karaoke word timestamps parsed accurately
        assertTrue(parsed[1].hasExplicitWordTimings)
        assertEquals(listOf("Sing", "along", "now"), parsed[1].words.map { it.word })
        assertEquals(5250L, parsed[1].words[0].startMs)
        assertEquals(6050L, parsed[1].words[1].startMs)
        assertEquals(6750L, parsed[1].words[2].startMs)

        // Repeated parse hits LRU cache and returns identical list
        val cached = SyncedLyricsParser.getCached(lrc)
        assertEquals(parsed, cached)
    }

    @Test
    fun keysetPagedLibraryFlow_loadsMultiplePagesInExactRoomOrderWithTiedTimestamps() = runBlocking {
        val dao = db.trackDao()
        // Insert 7 tracks across 3 timestamps (including tied timestamps to verify secondary `id DESC` cursor)
        val inserted = listOf(
            makeTrack(id = 10, title = "T10", dateAdded = 1000L),
            makeTrack(id = 11, title = "T11", dateAdded = 1000L),
            makeTrack(id = 12, title = "T12", dateAdded = 2000L),
            makeTrack(id = 13, title = "T13", dateAdded = 2000L),
            makeTrack(id = 14, title = "T14", dateAdded = 2000L),
            makeTrack(id = 15, title = "T15", dateAdded = 3000L),
            makeTrack(id = 16, title = "T16", dateAdded = 3000L)
        )
        dao.insertTracks(inserted)

        val repo = ObsidianRepository(
            context = context,
            trackDao = dao,
            extensionDao = db.extensionDao(),
            downloadDao = db.downloadDao(),
            searchHistoryDao = db.searchHistoryDao(),
            playlistDao = db.playlistDao(),
            listeningStatsDao = db.listeningStatsDao(),
            cachedLyricDao = db.cachedLyricDao(),
            scope = scope,
            playedSongHistoryDao = db.playedSongHistoryDao()
        )

        // Chunk size 2 across 7 items => 4 progressive emissions (2, 4, 6, 7)
        val emissions = repo.pagedLibraryTracksFlow(chunkSize = 2).take(4).toList()
        assertEquals(listOf(2, 4, 6, 7), emissions.map { it.size })

        val expectedIds = listOf(16L, 15L, 14L, 13L, 12L, 11L, 10L)
        assertEquals(expectedIds, emissions.last().map { it.id })

        // Verify live TrackDao.getAllTracks() matches the exact keyset ordering
        val liveIds = dao.getAllTracks().take(1).toList().first().map { it.id }
        assertEquals(expectedIds, liveIds)
    }

    @Test
    fun settingsRepository_coldStartBatchedMigrationPersistsExpectedFlags() {
        val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val settingsRepo = SettingsRepository(context, db.trackDao(), scope)
        val loaded = settingsRepo.settings.value

        assertEquals("velvet", loaded.themePreset)
        assertTrue(prefs.getBoolean("velvet_theme_default_v2", false))
        assertTrue(prefs.getBoolean("visualizer_default_off_v1", false))
        assertTrue(prefs.getBoolean("showLayoutBounds_v2_initialized", false))
        assertTrue(prefs.getInt("obsidian_prefs_schema_version", 0) >= 1)

        // Warm re-instantiation preserves custom preference without overwriting
        prefs.edit().putString("themePreset", "obsidian_gold").commit()
        val warmRepo = SettingsRepository(context, db.trackDao(), scope)
        assertEquals("obsidian_gold", warmRepo.settings.value.themePreset)
    }

    @Test
    fun artworkPaletteCache_trimMemorySafeUnderRepeatedCalls() {
        ArtworkPaletteCache.trimMemory(evictAll = false)
        ArtworkPaletteCache.trimMemory(evictAll = true)
        assertEquals(null, ArtworkPaletteCache.getCachedColors(makeTrack(id = 999, title = "None")))
    }

    private fun makeTrack(
        id: Long,
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        genre: String = "Electronic",
        releaseDate: String = "2024",
        dateAdded: Long = id * 100L
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumArtUrl = "",
        localFilePath = "/storage/emulated/0/Music/$id.flac",
        durationSeconds = 200,
        format = "FLAC",
        sampleRate = "48 kHz",
        bitDepth = "24-bit",
        genre = genre,
        releaseDate = releaseDate,
        dateAddedTimestamp = dateAdded
    )
}
