package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.unified.ExtractionCandidate
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.data.repository.DownloadRepository
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.LyricsRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YtDlpDownloadAndCacheTest {

    private lateinit var context: Context

    private class FakeYtDlpEngine(
        private val onSearch: suspend (String, Int) -> YtDlpSearchResponse = { _, _ ->
            YtDlpSearchResponse(ok = true, tracks = emptyList())
        },
        private val onDownload: suspend (String, File, String, String, String, (YtDlpDownloadProgress) -> Unit) -> YtDlpDownloadResult
    ) : YtDlpEngine {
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
        override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse = onSearch(query, limit)
        override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse =
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ): YtDlpDownloadResult = onDownload(url, outputDir, fileStem, audioQualityId, preferredExt, onProgress)
    }

    private fun writeValidM4aFixture(file: File, sizeBytes: Int = 40_960): File {
        file.parentFile?.mkdirs()
        val data = ByteArray(sizeBytes) { 0x11 }
        // ISO BMFF header: size (00 00 00 18) + "ftyp" + "M4A "
        data[0] = 0x00; data[1] = 0x00; data[2] = 0x00; data[3] = 0x18
        data[4] = 'f'.code.toByte(); data[5] = 't'.code.toByte(); data[6] = 'y'.code.toByte(); data[7] = 'p'.code.toByte()
        data[8] = 'M'.code.toByte(); data[9] = '4'.code.toByte(); data[10] = 'A'.code.toByte(); data[11] = ' '.code.toByte()
        FileOutputStream(file).use { it.write(data) }
        return file
    }

    private fun writeValidWebmFixture(file: File, sizeBytes: Int = 36_864): File {
        file.parentFile?.mkdirs()
        val data = ByteArray(sizeBytes) { 0x22 }
        // EBML magic bytes: 1A 45 DF A3
        data[0] = 0x1A.toByte()
        data[1] = 0x45.toByte()
        data[2] = 0xDF.toByte()
        data[3] = 0xA3.toByte()
        FileOutputStream(file).use { it.write(data) }
        return file
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        UnifiedTrackCandidateStore.clear()
        TempAudioCacheManager.getTempMusicDir(context).deleteRecursively()
    }

    @After
    fun tearDown() {
        UnifiedTrackCandidateStore.clear()
        TempAudioCacheManager.getTempMusicDir(context).deleteRecursively()
    }

    @Test
    fun `FlacStreamBufferManager detects WebM and M4A headers accurately`() {
        val tempDir = File(context.cacheDir, "container_detect_test").apply { mkdirs() }
        try {
            val webmFile = writeValidWebmFixture(File(tempDir, "sample.bin"))
            assertEquals(FlacStreamBufferManager.AudioContainerType.WEBM, FlacStreamBufferManager.detectAudioContainer(webmFile))

            val m4aFile = writeValidM4aFixture(File(tempDir, "sample2.bin"))
            assertEquals(FlacStreamBufferManager.AudioContainerType.M4A, FlacStreamBufferManager.detectAudioContainer(m4aFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `TempAudioCacheManager commits reuses rejects tiny files and enforces LRU eviction`() {
        val stagingDir = File(context.cacheDir, "cache_test_stage").apply { mkdirs() }
        try {
            val key = TempAudioCacheManager.buildCacheKey(videoId = "syFZfO_wfMQ", qualityId = "hi_res_96")
            val validSrc = writeValidM4aFixture(File(stagingDir, "valid.m4a"))
            val committed = TempAudioCacheManager.commitToCache(context, validSrc, key, "m4a")
            assertNotNull(committed)
            assertTrue(committed!!.exists())
            assertEquals("TempMusic", committed.parentFile?.name)

            val reused = TempAudioCacheManager.findReusableCachedFile(context, key, expectedDurationSec = 210)
            assertNotNull(reused)
            assertEquals(committed.absolutePath, reused!!.absolutePath)

            // Reject tiny corrupt files
            val tinyKey = TempAudioCacheManager.buildCacheKey(videoId = "tinyFile123", qualityId = "hi_res_96")
            val tinyFile = File(TempAudioCacheManager.getTempMusicDir(context), "$tinyKey.m4a")
            tinyFile.writeBytes(ByteArray(512))
            assertNull(TempAudioCacheManager.findReusableCachedFile(context, tinyKey))
            assertFalse("Tiny corrupt temp cache should be cleaned up", tinyFile.exists())

            // LRU eviction when maxFiles exceeded
            for (i in 1..5) {
                val k = TempAudioCacheManager.buildCacheKey(videoId = "vid0000000$i", qualityId = "hi_res_96")
                val f = writeValidM4aFixture(File(stagingDir, "lru_$i.m4a"))
                val c = TempAudioCacheManager.commitToCache(context, f, k, "m4a")
                c?.setLastModified(System.currentTimeMillis() - (10_000L * (6 - i)))
            }
            TempAudioCacheManager.pruneIfNeeded(context, maxBytes = 100L * 1024 * 1024, maxFiles = 3)
            val remaining = TempAudioCacheManager.getTempMusicDir(context).listFiles()?.size ?: 0
            assertTrue("Expected <= 3 cached files after prune, found $remaining", remaining <= 3)
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    @Test
    fun `UnifiedExtractionCoordinator falls back from catalog to yt-dlp and reuses TempMusic cache`() = runBlocking {
        val downloadCalls = AtomicInteger(0)
        val fakeYt = FakeYtDlpEngine(
            onSearch = { _, _ ->
                YtDlpSearchResponse(
                    ok = true,
                    tracks = listOf(
                        YtDlpTrackInfo(
                            videoId = "fallbackVid1",
                            webpageUrl = "https://www.youtube.com/watch?v=fallbackVid1",
                            title = "One Direction - Night Changes (Official Audio)",
                            artist = "One Direction",
                            durationSeconds = 226
                        )
                    )
                )
            },
            onDownload = { url, outputDir, fileStem, _, _, onProgress ->
                downloadCalls.incrementAndGet()
                val out = writeValidM4aFixture(File(outputDir, "$fileStem.m4a"))
                onProgress(YtDlpDownloadProgress(out.length(), out.length(), 150_000f, 0, "finished"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = out.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = out.length(),
                    videoId = "fallbackVid1",
                    webpageUrl = url,
                    durationSeconds = 226
                )
            }
        )

        val catalogItem = SearchResultItem(
            id = "deezer_nc_fallback",
            title = "Night Changes",
            artist = "One Direction",
            album = "FOUR",
            durationSeconds = 226,
            coverUrl = "",
            provider = "Deezer",
            streamUrl = ""
        )

        // First call: catalog fails -> falls back cleanly to yt-dlp and caches into TempMusic
        val res1 = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = catalogItem,
            ytDlpEngine = fakeYt,
            enabledIdsOverride = setOf("jiosaavn", "deezer", "ytmusic-spotiflac"),
            catalogStreamOverride = { "" } // simulate catalog unavailable
        )
        assertTrue(res1 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val success1 = res1 as UnifiedExtractionCoordinator.PlaybackResolution.Success
        assertTrue(success1.playableUriOrUrl.startsWith("file:"))
        assertFalse(success1.fromCache)
        assertEquals(1, downloadCalls.get())

        // Second call: reuses valid TempMusic cache without invoking yt-dlp download again
        val res2 = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = catalogItem,
            ytDlpEngine = fakeYt,
            enabledIdsOverride = setOf("jiosaavn", "deezer", "ytmusic-spotiflac"),
            catalogStreamOverride = { "" }
        )
        assertTrue(res2 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val success2 = res2 as UnifiedExtractionCoordinator.PlaybackResolution.Success
        assertTrue(success2.fromCache)
        assertEquals(1, downloadCalls.get())
    }

    @Test
    fun `UnifiedExtractionCoordinator falls back from restricted YouTube track to catalog and surfaces honest error when none work`() = runBlocking {
        val restrictedYt = FakeYtDlpEngine(
            onDownload = { _, _, _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.AGE_RESTRICTED,
                    errorMessage = YtDlpErrorKind.AGE_RESTRICTED.userMessage
                )
            }
        )

        val ytDiscoveredItem = SearchResultItem(
            id = "yt_restrict123",
            title = "Restricted Song",
            artist = "Sample Artist",
            album = "YouTube",
            durationSeconds = 205,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = ""
        )

        // 1. When catalog CAN resolve it, bidirectional fallback succeeds transparently
        val fallbackSuccess = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = ytDiscoveredItem,
            ytDlpEngine = restrictedYt,
            enabledIdsOverride = setOf("jiosaavn", "ytmusic-spotiflac"),
            catalogStreamOverride = { "https://aac.saavncdn.com/restricted_320.mp4" }
        )
        assertTrue(fallbackSuccess is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(
            "https://aac.saavncdn.com/restricted_320.mp4",
            (fallbackSuccess as UnifiedExtractionCoordinator.PlaybackResolution.Success).playableUriOrUrl
        )

        // 2. When no alternate provider works, honest categorized restriction error is surfaced
        val fallbackFailure = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = ytDiscoveredItem,
            ytDlpEngine = restrictedYt,
            enabledIdsOverride = setOf("ytmusic-spotiflac"),
            catalogStreamOverride = { "" }
        )
        assertTrue(fallbackFailure is UnifiedExtractionCoordinator.PlaybackResolution.Failure)
        val err = fallbackFailure as UnifiedExtractionCoordinator.PlaybackResolution.Failure
        assertEquals(YtDlpErrorKind.AGE_RESTRICTED, err.errorKind)
        assertTrue(err.message.contains("age-restricted", ignoreCase = true))
    }

    @Test
    fun `DownloadRepository downloads via yt-dlp reports progress inserts TrackDao and handles cancellation cleanly`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val customOutDir = File(context.cacheDir, "dl_repo_ytdlp_out").apply {
            deleteRecursively()
            mkdirs()
        }
        val externalMusicDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC) ?: context.filesDir
        externalMusicDir.mkdirs()
        ShadowStatFs.registerStats(externalMusicDir, 500_000, 500_000, 500_000)
        ShadowStatFs.registerStats(context.filesDir, 500_000, 500_000, 500_000)
        ShadowStatFs.registerStats(context.cacheDir, 500_000, 500_000, 500_000)
        ShadowStatFs.registerStats(customOutDir, 500_000, 500_000, 500_000)
        try {
            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)
            settingsRepo.updateSettings {
                it.copy(
                    downloadFormat = "M4A",
                    storagePath = customOutDir.absolutePath,
                    downloadDestinationMode = "APP_MUSIC",
                    autoRetryFailed = false,
                    downloadOverWifiOnly = false
                )
            }
            val lyricsRepo = LyricsRepository(context, db.trackDao(), db.cachedLyricDao(), settingsRepo.settings)
            val scannerRepo = LibraryScannerRepository(context, db.trackDao(), settingsRepo, repoScope)

            val progressCalls = AtomicInteger(0)
            val fakeEngine = FakeYtDlpEngine(
                onDownload = { url, outputDir, fileStem, _, _, onProgress ->
                    val target = writeValidM4aFixture(File(outputDir, "$fileStem.m4a"), sizeBytes = 65_536)
                    onProgress(YtDlpDownloadProgress(32_768L, 65_536L, 250_000f, 1, "downloading"))
                    progressCalls.incrementAndGet()
                    onProgress(YtDlpDownloadProgress(65_536L, 65_536L, 250_000f, 0, "finished"))
                    progressCalls.incrementAndGet()
                    YtDlpDownloadResult(
                        ok = true,
                        filePath = target.absolutePath,
                        ext = "m4a",
                        fileSizeBytes = target.length(),
                        videoId = "ytDlTest001",
                        webpageUrl = url,
                        title = "Starboy",
                        artist = "The Weeknd",
                        durationSeconds = 230
                    )
                }
            )

            // Register yt-dlp candidate behind sourceTrackId
            val starboyItem = SearchResultItem(
                id = "yt_ytDlTest001",
                title = "Starboy",
                artist = "The Weeknd",
                album = "Starboy",
                durationSeconds = 230,
                coverUrl = "",
                provider = "YouTube (yt-dlp)"
            )
            UnifiedTrackCandidateStore.registerRecord(
                UnifiedTrackRecord(
                    primaryItem = starboyItem,
                    canonicalKey = "starboy__the weeknd__",
                    candidates = listOf(
                        ExtractionCandidate(
                            providerId = "yt-dlp",
                            providerLabel = "YouTube (yt-dlp)",
                            providerType = ExtractionProviderType.YT_DLP,
                            sourceTrackId = starboyItem.id,
                            sourceUrl = "https://www.youtube.com/watch?v=ytDlTest001",
                            youtubeVideoId = "ytDlTest001",
                            title = starboyItem.title,
                            artist = starboyItem.artist,
                            durationSeconds = 230
                        )
                    )
                )
            )

            val downloadRepo = DownloadRepository(
                context = context,
                downloadDao = db.downloadDao(),
                trackDao = db.trackDao(),
                settingsRepository = settingsRepo,
                lyricsRepository = lyricsRepo,
                libraryScannerRepository = scannerRepo,
                scope = repoScope,
                ytDlpEngineProvider = { fakeEngine }
            )

            var completedPath: String? = null
            downloadRepo.startDownload(
                title = "Starboy",
                artist = "The Weeknd",
                album = "Starboy",
                albumArtUrl = "NO_ART",
                quality = "hi_res_96",
                lyrics = "[00:01.00] I'm tryna put you in the worst mood",
                isrc = "",
                streamUrl = "",
                durationSeconds = 230,
                isTemp = false,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = starboyItem.id,
                onComplete = { path -> completedPath = path }
            )

            // Wait up to 8s for Room task completion
            val deadline = System.currentTimeMillis() + 8_000L
            while (completedPath == null && System.currentTimeMillis() < deadline) {
                val tasks = db.downloadDao().getAllTasks().first()
                if (tasks.any { it.status == DownloadStatus.FAILED }) {
                    throw AssertionError("Download unexpectedly failed: ${tasks.first().errorMessage}")
                }
                delay(50)
            }

            assertNotNull("Expected permanent download to complete", completedPath)
            assertTrue(File(completedPath!!).exists())
            assertTrue(progressCalls.get() >= 2)

            val savedTracks = db.trackDao().getAllTracksDirect()
            assertTrue(savedTracks.any { it.title == "Starboy" && it.artist == "The Weeknd" })

            // Verify cancellation stops an in-flight yt-dlp download cleanly
            val slowWasCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            val slowEngine = FakeYtDlpEngine(
                onDownload = { _, _, _, _, _, _ ->
                    try {
                        delay(10_000L)
                        YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.CANCELLED)
                    } catch (ce: CancellationException) {
                        slowWasCancelled.set(true)
                        throw ce
                    }
                }
            )
            val cancelRepo = DownloadRepository(
                context = context,
                downloadDao = db.downloadDao(),
                trackDao = db.trackDao(),
                settingsRepository = settingsRepo,
                lyricsRepository = lyricsRepo,
                libraryScannerRepository = scannerRepo,
                scope = repoScope,
                ytDlpEngineProvider = { slowEngine }
            )
            cancelRepo.startDownload(
                title = "Slow Track",
                artist = "Test Artist",
                album = "Test",
                albumArtUrl = "NO_ART",
                quality = "hi_res_96",
                lyrics = "Sample lyrics",
                streamUrl = "https://www.youtube.com/watch?v=slowTrack11",
                durationSeconds = 200,
                isTemp = false,
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = "yt_slowTrack11"
            )
            delay(350)
            val slowTask = db.downloadDao().getAllTasks().first().firstOrNull { it.title == "Slow Track" }
            assertNotNull(slowTask)
            cancelRepo.cancelDownload(slowTask!!.taskId)
            delay(250)
            assertTrue("Expected in-flight yt-dlp download coroutine to be cancelled", slowWasCancelled.get())
            assertNull("Expected cancelled task to be removed from DownloadDao", db.downloadDao().getTaskById(slowTask.taskId))
            assertTrue(db.trackDao().getAllTracksDirect().none { it.title == "Slow Track" })
            ShadowLooper.idleMainLooper()
        } finally {
            repoScope.cancel()
            db.close()
            customOutDir.deleteRecursively()
            ShadowStatFs.reset()
        }
    }

    @Test
    fun `TempAudioCacheManager rejects spoofed extensions, zero-duration, truncated files, and preserves short songs`() {
        val testDir = File(context.cacheDir, "audio_validation_audit").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            // 1. HTML error page disguised with .m4a extension MUST be rejected by magic-byte inspection
            val htmlSpoof = File(testDir, "spoofed_error.m4a")
            htmlSpoof.writeBytes(("<!DOCTYPE html><html><body>403 Forbidden</body></html>" + " ".repeat(40_000)).toByteArray())
            assertEquals(
                FlacStreamBufferManager.AudioContainerType.UNKNOWN,
                FlacStreamBufferManager.detectAudioContainerByMagicBytes(htmlSpoof)
            )
            assertFalse("HTML file with .m4a extension must be rejected", TempAudioCacheManager.validateCachedAudioFile(htmlSpoof, 200))

            // 2. Partial suffix (.part) must always be rejected even with valid magic bytes
            val partFile = writeValidM4aFixture(File(testDir, "partial.m4a.part"))
            assertFalse("Partial download file must be rejected", TempAudioCacheManager.validateCachedAudioFile(partFile, 200))

            val validM4a = writeValidM4aFixture(File(testDir, "valid_probe.m4a"))

            // 3. Probed file with no audio track or zero duration must be rejected
            TempAudioCacheManager.mediaProbeOverrideForTesting = {
                TempAudioCacheManager.MediaProbeResult(
                    probed = true,
                    hasAudioTrack = false,
                    durationSeconds = 0
                )
            }
            assertFalse("File without audio track must be rejected", TempAudioCacheManager.validateCachedAudioFile(validM4a, 200))

            // 4. Truncated file (20s probed vs 210s expected) must be rejected
            TempAudioCacheManager.mediaProbeOverrideForTesting = {
                TempAudioCacheManager.MediaProbeResult(
                    probed = true,
                    hasAudioTrack = true,
                    durationSeconds = 20
                )
            }
            assertFalse("Truncated audio file must be rejected", TempAudioCacheManager.validateCachedAudioFile(validM4a, 210))

            // 5. Legitimate short interlude song (25s probed vs 26s expected) MUST be accepted
            TempAudioCacheManager.mediaProbeOverrideForTesting = {
                TempAudioCacheManager.MediaProbeResult(
                    probed = true,
                    hasAudioTrack = true,
                    durationSeconds = 25
                )
            }
            assertTrue("Legitimate short song must be accepted", TempAudioCacheManager.validateCachedAudioFile(validM4a, 26))
        } finally {
            TempAudioCacheManager.mediaProbeOverrideForTesting = null
            testDir.deleteRecursively()
        }
    }

    @Test
    fun `TempAudioCacheManager protects actively playing file from LRU eviction and clearKey until released`() {
        val stagingDir = File(context.cacheDir, "pin_test_stage").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val playingKey = TempAudioCacheManager.buildCacheKey(videoId = "playingVid1", qualityId = "hi_res_96")
            val playingFile = TempAudioCacheManager.commitToCache(
                context = context,
                sourceFile = writeValidM4aFixture(File(stagingDir, "playing.m4a"), sizeBytes = 48_000),
                cacheKey = playingKey,
                preferredExt = "m4a"
            )!!
            // Make it the oldest file in TempMusic so LRU would normally evict it first
            playingFile.setLastModified(System.currentTimeMillis() - 600_000L)

            // Mark as actively playing in ExoPlayer
            TempAudioCacheManager.setActivePlaybackUri(playingFile.toURI().toString())
            assertTrue(TempAudioCacheManager.isFileProtected(playingFile))

            // Add 3 newer files and prune to maxFiles = 1
            for (i in 1..3) {
                val k = TempAudioCacheManager.buildCacheKey(videoId = "otherVid00$i", qualityId = "hi_res_96")
                val c = TempAudioCacheManager.commitToCache(
                    context = context,
                    sourceFile = writeValidM4aFixture(File(stagingDir, "other_$i.m4a"), sizeBytes = 48_000),
                    cacheKey = k,
                    preferredExt = "m4a"
                )
                c?.setLastModified(System.currentTimeMillis() - (10_000L * (4 - i)))
            }

            TempAudioCacheManager.pruneIfNeeded(context, maxBytes = 60_000L, maxFiles = 1)
            assertTrue("Actively playing file MUST survive LRU eviction", playingFile.exists())

            TempAudioCacheManager.clearKey(context, playingKey)
            assertTrue("Actively playing file MUST survive clearKey", playingFile.exists())

            // Release playback pin -> now eviction & clearKey can remove it cleanly
            TempAudioCacheManager.setActivePlaybackUri(null)
            assertFalse(TempAudioCacheManager.isFileProtected(playingFile))
            TempAudioCacheManager.clearKey(context, playingKey)
            assertFalse("Released file should be removable by clearKey", playingFile.exists())
        } finally {
            TempAudioCacheManager.setActivePlaybackUri(null)
            stagingDir.deleteRecursively()
        }
    }

    @Test
    fun `UnifiedExtractionCoordinator deduplicates concurrent playback downloads via single-flight`() = runBlocking {
        val downloadCalls = AtomicInteger(0)
        val slowFakeYt = FakeYtDlpEngine(
            onDownload = { url, outputDir, fileStem, _, _, _ ->
                downloadCalls.incrementAndGet()
                delay(180)
                val out = writeValidM4aFixture(File(outputDir, "$fileStem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = out.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = out.length(),
                    videoId = "singleFlt01",
                    webpageUrl = url,
                    durationSeconds = 200
                )
            }
        )
        val item = SearchResultItem(
            id = "yt_singleFlt01",
            title = "Concurrent Track",
            artist = "Concurrent Artist",
            album = "YouTube",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = ""
        )

        val (r1, r2) = coroutineScope {
            val d1 = async {
                UnifiedExtractionCoordinator.resolveForPlayback(
                    context = context,
                    item = item,
                    ytDlpEngine = slowFakeYt,
                    enabledIdsOverride = setOf("ytmusic-spotiflac")
                )
            }
            val d2 = async {
                UnifiedExtractionCoordinator.resolveForPlayback(
                    context = context,
                    item = item,
                    ytDlpEngine = slowFakeYt,
                    enabledIdsOverride = setOf("ytmusic-spotiflac")
                )
            }
            d1.await() to d2.await()
        }

        assertTrue(r1 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertTrue(r2 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals("Concurrent requests for same track must invoke yt-dlp only once", 1, downloadCalls.get())
        assertEquals(
            (r1 as UnifiedExtractionCoordinator.PlaybackResolution.Success).playableUriOrUrl,
            (r2 as UnifiedExtractionCoordinator.PlaybackResolution.Success).playableUriOrUrl
        )
    }

    @Test
    fun `ChaquopyYtDlpEngine runCancellablePythonCall sets cancelFlag immediately on coroutine cancellation`() = runBlocking {
        val flagObservedInWorker = java.util.concurrent.atomic.AtomicBoolean(false)
        val workerStarted = java.util.concurrent.CountDownLatch(1)
        val workerFinished = java.util.concurrent.CountDownLatch(1)
        val engine = com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine(context)

        val job = launch(Dispatchers.IO) {
            engine.runCancellablePythonCall { cancelFlag ->
                workerStarted.countDown()
                val deadline = System.currentTimeMillis() + 3_000L
                while (!cancelFlag.get() && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(15)
                    } catch (_: InterruptedException) {
                        // Interrupted by future.cancel(true); verify cancelFlag was ALREADY flipped
                        break
                    }
                }
                flagObservedInWorker.set(cancelFlag.get())
                workerFinished.countDown()
                "done"
            }
        }

        assertTrue("Worker should start promptly", workerStarted.await(2, java.util.concurrent.TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue("Worker should exit promptly on cancellation", workerFinished.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("cancelFlag must be set immediately via invokeOnCancellation", flagObservedInWorker.get())
    }
}
