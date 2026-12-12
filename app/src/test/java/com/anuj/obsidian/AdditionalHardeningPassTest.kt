package com.anuj.obsidian

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.unified.ExtractionCandidate
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.repository.DownloadRepository
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.LyricsRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdditionalHardeningPassTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    private class FakeYtDlpEngine(
        private val onDownload: suspend (
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ) -> YtDlpDownloadResult
    ) : YtDlpEngine {
        val downloadCalls = AtomicInteger(0)
        private val _status = MutableStateFlow(
            YtDlpEngineStatus(
                isInitialized = true,
                isAvailable = true,
                ytDlpVersion = "2026.12.6",
                ytDlpEjsVersion = "0.9.0",
                pythonVersion = "3.11.8",
                jsRuntimeAvailable = true,
                jsRuntimeLabel = "AndroidJS"
            )
        )
        override val status: StateFlow<YtDlpEngineStatus> = _status
        override suspend fun ensureInitialized(): YtDlpEngineStatus = _status.value
        override suspend fun reloadRuntime(): YtDlpEngineStatus = _status.value
        override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse =
            YtDlpSearchResponse(ok = true, tracks = emptyList())
        override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse =
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ): YtDlpDownloadResult {
            downloadCalls.incrementAndGet()
            return onDownload(url, outputDir, fileStem, audioQualityId, preferredExt, onProgress)
        }
    }

    private fun writeValidM4aFixture(target: File, sizeBytes: Int = 65_536): File {
        target.parentFile?.mkdirs()
        val data = ByteArray(sizeBytes) { ((it * 31) and 0xFF).toByte() }
        val header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte(),
            0x00, 0x00, 0x00, 0x00, 'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )
        System.arraycopy(header, 0, data, 0, header.size)
        target.writeBytes(data)
        return target
    }

    private fun registerGenerousStatsForAllAppDirs(extraDir: File? = null) {
        val dirs = buildList {
            add(context.cacheDir)
            add(File(context.cacheDir, "TempMusic"))
            add(context.filesDir)
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { add(it) }
            if (extraDir != null) add(extraDir)
        }
        dirs.forEach { dir ->
            dir.mkdirs()
            ShadowStatFs.registerStats(dir, 500_000, 500_000, 500_000)
        }
    }

    private fun cleanRecoveryArtifacts() {
        UnifiedTrackCandidateStore.clear()
        CrashLoopManager.restartWithoutWiping(context)
        CrashLoopManager.onProcessStartupReset()
        File(context.filesDir, "recovery_backups").deleteRecursively()
        val canonical = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        val legacy = context.getDatabasePath(AppDatabase.LEGACY_DATABASE_NAME)
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            File("${canonical.absolutePath}$suffix").delete()
            File("${legacy.absolutePath}$suffix").delete()
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ShadowStatFs.reset()
        cleanRecoveryArtifacts()
    }

    @After
    fun tearDown() {
        scope.cancel()
        ShadowStatFs.reset()
        cleanRecoveryArtifacts()
    }

    @Test
    fun crashLoopDetection_gatesHealthyResetOn30SecondWindowAndCriticalStartup() {
        val t0 = 5_000_000L
        CrashLoopManager.recordStartupCrash(context, "Crash 1", nowMs = t0)
        CrashLoopManager.recordStartupCrash(context, "Crash 2", nowMs = t0 + 10_000L)
        CrashLoopManager.recordStartupCrash(context, "Crash 3", nowMs = t0 + 25_000L)
        assertTrue(CrashLoopManager.readState(context).isCrashLoopActive)
        assertEquals(3, CrashLoopManager.readState(context).consecutiveStartupCrashes)

        // 5s after launch must NOT reset the crash counter even if startup init finished.
        assertFalse(
            CrashLoopManager.markHealthyLaunch(
                context = context,
                elapsedSinceStartMs = 5_000L,
                criticalStartupCompleted = true
            )
        )
        assertEquals(3, CrashLoopManager.readState(context).consecutiveStartupCrashes)
        assertTrue(CrashLoopManager.readState(context).isCrashLoopActive)

        // Past 30s but BEFORE critical startup completed must also refuse reset.
        assertFalse(
            CrashLoopManager.markHealthyLaunch(
                context = context,
                elapsedSinceStartMs = CrashLoopManager.STARTUP_CRASH_WINDOW_MS + 1_000L,
                criticalStartupCompleted = false
            )
        )
        assertEquals(3, CrashLoopManager.readState(context).consecutiveStartupCrashes)

        // Window boundary consistency matches ObsidianCrashLogger startup window (30s).
        assertTrue(CrashLoopManager.isWithinStartupCrashWindow(CrashLoopManager.STARTUP_CRASH_WINDOW_MS))
        assertFalse(CrashLoopManager.isWithinStartupCrashWindow(CrashLoopManager.STARTUP_CRASH_WINDOW_MS + 1L))

        // Only when BOTH critical startup completed AND >= 30s elapsed does markHealthyLaunch reset.
        assertTrue(
            CrashLoopManager.markHealthyLaunch(
                context = context,
                elapsedSinceStartMs = CrashLoopManager.STARTUP_CRASH_WINDOW_MS,
                criticalStartupCompleted = true
            )
        )
        val after = CrashLoopManager.readState(context)
        assertFalse(after.isCrashLoopActive)
        assertEquals(0, after.consecutiveStartupCrashes)
    }

    @Test
    fun safeCrashRecoveryBackup_quiescesWalVerifiesFilesAndDeletesOnlyOnVerifiedSuccess() {
        val dbFile = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()

        val sqliteDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqliteDb.enableWriteAheadLogging()
        sqliteDb.execSQL("CREATE TABLE IF NOT EXISTS user_notes (id INTEGER PRIMARY KEY, label TEXT NOT NULL)")
        sqliteDb.execSQL("INSERT INTO user_notes (id, label) VALUES (1, 'WAL Recovery Verified')")
        // Leave sqliteDb open so quiesceDatabase callback verifies quiesce-before-backup behavior.

        val userPrefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        userPrefs.edit().putString("favorite_theme", "midnight_oled").commit()

        var quiesced = false
        val result = CrashLoopManager.backupAndResetAppData(
            context = context,
            nowMs = 1_750_000_000_000L,
            quiesceDatabase = {
                quiesced = true
                runCatching {
                    sqliteDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                }
                sqliteDb.close()
            }
        )

        assertTrue("Expected Room/SQLite quiesce before backup", quiesced)
        assertTrue("Expected verified backup + reset to succeed: ${result.errorMessage}", result.success)
        assertNotNull(result.backupDir)
        assertTrue(result.backedUpPrefsCount >= 1)
        assertTrue(result.backedUpDbFilesCount >= 1)

        val backedUpDb = File(File(result.backupDir, "databases"), AppDatabase.DATABASE_NAME)
        val backedUpPrefs = File(File(result.backupDir, "shared_prefs"), "obsidian_audio_prefs.xml")
        assertTrue(backedUpDb.isFile && backedUpDb.length() > 0L)
        assertTrue(backedUpPrefs.isFile && backedUpPrefs.readText().contains("midnight_oled"))
        assertFalse("Live database should be removed only after verified backup", dbFile.exists())
        assertFalse(File("${dbFile.absolutePath}-wal").exists())
        assertFalse(File("${dbFile.absolutePath}-shm").exists())

        // Verify backed-up database is readable and retains the committed WAL row.
        val verifyDb = SQLiteDatabase.openDatabase(backedUpDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            verifyDb.rawQuery("SELECT label FROM user_notes WHERE id = 1", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("WAL Recovery Verified", cursor.getString(0))
            }
        } finally {
            verifyDb.close()
        }
    }

    @Test
    fun safeCrashRecoveryBackup_preservesOriginalDataAndReportsFailureWhenBackupCannotBeVerified() {
        val dbFile = context.getDatabasePath(AppDatabase.DATABASE_NAME)
        dbFile.parentFile?.mkdirs()
        // Corrupt >100-byte DB payload fails PRAGMA quick_check during staged backup verification.
        val corruptPayload = ByteArray(256) { (it * 7).toByte() }
        dbFile.writeBytes(corruptPayload)

        val userPrefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        userPrefs.edit().putString("preserve_key", "do_not_lose").commit()

        val result = CrashLoopManager.backupAndResetAppData(
            context = context,
            nowMs = 1_750_000_001_000L
        )

        assertFalse("Reset must fail when DB backup verification fails", result.success)
        assertNull(result.backupDir)
        assertFalse(result.errorMessage.isNullOrBlank())
        assertTrue("Original database file must be preserved when backup fails", dbFile.exists())
        assertEquals(corruptPayload.size.toLong(), dbFile.length())
        assertEquals("do_not_lose", userPrefs.getString("preserve_key", null))

        // No dangling staging directories left behind
        val backupRoot = File(context.filesDir, "recovery_backups")
        val dangling = backupRoot.listFiles()?.filter { it.name.startsWith(".staging_backup_") }.orEmpty()
        assertTrue("Staging directories should be cleaned up on failure", dangling.isEmpty())
    }

    @Test
    fun appDatabase_quiesceAndCloseForReset_closesActiveSingleton() {
        val instance = AppDatabase.getDatabase(context, scope)
        assertTrue(instance.isOpen)
        AppDatabase.quiesceAndCloseForReset()
        assertFalse("Singleton Room DB must be closed after quiesceAndCloseForReset()", instance.isOpen)
    }

    @Test
    fun wifiOnlyPolicy_failsClosedOnUnknownCellularAndMeteredAllowsUnmeteredWifiAndEthernet() {
        // Pure capability matrix verification
        val cellular = DownloadRepository.evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport = false,
            hasEthernetTransport = false,
            hasCellularTransport = true,
            isActiveNetworkMetered = true
        )
        assertFalse(cellular.allowed)
        assertTrue(cellular.blockedReason!!.contains("cellular", ignoreCase = true))

        val unknownTransport = DownloadRepository.evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport = false,
            hasEthernetTransport = false,
            hasCellularTransport = false,
            isActiveNetworkMetered = false
        )
        assertFalse(unknownTransport.allowed)

        val meteredWifi = DownloadRepository.evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport = true,
            hasEthernetTransport = false,
            hasCellularTransport = false,
            isActiveNetworkMetered = true
        )
        assertFalse(meteredWifi.allowed)
        assertTrue(meteredWifi.blockedReason!!.contains("metered", ignoreCase = true))

        val unmeteredWifi = DownloadRepository.evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport = true,
            hasEthernetTransport = false,
            hasCellularTransport = false,
            isActiveNetworkMetered = false
        )
        assertTrue(unmeteredWifi.allowed)

        val unmeteredEthernet = DownloadRepository.evaluateWifiOnlyNetworkCapabilities(
            hasWifiTransport = false,
            hasEthernetTransport = true,
            hasCellularTransport = false,
            isActiveNetworkMetered = false
        )
        assertTrue(unmeteredEthernet.allowed)
    }

    @Test
    fun wifiOnlyEnforcement_failsClosedWhenActiveNetworkUnavailableAndAllowsTempStreams() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        registerGenerousStatsForAllAppDirs()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val initialNetwork = cm.activeNetwork
            // 1. Force unavailable active network -> evaluateWifiOnlyNetworkPolicy MUST fail closed
            shadowOf(cm).setNetworkCapabilities(initialNetwork, null)
            shadowOf(cm).setActiveNetworkInfo(null)

            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)
            settingsRepo.updateSettings {
                it.copy(
                    downloadFormat = "M4A",
                    downloadOverWifiOnly = true,
                    autoRetryFailed = false
                )
            }
            val lyricsRepo = LyricsRepository(context, db.trackDao(), db.cachedLyricDao(), settingsRepo.settings)
            val scannerRepo = LibraryScannerRepository(context, db.trackDao(), settingsRepo, repoScope)

            val fakeEngine = FakeYtDlpEngine { url, outputDir, fileStem, _, _, _ ->
                val written = writeValidM4aFixture(File(outputDir, "$fileStem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = written.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = written.length(),
                    videoId = "wifiTest01",
                    webpageUrl = url,
                    title = "Wifi Policy Song",
                    artist = "Auvelis Artist",
                    durationSeconds = 180
                )
            }
            val item = SearchResultItem(
                id = "yt_wifiTest01",
                title = "Wifi Policy Song",
                artist = "Auvelis Artist",
                album = "Single",
                durationSeconds = 180,
                coverUrl = "",
                provider = "YouTube (yt-dlp)"
            )
            UnifiedTrackCandidateStore.registerRecord(
                UnifiedTrackRecord(
                    primaryItem = item,
                    canonicalKey = "wifi policy song__auvelis artist__",
                    candidates = listOf(
                        ExtractionCandidate(
                            providerId = "yt-dlp",
                            providerLabel = "YouTube (yt-dlp)",
                            providerType = ExtractionProviderType.YT_DLP,
                            sourceTrackId = item.id,
                            sourceUrl = "https://www.youtube.com/watch?v=wifiTest01",
                            youtubeVideoId = "wifiTest01",
                            title = item.title,
                            artist = item.artist,
                            durationSeconds = 180
                        )
                    )
                )
            )

            val repo = DownloadRepository(
                context = context,
                downloadDao = db.downloadDao(),
                trackDao = db.trackDao(),
                settingsRepository = settingsRepo,
                lyricsRepository = lyricsRepo,
                libraryScannerRepository = scannerRepo,
                scope = repoScope,
                ytDlpEngineProvider = { fakeEngine }
            )

            val policyCheck = repo.evaluateWifiOnlyNetworkPolicy()
            assertFalse("Unknown/null active network must fail closed", policyCheck.allowed)

            // 2. Permanent download is blocked cleanly without launching yt-dlp
            repo.startDownload(
                title = "Wifi Policy Song",
                artist = "Auvelis Artist",
                album = "Single",
                albumArtUrl = "NO_ART",
                quality = "lossless",
                lyrics = "[00:01.00] lyric",
                isrc = "",
                streamUrl = "",
                durationSeconds = 180,
                isTemp = false,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = item.id
            )
            val errDeadline = System.currentTimeMillis() + 5_000L
            var failedPermTask = db.downloadDao().getAllTasks().first().firstOrNull {
                it.title == "Wifi Policy Song" && it.status == DownloadStatus.FAILED
            }
            while (failedPermTask == null && System.currentTimeMillis() < errDeadline) {
                delay(50)
                failedPermTask = db.downloadDao().getAllTasks().first().firstOrNull {
                    it.title == "Wifi Policy Song" && it.status == DownloadStatus.FAILED
                }
            }
            assertNotNull("Expected Wi-Fi only failure task", failedPermTask)
            assertTrue(failedPermTask!!.errorMessage.orEmpty().contains("Wi-Fi Only", ignoreCase = true))
            assertEquals(0, fakeEngine.downloadCalls.get())

            // 3. Temporary playback cache stream (isTemp = true) is NOT blocked by downloadOverWifiOnly
            var tempCompleted: String? = null
            repo.startDownload(
                title = "Wifi Policy Temp Song",
                artist = "Auvelis Artist",
                album = "Single",
                albumArtUrl = "NO_ART",
                quality = "lossless",
                lyrics = "[00:01.00] lyric",
                isrc = "",
                streamUrl = "",
                durationSeconds = 180,
                isTemp = true,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = item.id,
                onComplete = { tempCompleted = it }
            )
            val tempDeadline = System.currentTimeMillis() + 5_000L
            while (tempCompleted == null && System.currentTimeMillis() < tempDeadline) {
                delay(50)
            }
            assertNotNull("Temp playback cache must still work when downloadOverWifiOnly = true", tempCompleted)
            assertEquals(1, fakeEngine.downloadCalls.get())

            // 4. Cellular capability set also fails closed
            if (initialNetwork != null) {
                val caps = ShadowNetworkCapabilities.newInstance()
                shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                shadowOf(cm).setNetworkCapabilities(initialNetwork, caps)
                assertFalse(repo.evaluateWifiOnlyNetworkPolicy().allowed)
            }
        } finally {
            repoScope.cancel()
            db.close()
        }
    }

    @Test
    fun storagePreflight_estimatesDynamicallyFailsClosedAndAbortsOnStreamingExhaustion() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val outDir = File(context.cacheDir, "storage_preflight_out").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            // Dynamic size scaling checks
            val mp3Short = DownloadRepository.estimateRequiredAudioBytes("mp3_320", 180, "mp3")
            val flacShort = DownloadRepository.estimateRequiredAudioBytes("lossless", 180, "flac")
            val hiRes96 = DownloadRepository.estimateRequiredAudioBytes("hi_res_96", 180, "flac")
            val hiRes192Long = DownloadRepository.estimateRequiredAudioBytes("hi_res_192", 600, "flac")
            assertTrue(mp3Short < flacShort)
            assertTrue(flacShort < hiRes96)
            assertTrue(hiRes96 < hiRes192Long)

            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)
            settingsRepo.updateSettings {
                it.copy(
                    downloadFormat = "M4A",
                    storagePath = outDir.absolutePath,
                    downloadDestinationMode = "APP_MUSIC",
                    downloadOverWifiOnly = false,
                    autoRetryFailed = false
                )
            }
            val lyricsRepo = LyricsRepository(context, db.trackDao(), db.cachedLyricDao(), settingsRepo.settings)
            val scannerRepo = LibraryScannerRepository(context, db.trackDao(), settingsRepo, repoScope)

            val fakeEngine = FakeYtDlpEngine { url, outputDir, fileStem, _, _, onProgress ->
                val partial = writeValidM4aFixture(File(outputDir, "$fileStem.m4a"), sizeBytes = 32_768)
                // Drop cache free space to ~400 KB mid-stream (< 2 MB exhaustion floor)
                ShadowStatFs.registerStats(context.cacheDir, 256, 100, 100)
                onProgress(YtDlpDownloadProgress(16_384L, 65_536L, 120_000f, 1, "downloading"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = partial.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = partial.length(),
                    videoId = "storageTest01",
                    webpageUrl = url,
                    title = "Storage Exhausted Song",
                    artist = "Auvelis Artist",
                    durationSeconds = 200
                )
            }

            val repo = DownloadRepository(
                context = context,
                downloadDao = db.downloadDao(),
                trackDao = db.trackDao(),
                settingsRepository = settingsRepo,
                lyricsRepository = lyricsRepo,
                libraryScannerRepository = scannerRepo,
                scope = repoScope,
                ytDlpEngineProvider = { fakeEngine }
            )

            // 1. Non-directory path fails closed in probeStorageDirectory
            val blockedAsFile = File(context.cacheDir, "not_a_dir").apply { writeText("file") }
            val badProbe = repo.probeStorageDirectory(blockedAsFile, "destination")
            assertFalse(badProbe.accessible)
            assertNotNull(badProbe.failureReason)

            // 2. Low storage on destination causes preflight failure
            registerGenerousStatsForAllAppDirs(outDir)
            ShadowStatFs.registerStats(outDir, 1000, 1, 4_096) // only 4 KB free
            val lowSpacePreflight = repo.checkStoragePreflight(
                tempDir = context.cacheDir,
                destDir = outDir,
                quality = "lossless",
                durationSeconds = 200,
                targetExt = "flac",
                isTemp = false
            )
            assertFalse(lowSpacePreflight.allowed)
            assertNotNull(lowSpacePreflight.failureReason)

            // 3. Streaming storage exhaustion cancels stream cleanly, deletes temp file, marks FAILED
            registerGenerousStatsForAllAppDirs(outDir)
            val exhaustItem = SearchResultItem(
                id = "yt_storageTest01",
                title = "Storage Exhausted Song",
                artist = "Auvelis Artist",
                album = "Single",
                durationSeconds = 200,
                coverUrl = "",
                provider = "YouTube (yt-dlp)"
            )
            UnifiedTrackCandidateStore.registerRecord(
                UnifiedTrackRecord(
                    primaryItem = exhaustItem,
                    canonicalKey = "storage exhausted song__auvelis artist__",
                    candidates = listOf(
                        ExtractionCandidate(
                            providerId = "yt-dlp",
                            providerLabel = "YouTube (yt-dlp)",
                            providerType = ExtractionProviderType.YT_DLP,
                            sourceTrackId = exhaustItem.id,
                            sourceUrl = "https://www.youtube.com/watch?v=storageTest01",
                            youtubeVideoId = "storageTest01",
                            title = exhaustItem.title,
                            artist = exhaustItem.artist,
                            durationSeconds = 200
                        )
                    )
                )
            )
            repo.startDownload(
                title = "Storage Exhausted Song",
                artist = "Auvelis Artist",
                album = "Single",
                albumArtUrl = "NO_ART",
                quality = "lossless",
                lyrics = "[00:01.00] lyric",
                isrc = "",
                streamUrl = "",
                durationSeconds = 200,
                isTemp = false,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = exhaustItem.id
            )
            val deadline = System.currentTimeMillis() + 6_000L
            var failedTask = db.downloadDao().getAllTasks().first().firstOrNull {
                it.title == "Storage Exhausted Song" && it.status == DownloadStatus.FAILED
            }
            while (failedTask == null && System.currentTimeMillis() < deadline) {
                delay(50)
                failedTask = db.downloadDao().getAllTasks().first().firstOrNull {
                    it.title == "Storage Exhausted Song" && it.status == DownloadStatus.FAILED
                }
            }
            assertNotNull("Exhausted task must remain persisted as FAILED (not silently deleted as cancelled)", failedTask)
            assertEquals(DownloadStatus.FAILED, failedTask?.status)
            assertFalse("No incomplete destination file should remain in outDir", outDir.listFiles().orEmpty().any { it.extension == "m4a" })
        } finally {
            repoScope.cancel()
            outDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun downloadNotificationIds_avoidModuloCollisionsAndRemainValid() {
        val ids = listOf(
            DownloadRepository.notificationIdForTask(5L),
            DownloadRepository.notificationIdForTask(1_005L),
            DownloadRepository.notificationIdForTask(2_005L),
            DownloadRepository.notificationIdForTask(2_000_000_005L),
            DownloadRepository.notificationIdForTask(Long.MAX_VALUE)
        )
        assertEquals("Notification IDs for congruent task IDs mod 1000 must be distinct", ids.size, ids.toSet().size)
        assertTrue("Notification IDs must stay strictly positive", ids.all { it > 0 })
        assertNotEquals(
            DownloadRepository.notificationIdForTask(5L),
            DownloadRepository.notificationIdForTask(1_005L)
        )
    }
}
