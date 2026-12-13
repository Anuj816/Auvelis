package com.anuj.obsidian

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.model.toTrackIdentity
import com.anuj.obsidian.data.model.toTrackLocation
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import com.anuj.obsidian.data.remote.unified.ExtractionCandidate
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAudioFormat
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.ui.player.PrefetchStatus
import com.anuj.obsidian.ui.player.QueuePrefetchCacheManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic regression & latency-profiling suite covering:
 *  1. Cached playback hit (zero extraction latency).
 *  2. Existing YouTube candidate reuse (zero fallback search).
 *  3. Missing candidate fallback search -> candidate persistence -> fast repeat playback.
 *  4. Concurrent single-flight extraction deduplication.
 *  5. HTTP 403 classification, stale URL recovery, and PO-token fail-fast fallback.
 *  6. HTTP 404 classification (distinct from 403/410), JSON parsing, download-stage single retry,
 *     and metadata-stage immediate stop.
 *  7. HTTP 429 classification.
 *  8. Expired media resource detection and invalidation (HTTP 410 / expire=).
 *  9. Unavailable video fail-fast and alternate YouTube candidate fallback.
 * 10. Successful fresh extraction after recoverable failure with header preservation.
 * 11. All-provider fallback failure with classified, redacted diagnostics.
 * 12. User cancellation propagation during recovery.
 * 13. Queue prefetch immediate-next prioritization, metered/Data-Saver throttling, TempMusic reuse,
 *     and skip cancellation.
 * 14. Active playback proceeding unblocked while background prefetch cooperatively yields.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ExtractionSpeedAndHttpRecoveryTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "extraction_speed_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        TempAudioCacheManager.setActivePlaybackUri(null)
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.delete() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.delete() }
        File(context.cacheDir, "PrefetchAudioCache").listFiles()?.forEach { it.delete() }
        UnifiedTrackCandidateStore.clear()
        com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.clear()
    }

    @After
    fun tearDown() {
        TempAudioCacheManager.setActivePlaybackUri(null)
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.delete() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.delete() }
        File(context.cacheDir, "PrefetchAudioCache").listFiles()?.forEach { it.delete() }
        UnifiedTrackCandidateStore.clear()
        com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.clear()
        runCatching { tempDir.deleteRecursively() }
    }

    private fun writeValidM4aAudio(target: File, sizeBytes: Int = 65_536): File {
        target.parentFile?.mkdirs()
        val payload = ByteArray(sizeBytes)
        payload[0] = 0x00
        payload[1] = 0x00
        payload[2] = 0x00
        payload[3] = 0x18
        payload[4] = 'f'.code.toByte()
        payload[5] = 't'.code.toByte()
        payload[6] = 'y'.code.toByte()
        payload[7] = 'p'.code.toByte()
        payload[8] = 'M'.code.toByte()
        payload[9] = '4'.code.toByte()
        payload[10] = 'A'.code.toByte()
        payload[11] = ' '.code.toByte()
        target.writeBytes(payload)
        return target
    }

    private fun makeQueueEntry(id: Long, title: String, artist: String, localPath: String = ""): QueueEntry {
        val track = DownloadedTrack(
            id = id,
            title = title,
            artist = artist,
            album = "Test Album",
            durationSeconds = 210,
            localFilePath = localPath,
            providerSource = "YouTube (yt-dlp)"
        )
        return QueueEntry(
            entryId = "entry_$id",
            trackIdentity = track.toTrackIdentity(),
            location = track.toTrackLocation(),
            track = track
        )
    }

    private class FakeYtDlpEngine(
        private val downloadHandler: suspend (String, File, String, Int) -> YtDlpDownloadResult = { _, _, _, _ ->
            YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.EXTRACTION_FAILURE)
        },
        private val extractHandler: suspend (String, Int) -> YtDlpExtractResponse = { _, _ ->
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.EXTRACTION_FAILURE)
        },
        private val searchHandler: suspend (String, Int) -> YtDlpSearchResponse = { _, _ ->
            YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE)
        }
    ) : YtDlpEngine {
        val downloadCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)
        val downloadedUrls = mutableListOf<String>()

        override val status: StateFlow<YtDlpEngineStatus> = MutableStateFlow(
            YtDlpEngineStatus(
                isInitialized = true,
                isAvailable = true,
                healthCheckPassed = true,
                ytDlpVersion = "2026.03.17",
                ytDlpEjsVersion = "0.8.0"
            )
        )

        override suspend fun ensureInitialized(): YtDlpEngineStatus = status.value
        override suspend fun reloadRuntime(): YtDlpEngineStatus = status.value

        override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse {
            val idx = searchCalls.incrementAndGet()
            return searchHandler(query, idx)
        }

        override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse {
            val idx = extractCalls.incrementAndGet()
            return extractHandler(url, idx)
        }

        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ): YtDlpDownloadResult {
            synchronized(downloadedUrls) { downloadedUrls.add(url) }
            val idx = downloadCalls.incrementAndGet()
            return downloadHandler(url, outputDir, fileStem, idx)
        }
    }

    private fun buildTrackInfo(
        videoId: String,
        url: String,
        title: String = "Starlight Drive",
        artist: String = "Nova",
        headers: Map<String, String> = mapOf(
            "User-Agent" to "AuvelisTest/1.0",
            "Referer" to "https://www.youtube.com/"
        )
    ): YtDlpTrackInfo {
        return YtDlpTrackInfo(
            videoId = videoId,
            webpageUrl = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            artist = artist,
            durationSeconds = 210,
            formats = listOf(
                YtDlpAudioFormat(
                    formatId = "140",
                    ext = "m4a",
                    acodec = "mp4a.40.2",
                    abrKbps = 128,
                    tbrKbps = 130,
                    asrHz = 44100,
                    filesizeBytes = 65_536L,
                    url = url,
                    httpHeaders = headers
                )
            )
        )
    }

    // -------------------------------------------------------------------------
    // 1. Cached playback
    // -------------------------------------------------------------------------
    @Test
    fun `01 cached playback resolves immediately from TempAudioCacheManager without yt-dlp calls`() = runBlocking {
        val videoId = "cache123456"
        val item = SearchResultItem(
            id = "yt_$videoId",
            title = "Cached Horizon",
            artist = "Lumen",
            album = "Vault",
            durationSeconds = 210,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=$videoId"
        )
        val cacheKey = TempAudioCacheManager.buildCacheKey(videoId, item.title, item.artist, "hi_res_96")
        val staged = writeValidM4aAudio(File(tempDir, "staged_cached.m4a"))
        val committed = TempAudioCacheManager.commitToCache(
            context = context,
            sourceFile = staged,
            cacheKey = cacheKey,
            preferredExt = "m4a",
            expectedDurationSec = 210
        )
        assertNotNull(committed)

        val engine = FakeYtDlpEngine()
        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val ok = res as UnifiedExtractionCoordinator.PlaybackResolution.Success
        assertTrue(ok.fromCache)
        assertTrue(ok.playableUriOrUrl.startsWith("file:"))
        assertEquals(0, engine.downloadCalls.get())
        assertEquals(0, engine.extractCalls.get())
        assertEquals(0, engine.searchCalls.get())

        val profile = UnifiedExtractionCoordinator.lastPlaybackProfile
        assertNotNull(profile)
        assertTrue(profile!!.fromCache)
        println("BENCHMARK_CACHED_PLAYBACK_MS=${profile.totalMs} cacheLookupMs=${profile.cacheLookupMs}")
    }

    // -------------------------------------------------------------------------
    // 2. Existing candidate reuse
    // -------------------------------------------------------------------------
    @Test
    fun `02 existing youtube candidate is reused directly with zero fallback search`() = runBlocking {
        val videoId = "reuse987654"
        val item = SearchResultItem(
            id = "cat_track_reuse",
            title = "Midnight Velocity",
            artist = "Kairo",
            album = "Pulse",
            durationSeconds = 205,
            coverUrl = "",
            provider = "JioSaavn",
            streamUrl = ""
        )
        UnifiedTrackCandidateStore.registerRecord(
            UnifiedTrackRecord(
                primaryItem = item,
                canonicalKey = "reuse_key_02",
                candidates = listOf(
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$videoId",
                        sourceUrl = "https://www.youtube.com/watch?v=$videoId",
                        youtubeVideoId = videoId,
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    )
                )
            )
        )

        val engine = FakeYtDlpEngine(
            downloadHandler = { url, outDir, stem, _ ->
                assertTrue(url.contains(videoId))
                val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = file.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = file.length(),
                    videoId = videoId,
                    durationSeconds = 205
                )
            },
            searchHandler = { _, _ ->
                throw AssertionError("Fallback search must NOT run when a valid YouTube candidate exists")
            }
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(0, engine.searchCalls.get())
        assertEquals(1, engine.downloadCalls.get())
        assertEquals(0, engine.extractCalls.get())
        val profile = UnifiedExtractionCoordinator.lastPlaybackProfile!!
        assertTrue(profile.reusedCandidate)
        assertEquals(0L, profile.fallbackSearchMs)
        println("BENCHMARK_REUSED_CANDIDATE_MS=${profile.totalMs} fallbackSearchMs=${profile.fallbackSearchMs}")
    }

    // -------------------------------------------------------------------------
    // 3. Missing candidate fallback search -> persists candidate -> fast repeat
    // -------------------------------------------------------------------------
    @Test
    fun `03 missing candidate runs fallback search once then persists candidate for fast repeat playback`() = runBlocking {
        val matchedVid = "fbmatch1234"
        val item = SearchResultItem(
            id = "cat_missing_03",
            title = "Neon Skyline",
            artist = "Vesper",
            album = "Echo",
            durationSeconds = 200,
            coverUrl = "",
            provider = "JioSaavn",
            streamUrl = ""
        )

        val engine = FakeYtDlpEngine(
            searchHandler = { _, _ ->
                // Simulate realistic 120ms remote YouTube search latency
                delay(120L)
                YtDlpSearchResponse(
                    ok = true,
                    tracks = listOf(
                        YtDlpTrackInfo(
                            videoId = matchedVid,
                            webpageUrl = "https://www.youtube.com/watch?v=$matchedVid",
                            title = "Neon Skyline",
                            artist = "Vesper",
                            durationSeconds = 200
                        )
                    )
                )
            },
            downloadHandler = { _, outDir, stem, _ ->
                delay(30L)
                val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = file.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = file.length(),
                    videoId = matchedVid,
                    durationSeconds = 200
                )
            }
        )

        // First tap: no candidate, no cache -> runs fallback search + extraction
        val firstRes = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        )
        assertTrue(firstRes is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val firstProfile = UnifiedExtractionCoordinator.lastPlaybackProfile!!
        assertEquals(1, engine.searchCalls.get())
        assertEquals(1, engine.downloadCalls.get())
        assertTrue("First play should record fallbackSearchMs >= 100", firstProfile.fallbackSearchMs >= 100L)

        // Clear audio file cache ONLY (keep candidate store!) -> simulates cache eviction while candidate persists
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.delete() }

        // Second tap after cache eviction: persisted candidate avoids 120ms fallback search!
        val secondRes = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        )
        assertTrue(secondRes is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val secondProfile = UnifiedExtractionCoordinator.lastPlaybackProfile!!
        assertEquals("Persisted candidate must skip second fallback search", 1, engine.searchCalls.get())
        assertEquals(2, engine.downloadCalls.get())
        assertTrue(secondProfile.reusedCandidate)
        assertEquals(0L, secondProfile.fallbackSearchMs)
        assertTrue(
            "Repeat extraction with persisted candidate (${secondProfile.totalMs}ms) must be faster than uncached fallback (${firstProfile.totalMs}ms)",
            secondProfile.totalMs < firstProfile.totalMs
        )

        // Third tap with warm TempAudioCacheManager: near-instant cache hit!
        val thirdRes = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        )
        assertTrue(thirdRes is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val thirdProfile = UnifiedExtractionCoordinator.lastPlaybackProfile!!
        assertTrue(thirdProfile.fromCache)
        assertEquals(2, engine.downloadCalls.get())
        println(
            "BENCHMARK_COLD_FALLBACK_MS=${firstProfile.totalMs} " +
                "PERSISTED_CANDIDATE_MS=${secondProfile.totalMs} " +
                "WARM_CACHE_MS=${thirdProfile.totalMs}"
        )
    }

    // -------------------------------------------------------------------------
    // 4. Concurrent requests for the same track (single-flight deduplication)
    // -------------------------------------------------------------------------
    @Test
    fun `04 concurrent playback requests for same track deduplicate via single-flight`() = runBlocking {
        val videoId = "singleflt11"
        val item = SearchResultItem(
            id = "yt_$videoId",
            title = "Single Flight Song",
            artist = "Sync",
            album = "Dedup",
            durationSeconds = 210,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=$videoId"
        )

        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, outDir, stem, _ ->
                started.complete(Unit)
                release.await()
                val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = file.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = file.length(),
                    videoId = videoId,
                    durationSeconds = 210
                )
            }
        )

        val first = async {
            UnifiedExtractionCoordinator.resolveForPlayback(
                context = context,
                item = item,
                ytDlpEngine = engine,
                enabledIdsOverride = setOf("yt-dlp")
            )
        }
        started.await()

        val second = async {
            UnifiedExtractionCoordinator.resolveForPlayback(
                context = context,
                item = item,
                ytDlpEngine = engine,
                enabledIdsOverride = setOf("yt-dlp")
            )
        }
        delay(25L)
        release.complete(Unit)

        val res1 = first.await()
        val res2 = second.await()

        assertTrue(res1 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertTrue(res2 is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals("Single-flight must invoke yt-dlp download exactly once", 1, engine.downloadCalls.get())
        assertTrue((res2 as UnifiedExtractionCoordinator.PlaybackResolution.Success).fromCache)
    }

    // -------------------------------------------------------------------------
    // 5. HTTP 403 classification & PO-token fail-fast vs stale URL recovery
    // -------------------------------------------------------------------------
    @Test
    fun `05 po_token_required 403 skips wasted same-video retries and falls back immediately`() = runBlocking {
        val badVid = "potoken0001"
        val goodVid = "altgood0002"
        val item = SearchResultItem(
            id = "cat_potoken_05",
            title = "Protected Beat",
            artist = "Echo",
            album = "Guard",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=$badVid"
        )
        UnifiedTrackCandidateStore.registerRecord(
            UnifiedTrackRecord(
                primaryItem = item,
                canonicalKey = "potoken_key_05",
                candidates = listOf(
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$badVid",
                        sourceUrl = "https://www.youtube.com/watch?v=$badVid",
                        youtubeVideoId = badVid,
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    ),
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$goodVid",
                        sourceUrl = "https://www.youtube.com/watch?v=$goodVid",
                        youtubeVideoId = goodVid,
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    )
                )
            )
        )

        val engine = FakeYtDlpEngine(
            downloadHandler = { url, outDir, stem, _ ->
                if (url.contains(badVid)) {
                    YtDlpDownloadResult(
                        ok = false,
                        errorKind = YtDlpErrorKind.PO_TOKEN_REQUIRED,
                        errorMessage = "PO token required for this YouTube client",
                        failureStage = "metadata",
                        httpStatus = 403
                    )
                } else {
                    val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                    YtDlpDownloadResult(
                        ok = true,
                        filePath = file.absolutePath,
                        ext = "m4a",
                        fileSizeBytes = file.length(),
                        videoId = goodVid,
                        durationSeconds = 200
                    )
                }
            },
            extractHandler = { _, _ ->
                throw AssertionError("extractInfo must NOT retry the same watch URL after PO_TOKEN_REQUIRED")
            }
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> }
        )

        assertTrue("Alternate YouTube candidate must recover cleanly", res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(0, engine.extractCalls.get())
        assertEquals(2, engine.downloadCalls.get())
        assertTrue(engine.downloadedUrls[0].contains(badVid))
        assertTrue(engine.downloadedUrls[1].contains(goodVid))
    }

    // -------------------------------------------------------------------------
    // 6. HTTP 404 classification, JSON parsing, download-stage bounded recovery
    // -------------------------------------------------------------------------
    @Test
    fun `06 http 404 is distinctly classified parsed and capped to 1 fresh download-stage retry`() = runBlocking {
        // Classification checks
        assertEquals(DownloadErrorCategory.HTTP_404, DownloadErrorClassifier.classifyHttpStatus(404))
        assertEquals(DownloadErrorCategory.HTTP_404, DownloadErrorClassifier.classifyFromMessage("HTTP Error 404: Not Found"))
        assertEquals(YtDlpErrorKind.HTTP_404, YtDlpErrorKind.fromCode("http_404", "HTTP Error 404: Not Found"))
        assertEquals(DownloadErrorCategory.HTTP_404, YtDlpErrorKind.HTTP_404.toDownloadErrorCategory())
        assertFalse(DownloadErrorCategory.HTTP_404 == DownloadErrorCategory.HTTP_403)
        assertFalse(DownloadErrorCategory.HTTP_404 == DownloadErrorCategory.INVALID_MEDIA_URL)

        // ChaquopyYtDlpEngine JSON parsing for failure_stage and http_status
        val parserEngine = ChaquopyYtDlpEngine.getInstance(context)
        val parsedDownload404 = parserEngine.parseDownloadResult(
            """{"ok":false,"error_code":"http_404","error_message":"HTTP Error 404: Not Found","failure_stage":"download","http_status":404}"""
        )
        assertEquals(YtDlpErrorKind.HTTP_404, parsedDownload404.errorKind)
        assertEquals("download", parsedDownload404.failureStage)
        assertEquals(404, parsedDownload404.httpStatus)

        val parsedMetadata404 = parserEngine.parseExtractResponse(
            """{"ok":false,"error_code":"http_404","error_message":"HTTP Error 404: Not Found","failure_stage":"metadata","http_status":404}"""
        )
        assertEquals(YtDlpErrorKind.HTTP_404, parsedMetadata404.errorKind)
        assertEquals("metadata", parsedMetadata404.failureStage)
        assertEquals(404, parsedMetadata404.httpStatus)

        // Persistent download-stage 404 must be strictly bounded to 1 fresh extraction attempt
        val deadUrl1 = "https://rr1.googlevideo.com/videoplayback?expire=4102444800&id=dead404_1"
        val deadUrl2 = "https://rr2.googlevideo.com/videoplayback?expire=4102444800&id=dead404_2"
        val attemptedUrls = mutableListOf<String>()

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_404,
                    errorMessage = "HTTP Error 404: Not Found",
                    failureStage = "download",
                    httpStatus = 404
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("vid404cap01", deadUrl2))
                )
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Missing CDN Segment",
            artist = "Drift",
            album = "NotFound",
            streamUrl = "https://www.youtube.com/watch?v=vid404cap01",
            durationSeconds = 200,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_vid404cap01",
            destinationTempFile = File(tempDir, "dl_404_cap.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, _, _, _ ->
                attemptedUrls.add(url)
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = false,
                    httpCode = 404,
                    errorCategory = DownloadErrorCategory.HTTP_404,
                    diagnosticMessage = "HTTP 404 Not Found"
                )
            }
        ) { _, _, _ -> }

        assertFalse(result.success)
        assertEquals(DownloadErrorCategory.HTTP_404, result.errorCategory)
        assertEquals("Download-stage HTTP 404 must cap fresh extraction retries at 1", 1, engine.extractCalls.get())
        assertEquals(listOf(deadUrl2), attemptedUrls)
    }

    // -------------------------------------------------------------------------
    // 7. HTTP 429 classification
    // -------------------------------------------------------------------------
    @Test
    fun `07 http 429 rate limit is distinctly classified across classifier and yt-dlp models`() {
        assertEquals(DownloadErrorCategory.HTTP_429, DownloadErrorClassifier.classifyHttpStatus(429))
        assertEquals(DownloadErrorCategory.HTTP_429, DownloadErrorClassifier.classifyFromMessage("HTTP Error 429: Too Many Requests"))
        assertEquals(YtDlpErrorKind.HTTP_429, YtDlpErrorKind.fromCode("http_429", "Too many requests"))
        assertEquals(DownloadErrorCategory.HTTP_429, YtDlpErrorKind.HTTP_429.toDownloadErrorCategory())
        assertTrue(DownloadErrorCategory.HTTP_429.isRetryable)
    }

    // -------------------------------------------------------------------------
    // 8. Expired media resource (expire= timestamp & HTTP 410 Gone)
    // -------------------------------------------------------------------------
    @Test
    fun `08 expired media url is detected invalidated and never retried`() = runBlocking {
        val expiredUrl = "https://rr1.googlevideo.com/videoplayback?expire=1700000000&sig=EXPIRED"
        val freshUrl = "https://rr2.googlevideo.com/videoplayback?expire=4102444800&sig=VALID"

        assertTrue(UnifiedExtractionCoordinator.isStreamUrlExpired(expiredUrl, nowEpochSeconds = 1_750_000_000L))
        assertFalse(UnifiedExtractionCoordinator.isStreamUrlExpired(freshUrl, nowEpochSeconds = 1_750_000_000L))
        assertEquals(DownloadErrorCategory.INVALID_MEDIA_URL, DownloadErrorClassifier.classifyHttpStatus(410))

        val attemptedUrls = mutableListOf<String>()
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.INVALID_MEDIA_URL,
                    errorMessage = "HTTP Error 410: Gone",
                    failureStage = "download",
                    httpStatus = 410
                )
            },
            extractHandler = { _, _ ->
                // Return both expiredUrl and freshUrl; coordinator MUST filter out expiredUrl!
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(
                        YtDlpTrackInfo(
                            videoId = "exp12345678",
                            webpageUrl = "https://www.youtube.com/watch?v=exp12345678",
                            title = "Expired Resource",
                            artist = "Clock",
                            durationSeconds = 200,
                            formats = listOf(
                                buildTrackInfo("exp12345678", expiredUrl).formats.first(),
                                buildTrackInfo("exp12345678", freshUrl).formats.first()
                            )
                        )
                    )
                )
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Expired Resource",
            artist = "Clock",
            album = "Time",
            streamUrl = "https://www.youtube.com/watch?v=exp12345678",
            durationSeconds = 200,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_exp12345678",
            destinationTempFile = File(tempDir, "dl_expired_rec.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, _, dest, _ ->
                attemptedUrls.add(url)
                val file = writeValidM4aAudio(dest)
                FlacStreamBufferManager.StreamDownloadAttemptResult(success = true, file = file, httpCode = 200)
            }
        ) { _, _, _ -> }

        assertTrue(result.success)
        assertEquals("Expired URL must be skipped without attempting transfer", listOf(freshUrl), attemptedUrls)
    }

    // -------------------------------------------------------------------------
    // 9. Unavailable video (metadata-stage 404 / PRIVATE_OR_UNAVAILABLE)
    // -------------------------------------------------------------------------
    @Test
    fun `09 unavailable video stops immediately without retrying watch url and falls back to alternate candidate`() = runBlocking {
        val deletedVid = "deleted4040"
        val workingVid = "working9999"
        val item = SearchResultItem(
            id = "yt_$deletedVid",
            title = "Lost Anthem",
            artist = "Signal",
            album = "Archive",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=$deletedVid"
        )
        UnifiedTrackCandidateStore.registerRecord(
            UnifiedTrackRecord(
                primaryItem = item,
                canonicalKey = "unavail_key_09",
                candidates = listOf(
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$deletedVid",
                        sourceUrl = "https://www.youtube.com/watch?v=$deletedVid",
                        youtubeVideoId = deletedVid,
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    ),
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$workingVid",
                        sourceUrl = "https://www.youtube.com/watch?v=$workingVid",
                        youtubeVideoId = workingVid,
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    )
                )
            )
        )

        val engine = FakeYtDlpEngine(
            downloadHandler = { url, outDir, stem, _ ->
                if (url.contains(deletedVid)) {
                    YtDlpDownloadResult(
                        ok = false,
                        errorKind = YtDlpErrorKind.HTTP_404,
                        errorMessage = "HTTP Error 404: Not Found (video removed)",
                        failureStage = "metadata",
                        httpStatus = 404
                    )
                } else {
                    val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                    YtDlpDownloadResult(
                        ok = true,
                        filePath = file.absolutePath,
                        ext = "m4a",
                        fileSizeBytes = file.length(),
                        videoId = workingVid,
                        durationSeconds = 200
                    )
                }
            },
            extractHandler = { _, _ ->
                throw AssertionError("Metadata-stage HTTP 404 must NOT retry extractInfo on the same unavailable video")
            }
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> }
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(0, engine.extractCalls.get())
        assertEquals(2, engine.downloadCalls.get())
    }

    // -------------------------------------------------------------------------
    // 10. Successful fresh extraction after recoverable download-stage HTTP 404
    // -------------------------------------------------------------------------
    @Test
    fun `10 download-stage http 404 recovers cleanly on single fresh extraction preserving headers`() = runBlocking {
        val deadUrl = "https://rr1.googlevideo.com/videoplayback?expire=4102444800&id=stale404"
        val freshUrl = "https://rr2.googlevideo.com/videoplayback?expire=4102444800&id=fresh200"
        val expectedHeaders = mapOf("User-Agent" to "AuvelisHeaderCheck/2.0", "Origin" to "https://www.youtube.com")
        var capturedHeaders: Map<String, String> = emptyMap()

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_404,
                    errorMessage = "HTTP Error 404: Not Found",
                    failureStage = "download",
                    httpStatus = 404
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("rec404ok123", freshUrl, headers = expectedHeaders))
                )
            }
        )

        val item = SearchResultItem(
            id = "yt_rec404ok123",
            title = "Recovered Wave",
            artist = "Coda",
            album = "Fresh",
            durationSeconds = 210,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=rec404ok123"
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, headers, dest, _ ->
                assertEquals(freshUrl, url)
                capturedHeaders = headers
                val file = writeValidM4aAudio(dest)
                FlacStreamBufferManager.StreamDownloadAttemptResult(success = true, file = file, httpCode = 200)
            }
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(1, engine.extractCalls.get())
        assertEquals(expectedHeaders, capturedHeaders)
    }

    // -------------------------------------------------------------------------
    // 11. Failed fallback returns classified, redacted error
    // -------------------------------------------------------------------------
    @Test
    fun `11 all providers failing returns classified redacted playback failure`() = runBlocking {
        val rawLeak = "HTTP Error 404: Not Found at https://rr1.googlevideo.com/videoplayback?sig=LEAKME999&pot=SECRET_POT"
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_404,
                    errorMessage = rawLeak,
                    failureStage = "metadata",
                    httpStatus = 404
                )
            }
        )

        val item = SearchResultItem(
            id = "yt_failall4041",
            title = "Unreachable Track",
            artist = "None",
            album = "Void",
            durationSeconds = 190,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=failall4041"
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp", "jiosaavn"),
            catalogStreamOverride = { "" },
            backoffDelayOverride = { _ -> }
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Failure)
        val failure = res as UnifiedExtractionCoordinator.PlaybackResolution.Failure
        assertEquals(DownloadErrorCategory.HTTP_404, failure.errorCategory)
        assertTrue(failure.message.contains("404"))
        assertFalse(failure.message.contains("LEAKME999"))
        assertFalse(failure.message.contains("SECRET_POT"))
    }

    // -------------------------------------------------------------------------
    // 12. User cancellation during recovery
    // -------------------------------------------------------------------------
    @Test
    fun `12 user cancellation during http 404 recovery propagates immediately`() = runBlocking {
        val enteredBackoff = CompletableDeferred<Unit>()
        val extractAfterCancel = AtomicInteger(0)

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_404,
                    errorMessage = "HTTP Error 404: Not Found",
                    failureStage = "download",
                    httpStatus = 404
                )
            },
            extractHandler = { _, _ ->
                extractAfterCancel.incrementAndGet()
                YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.HTTP_404)
            }
        )

        val item = SearchResultItem(
            id = "yt_cancel40401",
            title = "Cancel Recovery",
            artist = "User",
            album = "Stop",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=cancel40401"
        )

        val job = launch {
            UnifiedExtractionCoordinator.resolveForPlayback(
                context = context,
                item = item,
                ytDlpEngine = engine,
                enabledIdsOverride = setOf("yt-dlp"),
                backoffDelayOverride = {
                    enteredBackoff.complete(Unit)
                    delay(10_000L)
                }
            )
        }

        enteredBackoff.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(0, extractAfterCancel.get())
    }

    // -------------------------------------------------------------------------
    // 13. Queue prefetch prioritization, network caps, cache reuse & skip cancel
    // -------------------------------------------------------------------------
    @Test
    fun `13 queue prefetch prioritizes immediate next track enforces network caps reuses TempMusic and cancels on skip`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = QueuePrefetchCacheManager(context, scope).apply {
                settleDelayMs = 0L
                meteredNetworkOverrideForTesting = false
                dataSaverOverrideForTesting = false
            }

            val current = makeQueueEntry(100L, "Current Song", "Artist A")
            val next1 = makeQueueEntry(101L, "Immediate Next", "Artist B")
            val next2 = makeQueueEntry(102L, "Upcoming Two", "Artist C")
            val next3 = makeQueueEntry(103L, "Upcoming Three", "Artist D")
            val next4 = makeQueueEntry(104L, "Upcoming Four", "Artist E")

            // 13a. Immediate next track (slot 1) is scheduled FIRST, followed by slot 0, slot 2, slot 3 (duplicates & slot 4 excluded)
            val prioritized = manager.buildPrecacheTargets(
                currentEntry = current,
                upcomingEntries = listOf(next1, next1, next2, next3, next4),
                maxLookahead = QueuePrefetchCacheManager.PREFETCH_LOOKAHEAD_COUNT,
                prioritizeImmediateNext = true
            )
            assertEquals(listOf(1, 0, 2, 3), prioritized.map { it.first })
            assertEquals(listOf(101L, 100L, 102L, 103L), prioritized.map { it.second.track.id })

            // 13b. Metered network caps lookahead to immediate next track (1)
            manager.meteredNetworkOverrideForTesting = true
            manager.scheduleCurrentAndNextThreePrefetch(
                currentEntry = current,
                upcomingEntries = listOf(next1, next2, next3),
                isOfflineMode = true, // offline avoids real HTTP; status map still reflects exact target window
                getRegisteredStreamUrl = { null },
                onTrackPrefetched = { _, _ -> }
            )
            val meteredWindowIds = manager.prefetchStatusFlow.value.keys
            assertEquals(setOf(101L, 100L), meteredWindowIds)

            // 13c. Android Data Saver caps lookahead to 0 (no background upcoming downloads)
            manager.dataSaverOverrideForTesting = true
            manager.scheduleCurrentAndNextThreePrefetch(
                currentEntry = current,
                upcomingEntries = listOf(next1, next2, next3),
                isOfflineMode = true,
                getRegisteredStreamUrl = { null },
                onTrackPrefetched = { _, _ -> }
            )
            val dataSaverWindowIds = manager.prefetchStatusFlow.value.keys
            assertEquals(setOf(100L), dataSaverWindowIds)

            // 13d. TempAudioCacheManager reuse (even after an earlier cache miss!)
            assertNull(manager.getCachedFileForTrack(next2.track))
            val tempKey = TempAudioCacheManager.buildCacheKey("", next2.track.title, next2.track.artist)
            val staged = writeValidM4aAudio(File(tempDir, "shared_temp.m4a"))
            val committed = TempAudioCacheManager.commitToCache(
                context = context,
                sourceFile = staged,
                cacheKey = tempKey,
                preferredExt = "m4a",
                expectedDurationSec = 210
            )
            assertNotNull(committed)

            val reused = manager.getCachedFileForTrack(next2.track)
            assertNotNull("QueuePrefetchCacheManager must reuse validated TempMusic audio", reused)
            assertEquals(committed!!.canonicalPath, reused!!.canonicalPath)

            // 13e. Skip cancellation clears non-ready obsolete track entries while keeping READY_CACHED
            manager.meteredNetworkOverrideForTesting = false
            manager.dataSaverOverrideForTesting = false
            manager.scheduleCurrentAndNextThreePrefetch(
                currentEntry = current,
                upcomingEntries = listOf(next1, next2, next3),
                isOfflineMode = true,
                getRegisteredStreamUrl = { null },
                onTrackPrefetched = { _, _ -> }
            )
            manager.cancelPendingPrefetches(keepTrackId = next1.track.id)
            assertTrue(manager.prefetchStatusFlow.value.containsKey(next1.track.id))
            assertFalse(manager.prefetchStatusFlow.value.containsKey(next3.track.id))
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 14. Playback continues unblocked while background prefetch yields
    // -------------------------------------------------------------------------
    @Test
    fun `14 active playback resolves without being blocked by paused background prefetch`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val playbackActive = AtomicBoolean(true)
            val prefetchedCallbacks = AtomicInteger(0)

            val manager = QueuePrefetchCacheManager(context, scope).apply {
                settleDelayMs = 0L
                meteredNetworkOverrideForTesting = false
                dataSaverOverrideForTesting = false
            }

            // Pre-populate TempMusic for next1 so prefetch completes immediately once playback yields
            val current = makeQueueEntry(200L, "Playing Now", "Live Artist")
            val next1 = makeQueueEntry(201L, "Next Ready Track", "Next Artist")
            val next1Key = TempAudioCacheManager.buildCacheKey("", next1.track.title, next1.track.artist)
            val stagedNext = writeValidM4aAudio(File(tempDir, "next1_temp.m4a"))
            assertNotNull(
                TempAudioCacheManager.commitToCache(
                    context = context,
                    sourceFile = stagedNext,
                    cacheKey = next1Key,
                    preferredExt = "m4a",
                    expectedDurationSec = 210
                )
            )

            manager.scheduleCurrentAndNextThreePrefetch(
                currentEntry = current,
                upcomingEntries = listOf(next1),
                isOfflineMode = false,
                getRegisteredStreamUrl = { null },
                onTrackPrefetched = { _, _ -> prefetchedCallbacks.incrementAndGet() },
                shouldPauseForPlaybackOrUi = { playbackActive.get() }
            )

            // Active playback resolution executes concurrently and finishes cleanly
            val videoId = "liveplay200"
            val playItem = SearchResultItem(
                id = "yt_$videoId",
                title = "Playing Now",
                artist = "Live Artist",
                album = "Live",
                durationSeconds = 210,
                coverUrl = "",
                provider = "YouTube (yt-dlp)",
                streamUrl = "https://www.youtube.com/watch?v=$videoId"
            )
            val engine = FakeYtDlpEngine(
                downloadHandler = { _, outDir, stem, _ ->
                    val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                    YtDlpDownloadResult(
                        ok = true,
                        filePath = file.absolutePath,
                        ext = "m4a",
                        fileSizeBytes = file.length(),
                        videoId = videoId,
                        durationSeconds = 210
                    )
                }
            )

            val playbackRes = UnifiedExtractionCoordinator.resolveForPlayback(
                context = context,
                item = playItem,
                ytDlpEngine = engine,
                enabledIdsOverride = setOf("yt-dlp")
            )
            assertTrue(playbackRes is UnifiedExtractionCoordinator.PlaybackResolution.Success)

            // Release playback pause and verify background prefetch finishes cleanly and marks next1 READY_CACHED
            playbackActive.set(false)
            var ready = false
            repeat(40) {
                if (manager.prefetchStatusFlow.value[next1.track.id]?.status == PrefetchStatus.READY_CACHED) {
                    ready = true
                    return@repeat
                }
                delay(25L)
            }
            assertTrue("Next track should become READY_CACHED once playback settles", ready)
            assertTrue(prefetchedCallbacks.get() >= 1)
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 15. YouTube Top Charts trending update + instant candidate registration
    // -------------------------------------------------------------------------
    @Test
    fun `15 youtube top chart updates trending list and preregisters candidates for instant playback`() = runBlocking {
        val chartVid = "yttopchart1"
        val chartEngine = object : YtDlpEngine {
            override val status: StateFlow<YtDlpEngineStatus> = MutableStateFlow(
                YtDlpEngineStatus(isInitialized = true, isAvailable = true, healthCheckPassed = true)
            )
            override suspend fun ensureInitialized() = status.value
            override suspend fun reloadRuntime() = status.value
            override suspend fun searchYouTube(query: String, limit: Int) =
                YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
            override suspend fun fetchPlaylistTracks(playlistUrl: String, limit: Int): YtDlpSearchResponse {
                return YtDlpSearchResponse(
                    ok = true,
                    tracks = listOf(
                        YtDlpTrackInfo(
                            videoId = chartVid,
                            webpageUrl = "https://www.youtube.com/watch?v=$chartVid",
                            title = "Global Anthem",
                            artist = "Star Artist - Topic",
                            channel = "Star Artist - Topic",
                            durationSeconds = 212,
                            thumbnailUrl = "https://i.ytimg.com/vi/$chartVid/hqdefault.jpg"
                        )
                    )
                )
            }
            override suspend fun extractInfo(url: String, audioQualityId: String) =
                YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
            override suspend fun downloadAudio(
                url: String,
                outputDir: File,
                fileStem: String,
                audioQualityId: String,
                preferredExt: String,
                onProgress: (YtDlpDownloadProgress) -> Unit
            ) = YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.UNKNOWN)
        }

        com.anuj.obsidian.data.remote.MusicApiChartsModule.ytDlpEngineOverrideForTesting = chartEngine
        try {
            val topTracks = com.anuj.obsidian.data.remote.MusicApiChartsModule.fetchYouTubeTopChartTracks(
                playlistUrl = com.anuj.obsidian.data.remote.MusicApiChartsModule.YT_TOP_SONGS_GLOBAL_PLAYLIST,
                limit = 10,
                chartLabel = "YouTube Top Global"
            )
            assertEquals(1, topTracks.size)
            assertEquals("Global Anthem", topTracks[0].title)
            assertEquals("YouTube Top Global", topTracks[0].provider)

            // Candidate store must already hold the YouTube videoId -> zero fallback search on tap!
            val stored = UnifiedTrackCandidateStore.getCandidatesForItem(topTracks[0])
            assertTrue(stored.any { it.youtubeVideoId == chartVid })
        } finally {
            com.anuj.obsidian.data.remote.MusicApiChartsModule.ytDlpEngineOverrideForTesting = null
            com.anuj.obsidian.data.remote.MusicApiChartsModule.clearCacheForTesting()
        }
    }

    // -------------------------------------------------------------------------
    // 16. Provider health ranking, derivative rejection & device-adaptive prefetch
    // -------------------------------------------------------------------------
    @Test
    fun `16 provider tracker ranks healthier faster source and matcher rejects derivatives while prefetch scales by device tier`() {
        val tracker = com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker
        tracker.clear()
        try {
            tracker.recordSuccess(tracker.PROVIDER_YT_DLP, 250L)
            tracker.recordSuccess(tracker.PROVIDER_YT_DLP, 300L)
            tracker.recordFailure(tracker.PROVIDER_CATALOG, 4_500L)
            tracker.recordFailure(tracker.PROVIDER_CATALOG, 5_000L)
            assertTrue(tracker.shouldPreferProvider(tracker.PROVIDER_YT_DLP, tracker.PROVIDER_CATALOG))
            assertFalse(tracker.shouldPreferProvider(tracker.PROVIDER_CATALOG, tracker.PROVIDER_YT_DLP))
        } finally {
            tracker.clear()
        }

        // Derivative channel rejection & official Topic preference
        val requested = SearchResultItem(
            id = "cat_orig_16",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            provider = "Deezer"
        )
        val candidates = listOf(
            YtDlpTrackInfo(
                videoId = "karaoke0001",
                webpageUrl = "https://www.youtube.com/watch?v=karaoke0001",
                title = "Blinding Lights",
                artist = "Karaoke Hits Channel",
                channel = "Karaoke Hits Channel",
                durationSeconds = 200
            ),
            YtDlpTrackInfo(
                videoId = "slowed00002",
                webpageUrl = "https://www.youtube.com/watch?v=slowed00002",
                title = "Blinding Lights (Slowed + Reverb)",
                artist = "The Weeknd",
                channel = "Slowed Vibes",
                durationSeconds = 230
            ),
            YtDlpTrackInfo(
                videoId = "reupload003",
                webpageUrl = "https://www.youtube.com/watch?v=reupload003",
                title = "Blinding Lights",
                artist = "The Weeknd",
                channel = "Random Lyrics Hub",
                durationSeconds = 200
            ),
            YtDlpTrackInfo(
                videoId = "official004",
                webpageUrl = "https://www.youtube.com/watch?v=official004",
                title = "Blinding Lights",
                artist = "The Weeknd - Topic",
                channel = "The Weeknd - Topic",
                durationSeconds = 200
            )
        )
        val ranked = UnifiedExtractionCoordinator.rankYouTubeMatchesForCatalogItem(requested, candidates)
        assertTrue(ranked.none { it.videoId == "karaoke0001" || it.videoId == "slowed00002" })
        assertEquals("official004", ranked.first().videoId)

        // Device-tier adaptive prefetch window (POTATO caps lookahead to 1 immediate-next track)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = QueuePrefetchCacheManager(context, scope).apply {
                settleDelayMs = 0L
                meteredNetworkOverrideForTesting = false
                dataSaverOverrideForTesting = false
                deviceTierOverrideForTesting = com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO
            }
            val current = makeQueueEntry(300L, "Now", "A")
            val n1 = makeQueueEntry(301L, "Next 1", "B")
            val n2 = makeQueueEntry(302L, "Next 2", "C")
            val n3 = makeQueueEntry(303L, "Next 3", "D")
            manager.scheduleCurrentAndNextThreePrefetch(
                currentEntry = current,
                upcomingEntries = listOf(n1, n2, n3),
                isOfflineMode = true,
                getRegisteredStreamUrl = { null },
                onTrackPrefetched = { _, _ -> }
            )
            assertEquals(setOf(301L, 300L), manager.prefetchStatusFlow.value.keys)
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 17. Playback error classification, ALAC routing guard & verified tracking
    // -------------------------------------------------------------------------
    @Test
    fun `17 playback recovery coordinator classifies media3 http errors rejects remote alac misrouting and tracks verified outcomes`() {
        val remoteM4a = DownloadedTrack(
            id = 501L,
            title = "Streamed Song",
            artist = "Artist",
            album = "Single",
            durationSeconds = 195,
            format = "AAC",
            localFilePath = "https://cdn.example.com/stream/audio.m4a?expire=1900000000"
        )
        val localAlac = DownloadedTrack(
            id = 502L,
            title = "Studio Master",
            artist = "Artist",
            album = "Album",
            durationSeconds = 210,
            format = "ALAC",
            localFilePath = "/music/master.alac"
        )
        val localCaf = localAlac.copy(id = 503L, format = "Lossless", localFilePath = "/music/master.caf")

        assertFalse(
            "Remote HTTP .m4a streams must not be routed to local ALAC WAV decode",
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, remoteM4a)
        )
        assertTrue(
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, localAlac)
        )
        assertTrue(
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isPotentialAlacTrack(context, localCaf)
        )

        val spec = androidx.media3.datasource.DataSpec.Builder()
            .setUri("https://rr1.googlevideo.com/videoplayback?expire=1900000000")
            .build()
        for ((code, expectedCategory) in listOf(
            403 to DownloadErrorCategory.HTTP_403,
            404 to DownloadErrorCategory.HTTP_404,
            429 to DownloadErrorCategory.HTTP_429
        )) {
            val httpEx = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
                code,
                "HTTP $code",
                null,
                emptyMap(),
                spec,
                ByteArray(0)
            )
            val playbackEx = androidx.media3.common.PlaybackException(
                "HTTP error $code",
                httpEx,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            )
            assertEquals(
                code,
                com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.extractHttpStatusCode(playbackEx)
            )
            assertEquals(
                expectedCategory,
                com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.classifyPlaybackError(playbackEx)
            )
            assertTrue(
                "HTTP $code should be recoverable by stream/provider fallback",
                com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(playbackEx)
            )
        }

        val timeoutEx = androidx.media3.common.PlaybackException(
            "Connection timed out",
            java.net.SocketTimeoutException("timed out"),
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        )
        assertEquals(
            DownloadErrorCategory.CONNECTION_TIMEOUT,
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.classifyPlaybackError(timeoutEx)
        )
        assertTrue(
            com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(timeoutEx)
        )

        assertTrue(com.anuj.obsidian.data.model.PlaybackLoadingType.RECOVERING_STREAM.isRecovering)
        assertTrue(com.anuj.obsidian.data.model.PlaybackLoadingType.RECOVERING_STREAM.isLoading)
        assertFalse(com.anuj.obsidian.data.model.PlaybackLoadingType.NETWORK_BUFFERING.isRecovering)

        assertFalse(
            "Remix must not silently substitute an original recording",
            com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.isRecordingCompatible(
                reqTitle = "Levitating",
                reqArtist = "Dua Lipa",
                reqDurationSec = 203,
                candTitle = "Levitating (Club Remix)",
                candArtist = "Dua Lipa",
                candDurationSec = 203
            )
        )
        assertFalse(
            "Karaoke/tribute channel must not silently substitute studio recording",
            com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.isRecordingCompatible(
                reqTitle = "Levitating",
                reqArtist = "Dua Lipa",
                reqDurationSec = 203,
                candTitle = "Levitating",
                candArtist = "Karaoke Stars Band",
                candDurationSec = 203
            )
        )
        assertTrue(
            "Matching studio recording should be accepted",
            com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.isRecordingCompatible(
                reqTitle = "Levitating",
                reqArtist = "Dua Lipa",
                reqDurationSec = 203,
                candTitle = "Levitating",
                candArtist = "Dua Lipa",
                candDurationSec = 204
            )
        )

        val tracker = com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker
        tracker.clear()
        try {
            assertEquals(
                tracker.PROVIDER_YT_DLP,
                tracker.inferProviderId("https://rr2---sn.googlevideo.com/videoplayback")
            )
            tracker.recordPlaybackFailure(tracker.PROVIDER_CATALOG, DownloadErrorCategory.HTTP_403)
            tracker.recordPlaybackFailure(tracker.PROVIDER_CATALOG, DownloadErrorCategory.HTTP_404)
            val failedSnap = tracker.getSnapshot(tracker.PROVIDER_CATALOG)
            assertEquals(2, failedSnap.consecutiveFailures)
            assertEquals(2, failedSnap.playbackFailureCount)

            tracker.recordPlaybackStartSuccess(tracker.PROVIDER_CATALOG, latencyMs = 180L)
            val recoveredSnap = tracker.getSnapshot(tracker.PROVIDER_CATALOG)
            assertEquals(0, recoveredSnap.consecutiveFailures)
            assertEquals(1, recoveredSnap.playbackVerifiedCount)
            assertTrue(recoveredSnap.healthScore > failedSnap.healthScore)
        } finally {
            tracker.clear()
        }
    }

    @Test
    fun `16 yt-dlp failed_urls parse cleanly and are immediately blacklisted from recovery reuse`() = runBlocking {
        val rawFailedCdnUrl = "https://rr5---sn-example.googlevideo.com/videoplayback?expire=1999999999&id=bad403"
        val jsonPayload = """
            {
              "ok": false,
              "error_kind": "HTTP_403",
              "error_message": "HTTP Error 403: Forbidden",
              "http_status": 403,
              "failed_urls": ["$rawFailedCdnUrl"]
            }
        """.trimIndent()

        val parsed = ChaquopyYtDlpEngine.getInstance(context).parseDownloadResult(jsonPayload)
        assertFalse(parsed.ok)
        assertEquals(403, parsed.httpStatus)
        assertEquals(listOf(rawFailedCdnUrl), parsed.failedUrls)

        // Seed the failed URL into UnifiedTrackCandidateStore, then run recovery download
        val videoId = "badUrlTest01"
        val freshCdnUrl = "https://rr9---sn-example.googlevideo.com/videoplayback?expire=1999999999&id=good200"
        val stagedGood = writeValidM4aAudio(File(tempDir, "fresh_recovery.m4a"))
        val attemptedTransferUrls = mutableListOf<String>()

        val fakeEngine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    httpStatus = 403,
                    failureStage = "download",
                    errorMessage = "HTTP Error 403: Forbidden",
                    failedUrls = listOf(rawFailedCdnUrl)
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(
                        buildTrackInfo(videoId, freshCdnUrl, title = "Clean Recovery", artist = "Auvelis")
                    )
                )
            }
        )

        val item = SearchResultItem(
            id = "yt_$videoId",
            title = "Clean Recovery",
            artist = "Auvelis",
            album = "Album",
            durationSeconds = 210,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=$videoId"
        )
        UnifiedTrackCandidateStore.registerRecord(
            UnifiedTrackRecord(
                canonicalKey = "clean recovery::auvelis",
                primaryItem = item,
                candidates = listOf(
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_$videoId",
                        sourceUrl = "https://www.youtube.com/watch?v=$videoId",
                        youtubeVideoId = videoId,
                        directStreamUrls = listOf(rawFailedCdnUrl),
                        title = "Clean Recovery",
                        artist = "Auvelis",
                        durationSeconds = 210
                    )
                )
            )
        )

        val failedUrls = HashSet<String>()
        val result = UnifiedExtractionCoordinator.executeYtDlpDownloadWith403Recovery(
            ytUrl = "https://www.youtube.com/watch?v=$videoId",
            outputDir = tempDir,
            stem = "recovery_stem",
            audioQualityId = "hi_res_96",
            preferredExt = "m4a",
            expectedDurationSec = 210,
            ytDlpEngine = fakeEngine,
            candidateStore = UnifiedTrackCandidateStore,
            failedUrls = failedUrls,
            urlTransferFn = { url, _, dest, _ ->
                attemptedTransferUrls.add(url)
                stagedGood.copyTo(dest, overwrite = true)
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = true,
                    file = dest,
                    httpCode = 200
                )
            },
            backoffDelayFn = { _ -> }
        )

        assertTrue(result.success)
        assertTrue(
            "URL returned in Python failed_urls must be recorded in failedUrls set",
            rawFailedCdnUrl in failedUrls
        )
        assertFalse(
            "Recovery transfer must never retry a URL reported in Python failed_urls",
            rawFailedCdnUrl in attemptedTransferUrls
        )
        assertTrue(
            "Recovery transfer must use fresh CDN URL",
            freshCdnUrl in attemptedTransferUrls
        )
        val remainingUrls = UnifiedTrackCandidateStore.getRecordForItem(item)
            ?.candidates
            ?.flatMap { it.directStreamUrls }
            .orEmpty()
        assertFalse(
            "URL returned in Python failed_urls must be evicted from candidateStore",
            rawFailedCdnUrl in remainingUrls
        )
    }
}


