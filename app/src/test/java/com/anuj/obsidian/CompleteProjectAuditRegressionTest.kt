package com.anuj.obsidian

import android.content.Context
import android.os.Environment
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry
import com.anuj.obsidian.data.model.ProgressiveSession
import com.anuj.obsidian.data.model.ProgressiveSessionState
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.nas.LanHttpTransport
import com.anuj.obsidian.data.remote.unified.ExtractionCandidate
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.AutoUpdateDenyReason
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAutoUpdateWorker
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompleteProjectAuditRegressionTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        tempRoot = File(context.cacheDir, "audit_regression_${System.nanoTime()}").apply { mkdirs() }
        ShadowStatFs.reset()
        UnifiedTrackCandidateStore.clear()
    }

    @After
    fun tearDown() {
        scope.cancel()
        ShadowStatFs.reset()
        UnifiedTrackCandidateStore.clear()
        tempRoot.deleteRecursively()
        for (id in 9000L..9100L) {
            ProgressiveDownloadSessionRegistry.removeSession(id)
        }
    }

    private fun registerGenerousStats() {
        listOf(
            context.cacheDir,
            File(context.cacheDir, "TempMusic"),
            context.filesDir,
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
            tempRoot
        ).filterNotNull().forEach { dir ->
            dir.mkdirs()
            ShadowStatFs.registerStats(dir, 500_000, 500_000, 500_000)
        }
    }

    @Test
    fun libraryScanner_incompleteTraversalLimit_skipsPruningAndReportsIncomplete() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepo = SettingsRepository(context, db.trackDao(), scope)
            val scannerRepo = LibraryScannerRepository(context, db.trackDao(), settingsRepo, scope)

            val musicRoot = File(tempRoot, "scan_limit_root").apply { mkdirs() }
            val subDir = File(musicRoot, "disc1").apply { mkdirs() }
            File(subDir, "deep_track.flac").writeBytes(ByteArray(256) { 1 })

            // Pre-existing DB entry inside the folder whose file was deleted on disk
            val staleTrackPath = File(musicRoot, "previously_indexed_missing.flac").absolutePath
            db.trackDao().insertTrack(
                DownloadedTrack(
                    title = "Existing Missing",
                    artist = "Artist",
                    album = "Album",
                    durationSeconds = 180,
                    localFilePath = staleTrackPath
                )
            )

            // Force maxDepthLimit = 0 so disc1/ cannot be traversed -> scan is incomplete and must NOT prune
            val incompleteResult = scannerRepo.scanLocalDirectoryInternal(
                dir = musicRoot,
                context = context,
                skipPermissionCheckForTesting = true,
                pruneMissing = true,
                ensureLinked = false,
                maxDepthLimitForTesting = 0
            )
            assertFalse("Scan exceeding depth limit must be marked incomplete", incompleteResult.isComplete)
            assertNotNull("Incomplete scan must include an error reason", incompleteResult.errorMessage)
            assertEquals(0, incompleteResult.removedCount)
            assertNotNull(
                "Incomplete scan must NOT prune previously indexed tracks",
                db.trackDao().getTrackByPath(staleTrackPath)
            )

            // Now allow full depth traversal -> scan completes cleanly and prunes stale track
            val completeResult = scannerRepo.scanLocalDirectoryInternal(
                dir = musicRoot,
                context = context,
                skipPermissionCheckForTesting = true,
                pruneMissing = true,
                ensureLinked = false,
                maxDepthLimitForTesting = 8
            )
            assertTrue("Unbounded complete scan must report isComplete = true", completeResult.isComplete)
            assertNull(completeResult.errorMessage)
            assertEquals(1, completeResult.removedCount)
            assertNull(
                "Completed scan must prune missing file record",
                db.trackDao().getTrackByPath(staleTrackPath)
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun ytDlpAutoUpdateWorker_disabledPolicyMapsDirectlyToFailure() {
        val disabledResult = YtDlpAutoUpdateWorker.mapOutcomeToWorkResult(
            outcome = YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.DISABLED),
            runAttemptCount = 0
        )
        assertEquals(ListenableWorker.Result.failure(), disabledResult)

        val transientRetryResult = YtDlpAutoUpdateWorker.mapOutcomeToWorkResult(
            outcome = YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.METERED_NETWORK),
            runAttemptCount = 0
        )
        assertEquals(ListenableWorker.Result.retry(), transientRetryResult)

        val exhaustedRetryResult = YtDlpAutoUpdateWorker.mapOutcomeToWorkResult(
            outcome = YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.METERED_NETWORK),
            runAttemptCount = 3
        )
        assertEquals(ListenableWorker.Result.failure(), exhaustedRetryResult)
    }

    @Test
    fun progressiveRegistry_excludesTerminalFailuresFromLookupAndBoundsHistory() {
        val dummyFile = File(tempRoot, "prog_dummy.m4a").apply { writeBytes(ByteArray(32)) }

        ProgressiveDownloadSessionRegistry.registerSession(
            ProgressiveSession(
                trackId = 9001L,
                title = "Aurora",
                artist = "Nova",
                sourceStreamUrl = "https://example.invalid/a",
                tempFile = dummyFile,
                downloadedBytes = 100L,
                expectedTotalBytes = 1000L,
                state = ProgressiveSessionState.FAILED,
                error = "HTTP 403"
            )
        )
        ProgressiveDownloadSessionRegistry.registerSession(
            ProgressiveSession(
                trackId = 9002L,
                title = "Solaris",
                artist = "Nova",
                sourceStreamUrl = "https://example.invalid/b",
                tempFile = dummyFile,
                downloadedBytes = 100L,
                expectedTotalBytes = 1000L,
                state = ProgressiveSessionState.CANCELLED
            )
        )
        ProgressiveDownloadSessionRegistry.registerSession(
            ProgressiveSession(
                trackId = 9003L,
                title = "Aurora",
                artist = "Nova",
                sourceStreamUrl = "https://example.invalid/c",
                tempFile = dummyFile,
                downloadedBytes = 512L,
                expectedTotalBytes = 1000L,
                state = ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK
            )
        )

        assertNull(
            "Direct lookup by failed trackId must not match FAILED session",
            ProgressiveDownloadSessionRegistry.findSession(9001L, "Missing", "Unknown")
        )
        assertNull(
            "Title/artist lookup must not return CANCELLED session",
            ProgressiveDownloadSessionRegistry.findSession(9999L, "Solaris", "Nova")
        )
        val activeMatch = ProgressiveDownloadSessionRegistry.findSession(9001L, "Aurora", "Nova")
        assertNotNull("Title/artist fallback should still find live AVAILABLE_FOR_PLAYBACK session", activeMatch)
        assertEquals(9003L, activeMatch?.trackId)

        // Register >32 completed sessions and confirm terminal history is bounded
        for (i in 0 until 45) {
            val id = 9010L + i
            ProgressiveDownloadSessionRegistry.registerSession(
                ProgressiveSession(
                    trackId = id,
                    title = "Cap $i",
                    artist = "Artist",
                    sourceStreamUrl = "https://example.invalid/$id",
                    tempFile = dummyFile,
                    downloadedBytes = 1000L,
                    expectedTotalBytes = 1000L,
                    state = ProgressiveSessionState.COMPLETED
                )
            )
        }
        val survivingCount = (9010L..9054L).count {
            ProgressiveDownloadSessionRegistry.getSession(it) != null
        }
        assertTrue(
            "Terminal sessions should be pruned/bounded (found $survivingCount surviving out of 45)",
            survivingCount <= 33
        )
    }

    @Test
    fun downloadRepository_failedTempDirectPlay_cleansUpTransientTaskRow() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        registerGenerousStats()
        try {
            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)
            val lyricsRepo = LyricsRepository(context, db.trackDao(), db.cachedLyricDao(), settingsRepo.settings)
            val scannerRepo = LibraryScannerRepository(context, db.trackDao(), settingsRepo, repoScope)

            val failingEngine = object : YtDlpEngine {
                private val _status = MutableStateFlow(
                    YtDlpEngineStatus(
                        isInitialized = true,
                        isAvailable = true,
                        ytDlpVersion = "2026.12.6"
                    )
                )
                override val status: StateFlow<YtDlpEngineStatus> = _status
                override suspend fun ensureInitialized() = _status.value
                override suspend fun reloadRuntime() = _status.value
                override suspend fun searchYouTube(query: String, limit: Int) =
                    YtDlpSearchResponse(ok = true, tracks = emptyList())
                override suspend fun extractInfo(url: String, audioQualityId: String) =
                    YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.HTTP_403, errorMessage = "Forbidden")
                override suspend fun downloadAudio(
                    url: String,
                    outputDir: File,
                    fileStem: String,
                    audioQualityId: String,
                    preferredExt: String,
                    onProgress: (YtDlpDownloadProgress) -> Unit
                ) = YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "Simulated HTTP 403 for temp direct play"
                )
            }

            val item = SearchResultItem(
                id = "yt_tempFail01",
                title = "Temp Direct Play Fail",
                artist = "Auvelis Artist",
                album = "Single",
                durationSeconds = 190,
                coverUrl = "",
                provider = "YouTube (yt-dlp)"
            )
            UnifiedTrackCandidateStore.registerRecord(
                UnifiedTrackRecord(
                    primaryItem = item,
                    canonicalKey = "temp direct play fail__auvelis artist__",
                    candidates = listOf(
                        ExtractionCandidate(
                            providerId = "yt-dlp",
                            providerLabel = "YouTube (yt-dlp)",
                            providerType = ExtractionProviderType.YT_DLP,
                            sourceTrackId = item.id,
                            sourceUrl = "https://www.youtube.com/watch?v=tempFail01",
                            youtubeVideoId = "tempFail01",
                            title = item.title,
                            artist = item.artist,
                            durationSeconds = 190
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
                ytDlpEngineProvider = { failingEngine }
            )

            repo.startDownload(
                title = item.title,
                artist = item.artist,
                album = item.album,
                albumArtUrl = "NO_ART",
                quality = "lossless",
                streamUrl = "",
                durationSeconds = 190,
                isTemp = true,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = item.id
            )

            // Wait until activeDownloadJobs finishes and transient DB row is deleted
            val deadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < deadline) {
                val tasks = db.downloadDao().getAllTasks().first()
                if (tasks.isEmpty() && !ProgressiveDownloadSessionRegistry.hasActiveDownloads()) {
                    break
                }
                delay(50)
            }
            // Give a brief settle beat if insertion happened before deletion
            delay(200)
            val remainingTasks = db.downloadDao().getAllTasks().first()
            assertTrue(
                "Failed transient Direct Play (isTemp=true) must remove its DownloadTask row instead of persisting FAILED; found $remainingTasks",
                remainingTasks.none { it.title == item.title }
            )
        } finally {
            repoScope.cancel()
            db.close()
        }
    }

    @Test
    fun lanHttpTransport_blocksPublicCleartextAndSanitizesHeaderCrlf() {
        try {
            LanHttpTransport.request("http://example.com/test")
            fail("Expected SecurityException for non-LAN cleartext HTTP")
        } catch (_: SecurityException) {
            // expected
        }

        val capturedLines = mutableListOf<String>()
        val serverLatch = CountDownLatch(1)
        val serverErr = AtomicReference<Throwable?>(null)
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            try {
                serverSocket.use { srv ->
                    srv.soTimeout = 5_000
                    srv.accept().use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            capturedLines.add(line)
                        }
                        val out = client.getOutputStream()
                        out.write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray(Charsets.US_ASCII)
                        )
                        out.flush()
                    }
                }
            } catch (t: Throwable) {
                serverErr.set(t)
            } finally {
                serverLatch.countDown()
            }
        }
        serverThread.start()

        val resp = LanHttpTransport.request(
            urlString = "http://127.0.0.1:${serverSocket.localPort}/status",
            method = "GET",
            headers = mapOf("X-Safe\r\nInjected" to "value\r\nEvil: true"),
            timeoutMs = 3_000
        )
        assertTrue(serverLatch.await(5, TimeUnit.SECONDS))
        assertNull(serverErr.get())
        assertEquals(200, resp.code)
        assertEquals("ok", resp.bodyString())
        // Ensure no injected header line starting with Evil: was emitted
        assertFalse(
            "CRLF header injection must never produce an injected header line: $capturedLines",
            capturedLines.any { it.startsWith("Evil:", ignoreCase = true) }
        )
    }
}
