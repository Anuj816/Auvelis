@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.remote.providers.LyricsProvider
import com.anuj.obsidian.data.repository.PlaylistRepository
import com.anuj.obsidian.data.repository.RecommendationEngine
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.util.AudioOutputQualityEvaluator
import com.anuj.obsidian.util.BluetoothAudioInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemReengineeringVerificationTest {

    private lateinit var context: Context
    private var db: AppDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        db?.close()
        db = null
        FastAlbumArtHelper.clearNegativeCaches()
    }

    @Test
    fun `migration 10 to 11 preserves data and creates all 7 new indexes`() {
        val dbFile = context.getDatabasePath("migration_10_11_test.db")
        if (dbFile.exists()) dbFile.delete()
        dbFile.parentFile?.mkdirs()

        val callback = object : SupportSQLiteOpenHelper.Callback(10) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `downloaded_tracks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `format` TEXT NOT NULL, " +
                        "`bitDepth` TEXT NOT NULL, `sampleRate` TEXT NOT NULL, `bitrateKbps` INTEGER NOT NULL, " +
                        "`albumArtUrl` TEXT NOT NULL, `localFilePath` TEXT NOT NULL, `fileSizeMb` REAL NOT NULL, " +
                        "`lyrics` TEXT NOT NULL, `isrc` TEXT NOT NULL, `releaseDate` TEXT NOT NULL, " +
                        "`genre` TEXT NOT NULL, `trackNumber` INTEGER NOT NULL, `discNumber` INTEGER NOT NULL, " +
                        "`providerSource` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `dateAddedTimestamp` INTEGER NOT NULL, " +
                        "`tagsLoaded` INTEGER NOT NULL, `isVirtualCueTrack` INTEGER NOT NULL, `cueStartOffsetMs` INTEGER NOT NULL, " +
                        "`cueDurationMs` INTEGER NOT NULL, `cueSheetPath` TEXT NOT NULL, `loudnessLufs` REAL, " +
                        "`truePeakDb` REAL, `bpm` REAL, `musicalKey` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_localFilePath` ON `downloaded_tracks` (`localFilePath`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_title_artist` ON `downloaded_tracks` (`title`, `artist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_album` ON `downloaded_tracks` (`album`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `description` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_tracks` (`playlistId` INTEGER NOT NULL, " +
                        "`trackId` INTEGER NOT NULL, `orderIndex` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `trackId`))"
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(callback)
                .build()
        )
        try {
            val v10Db = helper.writableDatabase
            v10Db.execSQL(
                "INSERT INTO downloaded_tracks (" +
                    "id, title, artist, album, durationSeconds, format, bitDepth, sampleRate, bitrateKbps, " +
                    "albumArtUrl, localFilePath, fileSizeMb, lyrics, isrc, releaseDate, genre, trackNumber, discNumber, " +
                    "providerSource, isFavorite, dateAddedTimestamp, tagsLoaded, isVirtualCueTrack, cueStartOffsetMs, " +
                    "cueDurationMs, cueSheetPath, loudnessLufs, truePeakDb, bpm, musicalKey" +
                    ") VALUES (" +
                    "101, 'Stairway to Heaven', 'Led Zeppelin', 'Led Zeppelin IV', 482, 'FLAC', '24-bit', '96 kHz', 3200, " +
                    "'', '/music/stairway.flac', 95.0, '', '', '1971', 'Rock', 4, 1, 'Local', 1, 1700000000000, 1, 0, 0, 0, '', -11.5, -0.8, 82.0, 'Am'" +
                    ")"
            )
            v10Db.execSQL("INSERT INTO playlists (id, name, description, createdAt) VALUES (7, 'Classics', 'Rock', 1700000000000)")
            v10Db.execSQL("INSERT INTO playlist_tracks (playlistId, trackId, orderIndex) VALUES (7, 101, 0)")

            AppDatabase.MIGRATION_10_11.migrate(v10Db)

            // Verify rows are intact
            v10Db.query("SELECT title, artist, isFavorite, bpm FROM downloaded_tracks WHERE id = 101").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Stairway to Heaven", c.getString(0))
                assertEquals("Led Zeppelin", c.getString(1))
                assertEquals(1, c.getInt(2))
                assertEquals(82.0f, c.getFloat(3), 0.01f)
            }
            v10Db.query("SELECT playlistId, trackId, orderIndex FROM playlist_tracks WHERE playlistId = 7").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(7L, c.getLong(0))
                assertEquals(101L, c.getLong(1))
                assertEquals(0, c.getInt(2))
            }

            // Verify all 7 new v11 indexes exist
            val trackIndexes = HashSet<String>()
            v10Db.query("PRAGMA index_list('downloaded_tracks')").use { c ->
                val nameCol = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    trackIndexes.add(c.getString(nameCol))
                }
            }
            val expectedTrackIndexes = listOf(
                "index_downloaded_tracks_isFavorite",
                "index_downloaded_tracks_tagsLoaded",
                "index_downloaded_tracks_dateAddedTimestamp",
                "index_downloaded_tracks_artist",
                "index_downloaded_tracks_genre"
            )
            for (idx in expectedTrackIndexes) {
                assertTrue("Missing index $idx; found $trackIndexes", trackIndexes.contains(idx))
            }

            val playlistTrackIndexes = HashSet<String>()
            v10Db.query("PRAGMA index_list('playlist_tracks')").use { c ->
                val nameCol = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    playlistTrackIndexes.add(c.getString(nameCol))
                }
            }
            assertTrue(playlistTrackIndexes.contains("index_playlist_tracks_trackId"))
            assertTrue(playlistTrackIndexes.contains("index_playlist_tracks_playlistId_orderIndex"))
        } finally {
            helper.close()
            if (dbFile.exists()) dbFile.delete()
        }
    }

    @Test
    fun `trackDao chunked batch mutations and lightweight stats flow work across 500 boundary`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db = database
        val trackDao = database.trackDao()

        val tracks = (1..1050).map { i ->
            DownloadedTrack(
                id = i.toLong(),
                title = "Track $i",
                artist = "Artist ${i % 15}",
                album = "Album ${i % 10}",
                durationSeconds = 180 + (i % 60),
                genre = if (i % 2 == 0) "Jazz" else "Electronic",
                isFavorite = false
            )
        }
        trackDao.insertTracks(tracks)

        val statRows = trackDao.getTrackStatMetadataFlow().first()
        assertEquals(1050, statRows.size)
        assertEquals("Artist 1", statRows.first { it.id == 1L }.artist)

        val idsToFav = (1L..620L).toList()
        trackDao.setFavoriteByIdsChunked(idsToFav, true)
        val favs = trackDao.getFavoriteTracks().first()
        assertEquals(620, favs.size)

        val idsToDelete = (500L..1050L).toList()
        trackDao.deleteTracksByIdsChunked(idsToDelete)
        val remaining = trackDao.getAllTracksList()
        assertEquals(499, remaining.size)
    }

    @Test
    fun `playlistRepository preserves incremental orderIndex and skips duplicates`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db = database
        val repo = PlaylistRepository(database.playlistDao())

        val playlistId = repo.createPlaylist("Audiophile Mix", "Test")
        repo.addTrackToPlaylist(playlistId, 10L)
        repo.addTrackToPlaylist(playlistId, 20L)
        repo.addTrackToPlaylist(playlistId, 10L) // duplicate ignored
        repo.addTracksToPlaylist(playlistId, listOf(20L, 30L, 40L, 30L, 50L))

        val rows = database.playlistDao().getPlaylistTracks(playlistId)
        assertEquals(listOf(10L, 20L, 30L, 40L, 50L), rows.map { it.trackId })
        assertEquals(listOf(0, 1, 2, 3, 4), rows.map { it.orderIndex })
    }

    @Test
    fun `lyricsProvider never generates fake lyrics on blank input or fallback`() = runBlocking {
        assertEquals("", LyricsProvider.generateFallbackLrc("Time", "Pink Floyd", 413))
        assertEquals("", LyricsProvider.fetchSyncedLyrics("", "Artist", 200))
        assertEquals("", LyricsProvider.fetchSyncedLyrics("Title", "", 200))
    }

    @Test
    fun `fastAlbumArtHelper resolvedPathCache uses bounded LRU eviction instead of clearing all entries`() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        FastAlbumArtHelper.clearNegativeCaches()
        val firstTrack = DownloadedTrack(
            id = 1L,
            title = "LRU Track 0",
            artist = "Artist 0",
            album = "Album 0",
            durationSeconds = 200,
            albumArtUrl = "https://example.com/cover_0.jpg",
            localFilePath = "/tmp/nonexistent_lru_0.flac"
        )
        FastAlbumArtHelper.resolveArtworkPathSync(
            context = context,
            track = firstTrack,
            allowNetworkLookup = false
        )
        assertNotNull(FastAlbumArtHelper.peekCachedArtworkPath(firstTrack, allowNetworkLookup = false))

        var lastTrack = firstTrack
        for (i in 1..8250) {
            val t = DownloadedTrack(
                id = (i + 1).toLong(),
                title = "LRU Track $i",
                artist = "Artist $i",
                album = "Album $i",
                durationSeconds = 200,
                albumArtUrl = "https://example.com/cover_$i.jpg",
                localFilePath = "/tmp/nonexistent_lru_$i.flac"
            )
            FastAlbumArtHelper.resolveArtworkPathSync(
                context = context,
                track = t,
                allowNetworkLookup = false
            )
            lastTrack = t
        }

        // Oldest entry (>8192 ago) should be evicted by LRU while newest entry remains cached
        assertNull(FastAlbumArtHelper.peekCachedArtworkPath(firstTrack, allowNetworkLookup = false))
        assertEquals(
            "https://example.com/cover_8250.jpg",
            FastAlbumArtHelper.peekCachedArtworkPath(lastTrack, allowNetworkLookup = false)
        )
    }

    @Test
    fun `pcmDspProcessor enforces dynamic bass protection and limiter threshold without NaN or Inf`() {
        val processor = ObsidianPcmDspAudioProcessor()
        val sampleRate = 44100
        val channels = 2
        val frameCount = 4096

        val state = ObsidianDspState(
            isMasterEnabled = true,
            isDdcEnabled = false,
            isBassEnabled = false,
            isClarityEnabled = false,
            isTubeEnabled = false,
            isConvolverEnabled = false,
            isFieldSurroundEnabled = false,
            isEqEnabled = false,
            isParametricEqEnabled = false,
            isDynamicSystemEnabled = true,
            dynamicBassProtection = true,
            limiterThresholdDb = -3.0f
        )
        processor.updateState(state)
        processor.configure(AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_FLOAT))
        processor.flush()

        val inBuf = ByteBuffer.allocateDirect(frameCount * channels * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frameCount) {
            val bass = (1.6 * sin(2.0 * PI * 55.0 * i / sampleRate)).toFloat()
            val high = (0.7 * sin(2.0 * PI * 2500.0 * i / sampleRate)).toFloat()
            inBuf.putFloat(bass + high)
            inBuf.putFloat(bass - high)
        }
        inBuf.flip()

        processor.queueInput(inBuf)
        val outBuf = processor.output.order(ByteOrder.nativeOrder())
        val expectedCeil = 10.0f.pow(-3.0f / 20.0f).coerceAtMost(0.985f)
        var maxSample = 0f
        var count = 0
        while (outBuf.remaining() >= 4) {
            val s = outBuf.getFloat()
            assertTrue("DSP output must be finite", s.isFinite())
            val a = abs(s)
            assertTrue("Output $a exceeded limiter ceil $expectedCeil", a <= expectedCeil + 1e-4f)
            if (a > maxSample) maxSample = a
            count++
        }
        assertEquals(frameCount * channels, count)
        assertTrue("Expected processed audio samples > 0.1", maxSample > 0.1f)

        // Also verify 16-bit PCM path runs cleanly with zero errors
        val pcm16Processor = ObsidianPcmDspAudioProcessor()
        pcm16Processor.updateState(state)
        pcm16Processor.configure(AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT))
        pcm16Processor.flush()
        val in16 = ByteBuffer.allocateDirect(1024 * channels * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until 1024) {
            val sample = (28000.0 * sin(2.0 * PI * 90.0 * i / sampleRate)).toInt().toShort()
            in16.putShort(sample)
            in16.putShort(sample)
        }
        in16.flip()
        pcm16Processor.queueInput(in16)
        assertEquals(1024 * channels * 2, pcm16Processor.output.remaining())
    }

    @Test
    fun `djDeckEngine uses analyzed track bpm and neutral 120 fallback without hash guessing`() {
        try {
            val analyzedTrack = DownloadedTrack(
                id = 501L,
                title = "Hyperwave",
                artist = "Synth Producer",
                album = "Midnight",
                durationSeconds = 210,
                bpm = 134.5f
            )
            ObsidianDjDeckEngine.loadTrackToDeck("DECK_A", analyzedTrack, autoPlay = false)
            assertEquals(134.5f, ObsidianDjDeckEngine.mixerState.value.deckA.bpm, 0.01f)

            val unanalyzedTrack1 = DownloadedTrack(
                id = 502L,
                title = "Ambient Drift",
                artist = "Artist X",
                album = "LP",
                durationSeconds = 240,
                bpm = null
            )
            ObsidianDjDeckEngine.loadTrackToDeck("DECK_B", unanalyzedTrack1, autoPlay = false)
            assertEquals(120.0f, ObsidianDjDeckEngine.mixerState.value.deckB.bpm, 0.01f)

            val outOfRangeTrack = unanalyzedTrack1.copy(id = 503L, title = "Different Title", bpm = 999f)
            ObsidianDjDeckEngine.loadTrackToDeck("DECK_B", outOfRangeTrack, autoPlay = false)
            assertEquals(120.0f, ObsidianDjDeckEngine.mixerState.value.deckB.bpm, 0.01f)
        } finally {
            ObsidianDjDeckEngine.release()
        }
    }

    @Test
    fun `audioOutputQualityEvaluator and dac defaults never fabricate bitPerfect or BT codec`() {
        val state = AudioOutputQualityEvaluator.evaluate(context, "96 kHz")
        assertFalse(state.isBitPerfect)
        assertFalse(state.isUsbDac)
        assertTrue(
            "Expected non-bit-perfect label without USB DAC, got ${state.outputStatusLabel}",
            state.outputStatusLabel in setOf("NATIVE RATE", "SRC RESAMPLED", "BT AUDIO", "AUDIO ENGINE", "OS AUDIO")
        )

        val defaultBt = BluetoothAudioInfo()
        assertFalse(defaultBt.isConnected)
        assertNull(defaultBt.displayCodec)

        val defaultUsb = UsbDacOutputManager.hardwareStatus.value
        if (!defaultUsb.isUsbDacConnected) {
            assertFalse(defaultUsb.isBitPerfect)
        }
    }

    @Test
    fun `devicePerformanceManager frame health hysteresis and recommendationEngine autoplay honor history`() {
        try {
            DevicePerformanceManager.onForegroundChanged(true)
            DevicePerformanceManager.applySettings(
                performanceMode = "smooth_60",
                fpsLimit = 60,
                visualizerMasterEnabled = true,
                context = context
            )
            val baselineLevel = DevicePerformanceManager.runtimeThrottleLevel

            // Trigger heavy jank escalation
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 31.0f, jankRatio = 0.40f)
            assertTrue(
                "Expected throttle escalation on heavy jank",
                DevicePerformanceManager.runtimeThrottleLevel >= (baselineLevel + 1).coerceAtMost(2)
            )
            // Severe jank reaches level 2
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 42.0f, jankRatio = 0.65f)
            assertEquals(2, DevicePerformanceManager.runtimeThrottleLevel)

            // Recovery requires 3 consecutive healthy windows
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 12.0f, jankRatio = 0.01f)
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 12.0f, jankRatio = 0.01f)
            assertEquals(2, DevicePerformanceManager.runtimeThrottleLevel)
            DevicePerformanceManager.reportFrameWindow(avgFrameMs = 12.0f, jankRatio = 0.01f)
            assertEquals(1, DevicePerformanceManager.runtimeThrottleLevel)

            // Reset cleanly
            repeat(3) {
                DevicePerformanceManager.reportFrameWindow(avgFrameMs = 12.0f, jankRatio = 0.01f)
            }
            assertEquals(0, DevicePerformanceManager.runtimeThrottleLevel)
        } finally {
            DevicePerformanceManager.applySettings("smooth_60", 60, true, context)
        }

        val now = 1_750_000_000_000L
        val current = DownloadedTrack(
            id = 1L,
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            genre = "Synthpop",
            durationSeconds = 243,
            localFilePath = "https://stream.example.com/1.flac"
        )
        val recentTrack = DownloadedTrack(
            id = 2L,
            title = "Wait",
            artist = "M83",
            album = "Hurry Up",
            genre = "Synthpop",
            durationSeconds = 343,
            localFilePath = "https://stream.example.com/2.flac"
        )
        val freshTrack = DownloadedTrack(
            id = 3L,
            title = "Outro",
            artist = "M83",
            album = "Hurry Up",
            genre = "Synthpop",
            durationSeconds = 245,
            localFilePath = "https://stream.example.com/3.flac"
        )
        val history = listOf(
            PlayedSongHistory.fromTrack(recentTrack, timestamp = now - 5 * 60_000L).copy(playCount = 10, completedCount = 10),
            PlayedSongHistory.fromTrack(freshTrack, timestamp = now - 5 * 3_600_000L).copy(playCount = 6, completedCount = 6)
        )
        val picked = RecommendationEngine.pickNextAutoplayTrack(
            currentTrack = current,
            cachedRecommendations = listOf(recentTrack, freshTrack),
            history = history,
            libraryTracks = listOf(current, recentTrack, freshTrack),
            nowMs = now
        )
        assertNotNull(picked)
        assertEquals(3L, picked?.id)
    }
}
