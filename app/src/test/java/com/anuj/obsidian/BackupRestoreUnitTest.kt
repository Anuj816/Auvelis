package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlayedSongHistory
import com.anuj.obsidian.data.model.TrackListeningStat
import com.anuj.obsidian.data.repository.ObsidianBackupManager
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupRestoreUnitTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var db: AppDatabase
    private lateinit var settingsRepo: SettingsRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        settingsRepo = SettingsRepository(context, db.trackDao(), scope)
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    @Test
    fun roundTripExportThenImport_restoresPlaylistsFavoritesHistoryAndSettings() = runBlocking {
        val trackId = db.trackDao().insertTrack(
            DownloadedTrack(
                title = "Time",
                artist = "Pink Floyd",
                album = "The Dark Side of the Moon",
                durationSeconds = 413,
                format = "FLAC",
                bitDepth = "24-bit",
                sampleRate = "96.0 kHz",
                bitrateKbps = 2800,
                localFilePath = "/music/pink_floyd_time.flac",
                isFavorite = true
            )
        )
        val playlistId = db.playlistDao().insertPlaylist(
            com.anuj.obsidian.data.model.Playlist(name = "Late Night Hi-Res", description = "Test Mix")
        )
        db.playlistDao().insertPlaylistTrack(
            com.anuj.obsidian.data.model.PlaylistTrack(playlistId = playlistId, trackId = trackId, orderIndex = 0)
        )
        db.listeningStatsDao().insertOrUpdate(
            TrackListeningStat(trackId = trackId, playCount = 7, lastPlayedTimestamp = 1700000100000L)
        )
        db.playedSongHistoryDao().upsert(
            PlayedSongHistory(
                songKey = "time|pink floyd",
                trackId = trackId,
                title = "Time",
                artist = "Pink Floyd",
                album = "The Dark Side of the Moon",
                genre = "Progressive Rock",
                durationSeconds = 413,
                albumArtUrl = "",
                localFilePath = "/music/pink_floyd_time.flac",
                providerSource = "Local",
                isrc = "",
                playCount = 7,
                completedCount = 6,
                skipCount = 1,
                lastPlayedTimestamp = 1700000100000L
            )
        )
        settingsRepo.persistThemeSettings(
            themePreset = "cyan",
            customPrim = 0xFF00E5FFL,
            customSec = 0xFFFFAB00L,
            customBg = 0xFF05080CL,
            perfMode = "ultra_low_power",
            themeMode = "pitch_black"
        )
        settingsRepo.persistVolumeNormalization(true)

        val json = ObsidianBackupManager.buildBackupJson(
            database = db,
            settings = settingsRepo.settings.value,
            appVersion = "2.1.0-test"
        )
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertFalse(json.contains("password"))
        assertFalse(json.contains("apiKey"))

        // Wipe mutable state (playlists, favorites, listening stats, history, settings) while keeping library track
        db.trackDao().setFavorite(trackId, false)
        db.playlistDao().clearPlaylistTracks(playlistId)
        db.playlistDao().getAllPlaylistsList().forEach { db.playlistDao().deletePlaylist(it) }
        db.listeningStatsDao().deleteStatForTrack(trackId)
        db.playedSongHistoryDao().clearAll()
        settingsRepo.persistThemeSettings("emerald", 0xFF00E676L, 0xFF00E5FFL, 0xFF09120EL, "smooth_60", "tinted")
        settingsRepo.persistVolumeNormalization(false)

        val summary = ObsidianBackupManager.importFromJson(
            rawJson = json,
            database = db,
            settingsRepository = settingsRepo
        )

        assertEquals(1, summary.playlistsRestored)
        assertEquals(1, summary.favoritesRestored)
        assertEquals(1, summary.statsRestored)
        assertEquals(1, summary.historyRestored)
        assertTrue(summary.settingsRestored)

        val restoredTrack = db.trackDao().getTrackById(trackId)!!
        assertTrue(restoredTrack.isFavorite)
        val restoredPlaylists = db.playlistDao().getAllPlaylistsList()
        assertEquals(1, restoredPlaylists.size)
        assertEquals("Late Night Hi-Res", restoredPlaylists.first().name)
        val restoredLinks = db.playlistDao().getPlaylistTracks(restoredPlaylists.first().id)
        assertEquals(listOf(trackId), restoredLinks.map { it.trackId })
        assertEquals(7, db.listeningStatsDao().getStatForTrack(trackId)?.playCount)
        assertEquals(6, db.playedSongHistoryDao().getBySongKey("time|pink floyd")?.completedCount)
        assertEquals("cyan", settingsRepo.settings.value.themePreset)
        assertEquals("pitch_black", settingsRepo.settings.value.themeMode)
        assertTrue(settingsRepo.settings.value.volumeNormalizationEnabled)
    }

    @Test
    fun importFromJson_rejectsMalformedJsonAndUnsupportedSchemaVersion() = runBlocking {
        try {
            ObsidianBackupManager.importFromJson("{not-valid-json", db, settingsRepo)
            fail("Expected malformed JSON to throw")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("Malformed"))
        }

        try {
            ObsidianBackupManager.importFromJson("""{"schemaVersion": 99, "settings": {}}""", db, settingsRepo)
            fail("Expected unsupported schemaVersion to throw")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("schemaVersion"))
        }
    }

    @Test
    fun readBoundedBytes_rejectsOversizedBackupStream() {
        val oversized = ByteArray(128)
        try {
            ObsidianBackupManager.readBoundedBytes(ByteArrayInputStream(oversized), maxBytes = 64L)
            fail("Expected oversized stream to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("maximum supported size"))
        }
    }

    @Test
    fun importFromJson_rollsBackTransactionAndSettingsOnFailure() = runBlocking {
        val initialTheme = settingsRepo.settings.value.themePreset
        val backupJson = """
            {
              "schemaVersion": 1,
              "settings": { "themePreset": "crimson" },
              "playlists": [
                { "name": "Should Roll Back", "description": "", "tracks": [] }
              ]
            }
        """.trimIndent()

        try {
            ObsidianBackupManager.importFromJson(
                rawJson = backupJson,
                database = db,
                settingsRepository = settingsRepo,
                preCommitHook = { throw IllegalStateException("Simulated disk error") }
            )
            fail("Expected preCommitHook exception")
        } catch (_: IllegalStateException) {
            // Expected
        }

        assertTrue(db.playlistDao().getAllPlaylistsList().isEmpty())
        assertEquals(initialTheme, settingsRepo.settings.value.themePreset)
    }

    @Test
    fun exportBackup_excludesScrobbleTokensNasPasswordsAndSessionUrlSecrets() = runBlocking {
        settingsRepo.persistScrobbleSettings(
            lastFmEnabled = true,
            lastFmUsername = "audiophile_user",
            lastFmSessionKey = "LFM_SECRET_SESSION_KEY_9911",
            lastFmApiKey = "LFM_SECRET_API_KEY_2233",
            lastFmApiSecret = "LFM_SECRET_SHARED_4455",
            listenBrainzEnabled = true,
            listenBrainzToken = "LB_SECRET_USER_TOKEN_7788"
        )
        com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager.saveServer(
            context,
            com.anuj.obsidian.data.remote.nas.NasServerConfig(
                id = "nas-1",
                name = "Home Navidrome",
                serverType = com.anuj.obsidian.data.remote.nas.ServerType.SUBSONIC,
                serverUrl = "http://192.168.1.50:4533",
                username = "nas_admin",
                tokenOrPassword = "NAS_ULTRA_SECRET_PASSWORD_5566"
            )
        )
        val streamUrlWithSecrets =
            "http://nas_admin:NAS_ULTRA_SECRET_PASSWORD_5566@192.168.1.50:4533/rest/stream.view?id=song42&u=nas_admin&p=NAS_ULTRA_SECRET_PASSWORD_5566&t=SUBSONIC_MD5_TOKEN_ABCDEF&s=SUBSONIC_SALT_12345&v=1.16.1&c=ObsidianAudio&format=raw"
        val trackId = db.trackDao().insertTrack(
            DownloadedTrack(
                title = "Subsonic Lossless Stream",
                artist = "Navidrome Artist",
                album = "NAS Album",
                durationSeconds = 245,
                format = "FLAC",
                localFilePath = streamUrlWithSecrets,
                albumArtUrl = "http://192.168.1.50:4533/rest/getCoverArt.view?id=art42&u=nas_admin&t=SUBSONIC_MD5_TOKEN_ABCDEF&s=SUBSONIC_SALT_12345",
                isFavorite = true
            )
        )
        val savedTrack = db.trackDao().getTrackById(trackId)!!
        settingsRepo.savePlaybackSessionSnapshotSync(
            com.anuj.obsidian.data.model.PlaybackSessionSnapshot(
                currentTrack = savedTrack,
                positionSec = 42f,
                contextTracks = listOf(savedTrack),
                contextPosition = 0
            )
        )

        val json = ObsidianBackupManager.buildBackupJson(
            database = db,
            settings = settingsRepo.settings.value,
            appVersion = "2.6.0-test",
            context = context
        )

        assertFalse("Backup JSON must not contain Last.fm session key", json.contains("LFM_SECRET_SESSION_KEY_9911"))
        assertFalse("Backup JSON must not contain Last.fm API key", json.contains("LFM_SECRET_API_KEY_2233"))
        assertFalse("Backup JSON must not contain Last.fm API secret", json.contains("LFM_SECRET_SHARED_4455"))
        assertFalse("Backup JSON must not contain ListenBrainz token", json.contains("LB_SECRET_USER_TOKEN_7788"))
        assertFalse("Backup JSON must not contain NAS password", json.contains("NAS_ULTRA_SECRET_PASSWORD_5566"))
        assertFalse("Backup JSON must not contain Subsonic auth token", json.contains("SUBSONIC_MD5_TOKEN_ABCDEF"))
        assertFalse("Backup JSON must not contain Subsonic auth salt", json.contains("SUBSONIC_SALT_12345"))
        assertFalse("Backup JSON must not contain tokenOrPassword key", json.contains("tokenOrPassword"))
        assertFalse("Backup JSON must not contain lastFmSessionKey key", json.contains("lastFmSessionKey"))
        assertFalse("Backup JSON must not contain listenBrainzToken key", json.contains("listenBrainzToken"))
    }
}
