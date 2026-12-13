package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.SearchHistoryItem
import com.anuj.obsidian.data.model.SmartPlaylistEntity
import com.anuj.obsidian.data.model.TrackBookmarkEntity
import com.anuj.obsidian.data.repository.ObsidianBackupManager
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.player.ShuffleManager
import com.anuj.obsidian.ui.visualizer.ProjectMGLSurfaceView
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HardeningPassVerificationTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ProjectMGLSurfaceView.skipGlSurfaceSetupForTesting = true
        ProjectMNative.resetSessionsForTesting()
    }

    @After
    fun tearDown() {
        scope.cancel()
        ProjectMNative.resetSessionsForTesting()
        ProjectMGLSurfaceView.skipGlSurfaceSetupForTesting = false
    }

    @Test
    fun appDatabase_resolveDatabaseNameWithSafeMigration_migratesLegacyAndPreservesFresh() {
        val canonical = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        val legacy = context.getDatabasePath(AppDatabase.LEGACY_DATABASE_NAME)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            File("${canonical.absolutePath}$suffix").delete()
            File("${legacy.absolutePath}$suffix").delete()
        }

        // Fresh install returns canonical name directly.
        assertEquals(AppDatabase.DATABASE_NAME, AppDatabase.resolveDatabaseNameWithSafeMigration(context))

        // Simulate existing install with real legacy SQLite DB + WAL/SHM sidecars.
        legacy.parentFile?.mkdirs()
        val legacyDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(legacy, null)
        legacyDb.enableWriteAheadLogging()
        try {
            legacyDb.execSQL("CREATE TABLE IF NOT EXISTS legacy_meta (id INTEGER PRIMARY KEY, label TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO legacy_meta (id, label) VALUES (1, 'v2.6.0')")
        } finally {
            legacyDb.close()
        }
        val expectedCanonicalSize = legacy.length()

        val resolved = AppDatabase.resolveDatabaseNameWithSafeMigration(context)
        assertEquals(AppDatabase.DATABASE_NAME, resolved)
        assertTrue(canonical.exists())
        assertEquals(expectedCanonicalSize, canonical.length())
        assertFalse("Legacy DB should be cleaned up after verified migration", legacy.exists())
        assertFalse("Legacy WAL should be cleaned up after verified migration", File("${legacy.absolutePath}-wal").exists())

        // Cleanup test artifacts
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            File("${canonical.absolutePath}$suffix").delete()
        }
    }

    @Test
    fun settingsRepository_persistsPrefsSchemaVersionOnInit() {
        val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            SettingsRepository(context, db.trackDao(), scope)
            assertEquals(
                SettingsRepository.CURRENT_PREFS_SCHEMA_VERSION,
                prefs.getInt(SettingsRepository.KEY_PREFS_SCHEMA_VERSION, -1)
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun backupRestore_coversSmartPlaylistsBookmarksSearchHistoryResumeAndDspProfilesWithoutSecrets() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val audioPrefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
            audioPrefs.edit().clear().commit()
            val dspPrefs = context.getSharedPreferences("obsidian_device_dsp_profiles", Context.MODE_PRIVATE)
            dspPrefs.edit().clear().commit()
            val snapshotFile = File(context.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME)
            snapshotFile.delete()

            val settingsRepo = SettingsRepository(context, db.trackDao(), scope)
            val trackId = db.trackDao().insertTrack(
                DownloadedTrack(
                    title = "Dogs",
                    artist = "Pink Floyd",
                    album = "Animals",
                    durationSeconds = 1024,
                    format = "FLAC",
                    bitDepth = "24-bit",
                    sampleRate = "96 kHz",
                    bitrateKbps = 2900,
                    localFilePath = "/music/dogs.flac",
                    isFavorite = true
                )
            )
            db.smartPlaylistDao().insertSmartPlaylist(
                SmartPlaylistEntity(
                    name = "Hi-Res Epics",
                    description = "Long lossless tracks",
                    matchAll = true,
                    rulesJson = "[{\"field\":\"duration\",\"op\":\"gt\",\"value\":\"600\"}]",
                    sortBy = "play_count_desc",
                    maxTracks = 50
                )
            )
            db.trackBookmarkDao().insertBookmark(
                TrackBookmarkEntity(
                    trackId = trackId,
                    trackKey = "dogs|pink floyd",
                    positionMs = 185_000L,
                    label = "Guitar solo"
                )
            )
            db.searchHistoryDao().insertSearchHistory(SearchHistoryItem(query = "Pink Floyd Animals", timestamp = 1_700_000_000_000L))

            audioPrefs.edit()
                .putLong("lastPlayedTrackId", trackId)
                .putFloat("lastPlayedPositionSec", 185.5f)
                .putBoolean("isShuffle", true)
                .putInt("repeatMode", 2)
                .putFloat("playbackSpeed", 1.15f)
                .putString("lastfm_session_key", "super-secret-session-token")
                .commit()
            snapshotFile.writeText("{\"positionSec\":185.5,\"isShuffle\":true}")
            dspPrefs.edit().putString("route_usb_dac", "{\"eqEnabled\":true}").commit()

            val json = ObsidianBackupManager.buildBackupJson(
                database = db,
                settings = settingsRepo.settings.value,
                appVersion = "2.6.0-test",
                context = context
            )
            assertFalse("Secrets must never appear in backup", json.contains("super-secret-session-token"))
            assertTrue(json.contains("Hi-Res Epics"))
            assertTrue(json.contains("Guitar solo"))
            assertTrue(json.contains("Pink Floyd Animals"))
            assertTrue(json.contains("route_usb_dac"))

            // Wipe state before restoring
            db.smartPlaylistDao().getAllSmartPlaylistsDirect().forEach { db.smartPlaylistDao().deleteSmartPlaylistById(it.id) }
            db.trackBookmarkDao().getAllBookmarksDirect().forEach { db.trackBookmarkDao().deleteBookmarkById(it.id) }
            db.searchHistoryDao().clearHistory()
            audioPrefs.edit().clear().commit()
            dspPrefs.edit().clear().commit()
            snapshotFile.delete()

            val summary = ObsidianBackupManager.importFromJson(json, db, settingsRepo)
            assertEquals(1, summary.smartPlaylistsRestored)
            assertEquals(1, summary.bookmarksRestored)
            assertTrue(summary.playbackResumeRestored)

            assertEquals(1, db.smartPlaylistDao().getAllSmartPlaylistsDirect().size)
            assertEquals(1, db.trackBookmarkDao().getAllBookmarksDirect().size)
            assertEquals(1, db.searchHistoryDao().getSearchHistoryDirect().size)
            assertEquals(185.5f, audioPrefs.getFloat("lastPlayedPositionSec", 0f), 0.01f)
            assertTrue(audioPrefs.getBoolean("isShuffle", false))
            assertTrue(snapshotFile.exists())
            assertTrue(snapshotFile.readText().contains("185.5"))
            assertEquals("{\"eqEnabled\":true}", dspPrefs.getString("route_usb_dac", null))
        } finally {
            db.close()
        }
    }

    @Test
    fun projectM_onCriticalMemoryPressure_destroysNativeAndResumesCleanlyWhenVisible() {
        val initCalls = AtomicInteger(0)
        val renderCalls = AtomicInteger(0)
        val destroyCalls = AtomicInteger(0)
        val bridge = object : ProjectMNative.NativeBridge {
            override fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean {
                initCalls.incrementAndGet()
                return true
            }
            override fun nativeResize(width: Int, height: Int) = Unit
            override fun nativeRender() {
                renderCalls.incrementAndGet()
            }
            override fun nativeAddPcmF32(samples: FloatArray, channels: Int) = Unit
            override fun nativeSetTextureSearchPaths(paths: Array<String>) = Unit
            override fun nativeLoadPreset(path: String, smooth: Boolean): Boolean = true
            override fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean = true
            override fun nativeSetBeatSensitivity(value: Float) = Unit
            override fun nativeSetMeshSize(width: Int, height: Int) = Unit
            override fun nativeSetSoftCutDuration(seconds: Double) = Unit
            override fun nativeGetLastPresetError(): String? = null
            override fun nativeDestroy() {
                destroyCalls.incrementAndGet()
            }
        }
        ProjectMNative.isLoadedOverrideForTesting = true
        ProjectMNative.nativeBridgeOverride = bridge

        val glQueue = ConcurrentLinkedQueue<Runnable>()
        val view = ProjectMGLSurfaceView(context)
        view.glSurfaceHooksForTesting = object : ProjectMGLSurfaceView.GlSurfaceTestHooks {
            override fun queueEvent(action: Runnable) { glQueue.add(action) }
            override fun requestRender() = Unit
            override fun isAttached(): Boolean = true
            override fun queryViewport(outViewport: IntArray): Boolean {
                outViewport[2] = 640
                outViewport[3] = 640
                return true
            }
        }

        // Normal startup -> native initialized and rendering
        view.dispatchAttachedForTesting()
        view.dispatchSurfaceCreatedForTesting()
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlDrawFrameForTesting()
        assertEquals(1, initCalls.get())
        assertEquals(1, renderCalls.get())
        assertTrue(ProjectMNative.isNativeInitialized)

        // Critical memory pressure -> pauses view, tears down native instance, preserves sessionId
        ProjectMGLSurfaceView.onCriticalMemoryPressure()
        while (glQueue.isNotEmpty()) glQueue.poll()?.run()

        assertTrue(view.isPausedForMemoryPressureForTesting())
        assertFalse(ProjectMNative.isNativeInitialized)
        assertEquals(1, destroyCalls.get())
        assertTrue(ProjectMNative.isSessionLiveForTesting(view.sessionIdForTesting()))

        // While still under memory pressure, drawFrame must NOT re-initialize native state
        view.dispatchGlDrawFrameForTesting()
        assertEquals(1, initCalls.get())
        assertEquals(1, renderCalls.get())

        // Safe resume when visible again -> clears pressure pause and re-initializes cleanly
        view.dispatchResumeForTesting()
        assertFalse(view.isPausedForMemoryPressureForTesting())
        view.dispatchGlSurfaceCreatedForTesting()
        view.dispatchGlDrawFrameForTesting()
        assertEquals(2, initCalls.get())
        assertEquals(2, renderCalls.get())
        assertTrue(ProjectMNative.isNativeInitialized)

        view.destroy()
        while (glQueue.isNotEmpty()) glQueue.poll()?.run()
    }

    @Test
    fun shuffleManager_concurrentReadsAndMutations_remainDeadlockFreeAndConsistent() {
        val manager = ShuffleManager()
        val tracks = (1L..40L).map { id ->
            DownloadedTrack(
                id = id,
                title = "Track $id",
                artist = "Artist ${id % 7}",
                album = "Album ${id % 4}",
                durationSeconds = 200,
                format = "FLAC",
                localFilePath = "/music/track_$id.flac"
            )
        }
        manager.setLibraryTracks(tracks)
        manager.setPlaybackContext(
            PlaybackContext(sourceType = PlaybackSourceType.ALL_SONGS, tracks = tracks),
            startIndex = 0,
            shuffle = true
        )

        val failure = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(4)
        val workers = listOf(
            Thread {
                try {
                    repeat(150) { i ->
                        manager.addToExplicitQueue(listOf(tracks[i % tracks.size]))
                        manager.moveTrackInQueue(0, 0)
                        manager.removeTrackAtIndex(0)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(150) {
                        manager.advanceToNextEntry(androidx.media3.common.Player.REPEAT_MODE_ALL, null)
                        manager.getUpcomingQueueEntries(10)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(100) { i ->
                        manager.setLibraryTracks(tracks)
                        manager.recordTrackPlayed(tracks[i % tracks.size])
                        manager.balanceTracksWithArtistPriorityQueue(tracks.take(12))
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(150) {
                        manager.getExplicitQueueEntries()
                        manager.getShuffledEntries()
                        manager.getLibraryTracks()
                        manager.saveQueueState()
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        )
        workers.forEach { it.start() }
        assertTrue("ShuffleManager concurrency stress timed out (potential deadlock)", latch.await(15, TimeUnit.SECONDS))
        val err = failure.get()
        if (err != null) throw AssertionError("Unexpected concurrency failure in ShuffleManager", err)
        assertTrue(manager.getQueueRevision() > 1L)
    }

    @Test
    fun replayGainEngine_clampsExtremeGainsAndSanitizesNaNAndInfinity() {
        val nanTrack = DownloadedTrack(
            id = 1L,
            title = "NaN Gain",
            artist = "Artist",
            album = "Album",
            durationSeconds = 180,
            loudnessLufs = Float.NaN,
            truePeakDb = Float.NaN
        )
        val prevPreventClipping = com.anuj.obsidian.audio.replaygain.ReplayGainEngine.preventClipping
        try {
            val nanMult = com.anuj.obsidian.audio.replaygain.ReplayGainEngine.calculateVolumeMultiplier(
                context = null,
                track = nanTrack,
                isAlbumContext = false,
                mode = com.anuj.obsidian.audio.replaygain.ReplayGainMode.TRACK_GAIN,
                customPreampDb = Float.NaN
            )
            assertTrue("NaN ReplayGain tags must produce finite multiplier", nanMult.isFinite())
            assertEquals(1.0f, nanMult, 0.001f)

            // Extremely quiet LUFS (-99 LUFS -> +81 dB raw gain) + +99 dB preamp must clamp to +12 dB total
            com.anuj.obsidian.audio.replaygain.ReplayGainEngine.preventClipping = false
            val quietTrack = nanTrack.copy(id = 2L, loudnessLufs = -99.0f, truePeakDb = 0.0f)
            val highMult = com.anuj.obsidian.audio.replaygain.ReplayGainEngine.calculateVolumeMultiplier(
                context = null,
                track = quietTrack,
                isAlbumContext = false,
                mode = com.anuj.obsidian.audio.replaygain.ReplayGainMode.TRACK_GAIN,
                customPreampDb = 99.0f
            )
            val maxExpected = Math.pow(10.0, 12.0 / 20.0).toFloat().coerceIn(0.05f, 3.0f)
            assertTrue(highMult.isFinite())
            assertEquals(maxExpected, highMult, 0.01f)
            assertEquals(12.0f, com.anuj.obsidian.audio.replaygain.ReplayGainEngine.sanitizeGainDb(99.0f) ?: 0f, 0.001f)
            assertEquals(-24.0f, com.anuj.obsidian.audio.replaygain.ReplayGainEngine.sanitizeGainDb(-99.0f) ?: 0f, 0.001f)
            assertEquals(null, com.anuj.obsidian.audio.replaygain.ReplayGainEngine.sanitizeGainDb(Float.NaN))
            assertEquals(null, com.anuj.obsidian.audio.replaygain.ReplayGainEngine.sanitizePeak(Float.POSITIVE_INFINITY))

            // Extremely loud LUFS (+50 LUFS -> -68 dB raw gain) must clamp to -24 dB minimum
            val loudTrack = nanTrack.copy(id = 3L, loudnessLufs = 50.0f, truePeakDb = 0.0f)
            val lowMult = com.anuj.obsidian.audio.replaygain.ReplayGainEngine.calculateVolumeMultiplier(
                context = null,
                track = loudTrack,
                isAlbumContext = false,
                mode = com.anuj.obsidian.audio.replaygain.ReplayGainMode.TRACK_GAIN,
                customPreampDb = -99.0f
            )
            val minExpected = Math.pow(10.0, -24.0 / 20.0).toFloat().coerceIn(0.05f, 3.0f)
            assertTrue(lowMult.isFinite())
            assertEquals(minExpected, lowMult, 0.005f)
        } finally {
            com.anuj.obsidian.audio.replaygain.ReplayGainEngine.preventClipping = prevPreventClipping
        }
    }

    @Test
    fun extensionRegistryService_validatesSchemaRejectsCleartextAndEnforcesSizeCap() {
        val validJson = """
            [
              {
                "id": "ext-valid-1",
                "name": "Valid Metadata Extension",
                "version": "1.2.0",
                "author": "Obsidian Team",
                "description": "HTTPS metadata index",
                "type": "metadata",
                "iconUrl": "https://example.com/icon.png",
                "downloadUrl": "https://example.com/manifest.json",
                "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
              },
              {
                "id": "../bad-traversal-id",
                "name": "Malicious ID",
                "version": "1.0.0",
                "downloadUrl": "https://example.com/bad.json"
              },
              {
                "id": "ext-insecure-http",
                "name": "Insecure HTTP",
                "version": "1.0.0",
                "iconUrl": "http://insecure.example.com/icon.png",
                "downloadUrl": "http://insecure.example.com/ext.apk",
                "sha256": "not-a-valid-sha256"
              }
            ]
        """.trimIndent()

        val parsed = com.anuj.obsidian.data.remote.ExtensionRegistryService.parseRegistryJson(validJson)
        assertEquals("Invalid traversal ID must be rejected", 2, parsed.size)
        val first = parsed[0]
        assertEquals("ext-valid-1", first.id)
        assertEquals("https://example.com/manifest.json", first.downloadUrl)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", first.sha256)

        val second = parsed[1]
        assertEquals("ext-insecure-http", second.id)
        assertEquals("Non-HTTPS icon URL must be stripped", null, second.iconUrl)
        assertEquals("Non-HTTPS download URL must be stripped", "", second.downloadUrl)
        assertEquals("Invalid SHA-256 must be stripped", "", second.sha256)
    }

    @Test
    fun partyLinkManager_enforcesSessionStreamTokenAndOptionalPin() {
        val token = "a1b2c3d4e5f60718293a4b5c"
        assertFalse(
            "Request without token must be rejected",
            com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio HTTP/1.1",
                expectedToken = token,
                requiredPin = ""
            )
        )
        assertTrue(
            "Request with matching token and no PIN must be authorized",
            com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token HTTP/1.1",
                expectedToken = token,
                requiredPin = ""
            )
        )
        assertFalse(
            "Request with matching token but wrong PIN must be rejected when PIN is enabled",
            com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token&pin=0000 HTTP/1.1",
                expectedToken = token,
                requiredPin = "4829"
            )
        )
        assertTrue(
            "Request with matching token and matching PIN must be authorized",
            com.anuj.obsidian.data.remote.partylink.ObsidianPartyLinkManager.isAuthorizedPartyLinkRequest(
                requestLine = "GET /live-audio?token=$token&pin=4829 HTTP/1.1",
                expectedToken = token,
                requiredPin = "4829"
            )
        )
    }

    @Test
    fun shuffleManager_gaplessPeekAndCommit_restoresContextCleanlyAfterExplicitQueue() {
        val manager = ShuffleManager()
        val tracks = (1L..5L).map { id ->
            DownloadedTrack(
                id = id,
                title = "Context Track $id",
                artist = "Artist",
                album = "Album",
                durationSeconds = 180,
                localFilePath = "/music/ctx_$id.flac"
            )
        }
        val queuedTrack = DownloadedTrack(
            id = 99L,
            title = "Explicit Queued Song",
            artist = "Guest",
            album = "Single",
            durationSeconds = 200,
            localFilePath = "/music/queued_99.flac"
        )

        manager.setPlaybackContext(
            PlaybackContext(sourceType = PlaybackSourceType.ALL_SONGS, tracks = tracks),
            startIndex = 1, // Playing Context Track 2 (index 1)
            shuffle = false
        )
        val currentCtxEntry = manager.getPlaybackContext().entries[1]
        manager.addToExplicitQueue(listOf(queuedTrack))

        // 1. Gapless preload while playing Context Track 2 peeks the explicit queue item
        val peekedQueueEntry = manager.peekNextEntry(androidx.media3.common.Player.REPEAT_MODE_OFF, currentCtxEntry)
        assertEquals(99L, peekedQueueEntry?.track?.id)

        // 2. Media3 auto-transitions into the explicit queue item
        manager.commitEntryTransition(peekedQueueEntry!!)
        assertTrue("Explicit queue item must be consumed on commit", manager.getExplicitQueue().isEmpty())

        // 3. While playing the explicit queue item (which is not in context), gapless preload peeks the next track
        val peekedAfterQueue = manager.peekNextEntry(androidx.media3.common.Player.REPEAT_MODE_OFF, peekedQueueEntry)
        assertEquals(
            "After explicit queue item finishes, playback must return to Context Track 3 (index 2), not restart at Track 1",
            3L,
            peekedAfterQueue?.track?.id
        )

        // 4. Media3 auto-transitions into Context Track 3
        manager.commitEntryTransition(peekedAfterQueue!!)
        assertEquals(2, manager.getPlaybackContext().contextPosition)
    }

    @Test
    fun libraryMetadataEnricher_pagesLargeLibraryAndPersistsResumableProgress() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = context.getSharedPreferences("obsidian_enrichment_progress", Context.MODE_PRIVATE)
            prefs.edit().clear().commit()

            val totalTracks = 560
            val insertedIds = mutableListOf<Long>()
            val expectedNeedingIds = mutableListOf<Long>()
            for (i in 1..totalTracks) {
                val needsWork = (i % 5 == 0) // 112 tracks spread across >1 Room 500-row page
                val id = db.trackDao().insertTrack(
                    DownloadedTrack(
                        title = if (needsWork) "Track $i" else "Mastered Song $i",
                        artist = if (needsWork) "Unknown Artist" else "Artist ${(i % 12) + 1}",
                        album = if (needsWork) "Unknown" else "Album ${(i % 8) + 1}",
                        genre = if (needsWork) "" else "Electronic",
                        releaseDate = if (needsWork) "" else "2024",
                        durationSeconds = 200,
                        albumArtUrl = if (needsWork) "" else "https://example.com/art/$i.jpg",
                        localFilePath = "" // avoid network/codec I/O in unit test
                    )
                )
                insertedIds.add(id)
                if (needsWork) expectedNeedingIds.add(id)
            }

            val enricher = com.anuj.obsidian.audio.fingerprint.LibraryMetadataEnricher(
                context = context,
                trackDao = db.trackDao(),
                coroutineScope = scope
            )
            val needing = enricher.getTracksNeedingEnrichment()
            assertEquals(expectedNeedingIds.size, needing.size)
            assertEquals(expectedNeedingIds.toSet(), needing.map { it.id }.toSet())

            // Simulate resumable progress: first half of needing tracks (56 of 112) already attempted in prior run
            val preAttempted = expectedNeedingIds.take(56).map { it.toString() }.toSet()
            prefs.edit().putStringSet("attempted_track_ids", preAttempted).commit()

            // Pass 1: pause mid-way after 20 unattempted needing tracks and verify progress persists
            enricher.executePagedEnrichmentBlocking(
                trackIds = null,
                autoApply = false,
                pageSize = 75,
                isStoppedCheck = { enricher.progress.value.processedCount >= 20 }
            )

            val pausedState = enricher.progress.value
            assertTrue("Paused enrichment should mark done with cancelled flag", pausedState.isDone)
            assertTrue("Paused enrichment should report cancelled/paused state", pausedState.isCancelled)
            assertEquals("Paused pass should process 20 tracks before stopping", 20, pausedState.processedCount)
            val persistedAfterPause = prefs.getStringSet("attempted_track_ids", emptySet()).orEmpty()
            assertEquals(76, persistedAfterPause.size)

            // Pass 2: resume without stopping and verify only the remaining 36 unattempted needing tracks run
            enricher.executePagedEnrichmentBlocking(
                trackIds = null,
                autoApply = false,
                pageSize = 75
            )

            val state = enricher.progress.value
            assertTrue("Paged enrichment must complete", state.isDone)
            assertFalse(state.isRunning)
            assertFalse(state.isCancelled)
            assertEquals("Only remaining unattempted needing tracks should be processed after resume", 36, state.processedCount)
            val persistedAfterComplete = prefs.getStringSet("attempted_track_ids", emptySet()).orEmpty()
            assertTrue("Completed enrichment clears attempted_track_ids progress state", persistedAfterComplete.isEmpty())
        } finally {
            context.getSharedPreferences("obsidian_enrichment_progress", Context.MODE_PRIVATE)
                .edit().clear().commit()
            db.close()
        }
    }

    @Test
    fun mediaLibraryTree_paginatesAndAggregatesAcrossMultipleRoomPagesWithoutFullLoad() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val totalTracks = 530
            val trackIds = mutableListOf<Long>()
            for (i in 1..totalTracks) {
                val id = db.trackDao().insertTrack(
                    DownloadedTrack(
                        title = if (i == 525) "Midnight Horizon Special" else "Catalog Song $i",
                        artist = "Artist ${(i % 5) + 1}",
                        album = "Album ${(i % 10) + 1}",
                        genre = if (i % 2 == 0) "Ambient" else "Rock",
                        durationSeconds = 210,
                        format = if (i % 3 == 0) "FLAC" else "MP3",
                        bitDepth = if (i % 3 == 0) "24-bit" else "16-bit",
                        sampleRate = if (i % 3 == 0) "96 kHz" else "44.1 kHz",
                        isFavorite = (i <= 15 || i == 525),
                        localFilePath = "/music/catalog_$i.flac"
                    )
                )
                trackIds.add(id)
            }

            val pid = db.playlistDao().insertPlaylist(
                com.anuj.obsidian.data.model.Playlist(name = "Night Drive", description = "Auto test")
            )
            db.playlistDao().insertPlaylistTracks(
                listOf(
                    com.anuj.obsidian.data.model.PlaylistTrack(playlistId = pid, trackId = trackIds[520], orderIndex = 0),
                    com.anuj.obsidian.data.model.PlaylistTrack(playlistId = pid, trackId = trackIds[5], orderIndex = 1)
                )
            )

            val rootRes = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.getChildrenWithDaos(
                parentId = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.ROOT_ID,
                page = 0,
                pageSize = 20,
                params = null,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao()
            )
            val rootItems = rootRes.value!!
            assertTrue(rootItems.any { it.mediaMetadata.title.toString() == "All Songs ($totalTracks)" })

            // Page 2 of All Songs (items 400..529 -> 130 items)
            val allPage2 = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.getChildrenWithDaos(
                parentId = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.NODE_ALL_SONGS,
                page = 2,
                pageSize = 200,
                params = null,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao()
            ).value!!
            assertEquals(130, allPage2.size)

            // Favorites span across the 500-row boundary (15 + 1 = 16 tracks)
            val favs = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.getChildrenWithDaos(
                parentId = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.NODE_FAVORITES,
                page = 0,
                pageSize = 50,
                params = null,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao()
            ).value!!
            assertEquals(16, favs.size)

            // Album aggregation across all 530 tracks yields all 10 distinct albums
            val albums = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.getChildrenWithDaos(
                parentId = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.NODE_ALBUMS,
                page = 0,
                pageSize = 20,
                params = null,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao()
            ).value!!
            assertEquals(10, albums.size)

            // Playlist preserves explicit position order via chunked track lookup
            val plItems = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.getChildrenWithDaos(
                parentId = "playlist:$pid",
                page = 0,
                pageSize = 20,
                params = null,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao()
            ).value!!
            assertEquals(listOf("track:${trackIds[520]}", "track:${trackIds[5]}"), plItems.map { it.mediaId })

            // Search reaches tracks past row 500
            val searchRes = com.anuj.obsidian.ui.player.ObsidianMediaLibraryTree.searchTracksWithDao(
                query = "Midnight Horizon",
                page = 0,
                pageSize = 20,
                params = null,
                trackDao = db.trackDao()
            ).value!!
            assertEquals(1, searchRes.size)
            assertEquals("Midnight Horizon Special", searchRes.first().mediaMetadata.title.toString())
        } finally {
            db.close()
        }
    }

    @Test
    fun appDatabase_resolveDatabaseNameWithSafeMigration_preservesRealSqliteWalRowsAndRecoversInterruptedCopy() {
        val canonical = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        val legacy = context.getDatabasePath(AppDatabase.LEGACY_DATABASE_NAME)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            File("${canonical.absolutePath}$suffix").delete()
            File("${legacy.absolutePath}$suffix").delete()
        }
        legacy.parentFile?.mkdirs()

        val legacyDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(legacy, null)
        legacyDb.enableWriteAheadLogging()
        try {
            legacyDb.execSQL("CREATE TABLE IF NOT EXISTS legacy_tracks (id INTEGER PRIMARY KEY, title TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO legacy_tracks (id, title) VALUES (1, 'First Studio Track')")
            legacyDb.execSQL("INSERT INTO legacy_tracks (id, title) VALUES (2, 'Uncheckpointed WAL Track')")

            // Simulate an interrupted earlier migration that left a truncated canonical stub.
            canonical.writeBytes("corrupt-partial".toByteArray())

            val resolved = AppDatabase.resolveDatabaseNameWithSafeMigration(context)
            assertEquals(AppDatabase.DATABASE_NAME, resolved)
            assertTrue(canonical.exists())
            assertFalse("Legacy DB should be removed after verified migration", legacy.exists())
        } finally {
            runCatching { legacyDb.close() }
        }

        val canonicalDb = android.database.sqlite.SQLiteDatabase.openDatabase(
            canonical.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        )
        try {
            val titles = mutableListOf<String>()
            canonicalDb.rawQuery("SELECT title FROM legacy_tracks ORDER BY id ASC", null).use { cursor ->
                while (cursor.moveToNext()) {
                    titles.add(cursor.getString(0))
                }
            }
            assertEquals(listOf("First Studio Track", "Uncheckpointed WAL Track"), titles)
        } finally {
            runCatching { canonicalDb.close() }
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                File("${canonical.absolutePath}$suffix").delete()
                File("${legacy.absolutePath}$suffix").delete()
            }
        }
    }

    @Test
    fun appDatabase_resolveDatabaseNameWithSafeMigration_rollsBackAndKeepsLegacyOnVerificationFailure() {
        val canonical = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        val legacy = context.getDatabasePath(AppDatabase.LEGACY_DATABASE_NAME)
        for (suffix in listOf("", "-wal", "-shm", "-journal", ".migrating_tmp", ".rollback_bak")) {
            File("${canonical.absolutePath}$suffix").delete()
            File("${legacy.absolutePath}$suffix").delete()
        }
        legacy.parentFile?.mkdirs()

        val legacyDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(legacy, null)
        try {
            legacyDb.execSQL("CREATE TABLE IF NOT EXISTS rollback_check (id INTEGER PRIMARY KEY, label TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO rollback_check (id, label) VALUES (42, 'Intact Legacy Row')")
        } finally {
            legacyDb.close()
        }

        AppDatabase.failStageVerificationForTesting = true
        try {
            val resolved = AppDatabase.resolveDatabaseNameWithSafeMigration(context)
            assertEquals(AppDatabase.LEGACY_DATABASE_NAME, resolved)
            assertTrue("Legacy DB must remain intact on failed verification", legacy.exists())
            assertFalse("Failed staged migration must not promote canonical DB", canonical.exists())
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                assertFalse(File("${canonical.absolutePath}$suffix.migrating_tmp").exists())
                assertFalse(File("${canonical.absolutePath}$suffix.rollback_bak").exists())
            }

            val reopened = android.database.sqlite.SQLiteDatabase.openDatabase(
                legacy.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY
            )
            try {
                reopened.rawQuery("SELECT label FROM rollback_check WHERE id = 42", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Intact Legacy Row", cursor.getString(0))
                }
            } finally {
                reopened.close()
            }
        } finally {
            AppDatabase.failStageVerificationForTesting = false
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                File("${canonical.absolutePath}$suffix").delete()
                File("${legacy.absolutePath}$suffix").delete()
            }
        }
    }

    @Test
    fun fastAlbumArtHelper_concurrentClearNegativeCaches_isThreadSafe() {
        val tracks = (1L..30L).map { id ->
            DownloadedTrack(
                id = id,
                title = "Missing Art Track $id",
                artist = "Artist $id",
                album = "Album $id",
                durationSeconds = 180,
                localFilePath = "/nonexistent/path/track_$id.flac"
            )
        }
        val failure = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(4)
        val workers = listOf(
            Thread {
                try {
                    repeat(150) { i ->
                        com.anuj.obsidian.data.local.FastAlbumArtHelper.resolveArtworkPathSync(
                            context = context,
                            track = tracks[i % tracks.size],
                            allowNetworkLookup = false
                        )
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(150) {
                        com.anuj.obsidian.data.local.FastAlbumArtHelper.clearNegativeCaches()
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(150) { i ->
                        com.anuj.obsidian.data.local.FastAlbumArtHelper.peekCachedArtworkPath(
                            track = tracks[i % tracks.size],
                            allowNetworkLookup = false,
                            requireFullLocalScan = false
                        )
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            },
            Thread {
                try {
                    repeat(150) { i ->
                        com.anuj.obsidian.data.local.FastAlbumArtHelper.clearNegativeCacheForTrack(
                            track = tracks[i % tracks.size],
                            clearFullNegative = (i % 2 == 0)
                        )
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        )
        workers.forEach { it.start() }
        assertTrue(
            "FastAlbumArtHelper concurrent cache clearing timed out",
            latch.await(15, TimeUnit.SECONDS)
        )
        val err = failure.get()
        if (err != null) {
            throw AssertionError("Unexpected concurrency exception in FastAlbumArtHelper", err)
        }
    }
}


