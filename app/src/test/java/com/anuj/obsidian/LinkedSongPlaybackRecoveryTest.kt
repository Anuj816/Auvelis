package com.anuj.obsidian

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer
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
import com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
import com.anuj.obsidian.ui.player.PlaybackErrorRecoveryHandler
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import com.anuj.obsidian.ui.player.QueuePrefetchCacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Comprehensive verification suite for the linked-song / "The page needs to be reloaded." fix:
 *  - YouTube extraction reload recovery (fresh bypass-cache extraction + JSON version parsing)
 *  - Intelligent provider fallback with strict song-identity preservation and failed-provider exclusion
 *  - Distinct HTTP 403 / 404 / 429 (cooldown + immediate failover) / 5xx / timeout / DNS handling
 *  - HTML-as-stream rejection across Media3 Content-Type predicate, OkHttp transfer, and magic-byte validation
 *  - Valid M4A audio payload delivery end-to-end over HTTP
 *  - Media3 recovery safety (IO_UNSPECIFIED, InvalidContentTypeException, stale callback guard,
 *    terminal error deduplication, permanent download protection)
 *  - Redacted diagnostic formatting (no tokens, cookies, signatures, or full signed URLs)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LinkedSongPlaybackRecoveryTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "linked_song_recovery_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        TempAudioCacheManager.setActivePlaybackUri(null)
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.delete() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.delete() }
        UnifiedTrackCandidateStore.clear()
        ProviderPerformanceTracker.clear()
    }

    @After
    fun tearDown() {
        TempAudioCacheManager.setActivePlaybackUri(null)
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.delete() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.delete() }
        UnifiedTrackCandidateStore.clear()
        ProviderPerformanceTracker.clear()
        runCatching { tempDir.deleteRecursively() }
    }

    private fun buildValidM4aBytes(sizeBytes: Int = 65_536): ByteArray {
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
        return payload
    }

    private fun writeValidM4aAudio(target: File, sizeBytes: Int = 65_536): File {
        target.parentFile?.mkdirs()
        target.writeBytes(buildValidM4aBytes(sizeBytes))
        return target
    }

    private class FakeYtDlpEngine(
        private val downloadHandler: suspend (String, File, String, Int) -> YtDlpDownloadResult = { _, _, _, _ ->
            YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.EXTRACTION_FAILURE)
        },
        private val extractHandler: suspend (String, Int, Boolean) -> YtDlpExtractResponse = { _, _, _ ->
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.EXTRACTION_FAILURE)
        },
        private val searchHandler: suspend (String, Int) -> YtDlpSearchResponse = { _, _ ->
            YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE)
        }
    ) : YtDlpEngine {
        val downloadCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val extractFreshCalls = AtomicInteger(0)
        val searchCalls = AtomicInteger(0)

        override val status: StateFlow<YtDlpEngineStatus> = MutableStateFlow(
            YtDlpEngineStatus(
                isInitialized = true,
                isAvailable = true,
                healthCheckPassed = true,
                ytDlpVersion = "2026.12.06",
                ytDlpEjsVersion = "0.9.0"
            )
        )

        override suspend fun ensureInitialized(): YtDlpEngineStatus = status.value
        override suspend fun reloadRuntime(): YtDlpEngineStatus = status.value

        override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse {
            return searchHandler(query, searchCalls.incrementAndGet())
        }

        override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse {
            return extractHandler(url, extractCalls.incrementAndGet(), false)
        }

        override suspend fun extractInfoFresh(url: String, audioQualityId: String): YtDlpExtractResponse {
            extractFreshCalls.incrementAndGet()
            return extractHandler(url, extractCalls.incrementAndGet(), true)
        }

        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ): YtDlpDownloadResult {
            return downloadHandler(url, outputDir, fileStem, downloadCalls.incrementAndGet())
        }
    }

    private fun buildTrackInfo(videoId: String, url: String, title: String = "Blinding Lights", artist: String = "The Weeknd"): YtDlpTrackInfo {
        return YtDlpTrackInfo(
            videoId = videoId,
            webpageUrl = "https://www.youtube.com/watch?v=$videoId",
            title = title,
            artist = artist,
            durationSeconds = 200,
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
                    httpHeaders = mapOf("User-Agent" to "Auvelis/Test")
                )
            )
        )
    }

    // -------------------------------------------------------------------------
    // 1. Reload error classification, version parsing, and fresh recovery
    // -------------------------------------------------------------------------
    @Test
    fun `01 youtube client reload error recovers cleanly via extractInfoFresh with valid audio payload`() = runBlocking {
        assertEquals(
            DownloadErrorCategory.CLIENT_RELOAD_REQUIRED,
            DownloadErrorClassifier.classifyFromMessage("ERROR: [youtube] fHI8X4OXluQ: The page needs to be reloaded.")
        )
        assertEquals(
            DownloadErrorCategory.CLIENT_RELOAD_REQUIRED,
            DownloadErrorClassifier.classifyFromMessage("This content isn't available.")
        )
        assertEquals(
            YtDlpErrorKind.CLIENT_RELOAD_REQUIRED,
            YtDlpErrorKind.fromCode("client_reload_required", "The page needs to be reloaded.")
        )

        val parserEngine = ChaquopyYtDlpEngine.getInstance(context)
        val parsed = parserEngine.parseDownloadResult(
            """{"ok":false,"error_code":"client_reload_required","error_message":"The page needs to be reloaded.","failure_stage":"metadata","http_status":0,"extractor_version":"2026.12.06","ejs_version":"0.9.0","client_profile":"default"}"""
        )
        assertEquals(YtDlpErrorKind.CLIENT_RELOAD_REQUIRED, parsed.errorKind)
        assertEquals("2026.12.06", parsed.extractorVersion)
        assertEquals("0.9.0", parsed.ejsVersion)
        assertEquals("default", parsed.clientProfile)

        val freshUrl = "https://rr2---sn-example.googlevideo.com/videoplayback?expire=4102444800&mime=audio%2Fmp4"
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.CLIENT_RELOAD_REQUIRED,
                    errorMessage = "The page needs to be reloaded.",
                    failureStage = "metadata",
                    extractorVersion = "2026.12.06",
                    ejsVersion = "0.9.0",
                    clientProfile = "default"
                )
            },
            extractHandler = { _, _, bypassCache ->
                assertTrue("Recovery must call extractInfoFresh with bypassCache=true", bypassCache)
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("fHI8X4OXluQ", freshUrl)),
                    extractorVersion = "2026.12.06",
                    ejsVersion = "0.9.0",
                    clientProfile = "alt_non_pot"
                )
            }
        )

        val item = SearchResultItem(
            id = "yt_fHI8X4OXluQ",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=fHI8X4OXluQ"
        )

        val result = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, _, dest, _ ->
                assertEquals(freshUrl, url)
                val file = writeValidM4aAudio(dest)
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = true,
                    file = file,
                    httpCode = 200,
                    contentType = "audio/mp4"
                )
            }
        )

        assertTrue(result is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val ok = result as UnifiedExtractionCoordinator.PlaybackResolution.Success
        assertEquals(1, engine.extractFreshCalls.get())
        val resolvedFile = File(Uri.parse(ok.playableUriOrUrl).path!!)
        assertTrue("Recovered audio file must have valid M4A audio magic bytes", FlacStreamBufferManager.isValidAudioFile(resolvedFile))
    }

    // -------------------------------------------------------------------------
    // 2. Intelligent provider fallback + failed provider exclusion + rate-limit
    // -------------------------------------------------------------------------
    @Test
    fun `02 http 429 skips yt-dlp hammering records cooldown and falls back to alternate provider`() = runBlocking {
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_429,
                    errorMessage = "HTTP Error 429: Too Many Requests",
                    failureStage = "download",
                    httpStatus = 429
                )
            },
            extractHandler = { _, _, _ ->
                throw AssertionError("HTTP 429 must NOT trigger fresh extraction retries against the rate-limited provider")
            }
        )

        val catalogHits = AtomicInteger(0)
        val item = SearchResultItem(
            id = "yt_ratelim4291",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=ratelim4291"
        )

        val result = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp", "jiosaavn"),
            backoffDelayOverride = { _ -> },
            catalogStreamOverride = {
                catalogHits.incrementAndGet()
                "https://cdn.example.com/audio/blinding_lights.m4a"
            }
        )

        assertTrue("Should fall back cleanly to catalog provider", result is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        val ok = result as UnifiedExtractionCoordinator.PlaybackResolution.Success
        assertEquals("https://cdn.example.com/audio/blinding_lights.m4a", ok.playableUriOrUrl)
        assertEquals(0, engine.extractCalls.get())
        assertEquals(1, catalogHits.get())
        assertTrue("YouTube provider must enter rate-limit cooldown after HTTP 429", ProviderPerformanceTracker.isProviderRateLimited("yt-dlp"))

        // Calling again with excludedProviders = setOf("yt-dlp") must NOT invoke yt-dlp at all
        val secondResult = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp", "jiosaavn"),
            excludedProviders = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            catalogStreamOverride = { "https://cdn.example.com/audio/blinding_lights_2.m4a" }
        )
        assertTrue(secondResult is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals("Excluded yt-dlp provider must not be retried", 1, engine.downloadCalls.get())
    }

    // -------------------------------------------------------------------------
    // 3. Strict song identity preservation during fallback matching
    // -------------------------------------------------------------------------
    @Test
    fun `03 provider fallback preserves song identity and rejects remixes live slowed covers and wrong tracks`() {
        val requested = SearchResultItem(
            id = "spotify_orig01",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            provider = "Spotify"
        )

        val candidates = listOf(
            YtDlpTrackInfo("remix000001", "https://www.youtube.com/watch?v=remix000001", "Blinding Lights (Club Remix)", "The Weeknd", durationSeconds = 205),
            YtDlpTrackInfo("live0000002", "https://www.youtube.com/watch?v=live0000002", "Blinding Lights (Live at Wembley)", "The Weeknd", durationSeconds = 210),
            YtDlpTrackInfo("slow0000003", "https://www.youtube.com/watch?v=slow0000003", "Blinding Lights (Slowed + Reverb)", "Slowed Vibes", durationSeconds = 240),
            YtDlpTrackInfo("cov00000004", "https://www.youtube.com/watch?v=cov00000004", "Blinding Lights (Acoustic Cover)", "Indie Cover Channel", durationSeconds = 198),
            YtDlpTrackInfo("diff0000005", "https://www.youtube.com/watch?v=diff0000005", "Save Your Tears", "The Weeknd", durationSeconds = 215),
            YtDlpTrackInfo("long0000006", "https://www.youtube.com/watch?v=long0000006", "Blinding Lights", "The Weeknd", durationSeconds = 360),
            YtDlpTrackInfo("orig0000007", "https://www.youtube.com/watch?v=orig0000007", "Blinding Lights", "The Weeknd - Topic", channel = "The Weeknd - Topic", durationSeconds = 200)
        )

        val ranked = UnifiedExtractionCoordinator.rankYouTubeMatchesForCatalogItem(requested, candidates)
        assertEquals("Only the authentic studio recording should match", 1, ranked.size)
        assertEquals("orig0000007", ranked.first().videoId)

        // Also verify UnifiedTrackNormalizer.areSameRecording rejects derivative editions
        val metaOrig = UnifiedTrackNormalizer.normalizeItem(requested)
        val remixItem = requested.copy(id = "cat_remix", title = "Blinding Lights (Remix)")
        assertFalse(
            UnifiedTrackNormalizer.areSameRecording(
                requested, metaOrig, remixItem, UnifiedTrackNormalizer.normalizeItem(remixItem)
            )
        )
        val liveItem = requested.copy(id = "cat_live", title = "Blinding Lights (Live)")
        assertFalse(
            UnifiedTrackNormalizer.areSameRecording(
                requested, metaOrig, liveItem, UnifiedTrackNormalizer.normalizeItem(liveItem)
            )
        )
    }

    // -------------------------------------------------------------------------
    // 4. HTTP 403, 404, 429, 5xx, timeout, and DNS distinct classification
    // -------------------------------------------------------------------------
    @Test
    fun `04 distinct classification for HTTP 403 404 429 5xx timeouts and DNS outages`() {
        assertEquals(DownloadErrorCategory.HTTP_403, DownloadErrorClassifier.classifyHttpStatus(403))
        assertEquals(DownloadErrorCategory.HTTP_404, DownloadErrorClassifier.classifyHttpStatus(404))
        assertEquals(DownloadErrorCategory.HTTP_429, DownloadErrorClassifier.classifyHttpStatus(429))
        assertEquals(DownloadErrorCategory.HTTP_5XX, DownloadErrorClassifier.classifyHttpStatus(500))
        assertEquals(DownloadErrorCategory.HTTP_5XX, DownloadErrorClassifier.classifyHttpStatus(502))
        assertEquals(DownloadErrorCategory.HTTP_5XX, DownloadErrorClassifier.classifyHttpStatus(503))
        assertEquals(DownloadErrorCategory.CONNECTION_TIMEOUT, DownloadErrorClassifier.classifyHttpStatus(504))
        assertEquals(DownloadErrorCategory.INVALID_MEDIA_URL, DownloadErrorClassifier.classifyHttpStatus(410))

        assertEquals(DownloadErrorCategory.HTTP_5XX, DownloadErrorClassifier.classifyFromMessage("HTTP Error 503: Service Unavailable"))
        assertEquals(DownloadErrorCategory.DNS_FAILURE, DownloadErrorClassifier.classifyThrowable(UnknownHostException("youtube.com")))
        assertEquals(DownloadErrorCategory.CONNECTION_TIMEOUT, DownloadErrorClassifier.classifyThrowable(SocketTimeoutException("Read timed out")))
    }

    // -------------------------------------------------------------------------
    // 5. HTML error page rejected as stream; genuine M4A stream accepted
    // -------------------------------------------------------------------------
    @Test
    fun `05 html error page with HTTP 200 is rejected across Media3 predicate OkHttp transfer and magic bytes`() = runBlocking {
        // 5a. Media3 Content-Type predicate
        assertFalse(ObsidianCacheDataSourceFactory.isValidAudioContentType("text/html; charset=utf-8"))
        assertFalse(ObsidianCacheDataSourceFactory.isValidAudioContentType("application/xhtml+xml"))
        assertFalse(ObsidianCacheDataSourceFactory.isValidAudioContentType("application/json"))
        assertFalse(ObsidianCacheDataSourceFactory.isValidAudioContentType("text/plain"))
        assertFalse(ObsidianCacheDataSourceFactory.isValidAudioContentType("application/xml"))
        assertTrue(ObsidianCacheDataSourceFactory.isValidAudioContentType("audio/mp4"))
        assertTrue(ObsidianCacheDataSourceFactory.isValidAudioContentType("audio/flac"))
        assertTrue(ObsidianCacheDataSourceFactory.isValidAudioContentType("audio/webm"))
        assertTrue(ObsidianCacheDataSourceFactory.isValidAudioContentType("application/octet-stream"))
        assertTrue(ObsidianCacheDataSourceFactory.isValidAudioContentType(null))

        // 5b. Magic-byte validation rejects HTML bytes even with .m4a extension
        val fakeHtmlM4a = File(tempDir, "fake_html.m4a").apply {
            writeText("<!DOCTYPE html><html><body>The page needs to be reloaded.</body></html>".repeat(500))
        }
        assertFalse(FlacStreamBufferManager.isValidAudioFile(fakeHtmlM4a))

        // 5c. Local HTTP server returning 200 OK with text/html must be rejected by downloadUrlWithHeaders
        ServerSocket(0).use { htmlServer ->
            val port = htmlServer.localPort
            val serverThread = thread(start = true) {
                runCatching {
                    htmlServer.accept().use { sock ->
                        sock.soTimeout = 3000
                        val reader = sock.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val body = "<!DOCTYPE html><html><body>The page needs to be reloaded.</body></html>"
                            .toByteArray(StandardCharsets.UTF_8)
                        val resp = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray(StandardCharsets.US_ASCII))
                        sock.getOutputStream().write(body)
                        sock.getOutputStream().flush()
                    }
                }
            }
            val dest = File(tempDir, "rejected_html_stream.m4a")
            val attempt = FlacStreamBufferManager.downloadUrlWithHeaders(
                targetUrl = "http://127.0.0.1:$port/videoplayback",
                outputFile = dest
            )
            serverThread.join(3000)
            assertFalse("HTML response must never succeed as audio", attempt.success)
            assertEquals(DownloadErrorCategory.INVALID_MEDIA_URL, attempt.errorCategory)
            assertTrue(attempt.contentType.contains("text/html", ignoreCase = true))
        }

        // 5d. Local HTTP server returning 200 OK with audio/mp4 + valid M4A payload must succeed
        ServerSocket(0).use { audioServer ->
            val port = audioServer.localPort
            val m4aPayload = buildValidM4aBytes(65_536)
            val serverThread = thread(start = true) {
                runCatching {
                    audioServer.accept().use { sock ->
                        sock.soTimeout = 3000
                        val reader = sock.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val resp = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: audio/mp4\r\n" +
                            "Content-Length: ${m4aPayload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray(StandardCharsets.US_ASCII))
                        sock.getOutputStream().write(m4aPayload)
                        sock.getOutputStream().flush()
                    }
                }
            }
            val dest = File(tempDir, "valid_audio_stream.m4a")
            val attempt = FlacStreamBufferManager.downloadUrlWithHeaders(
                targetUrl = "http://127.0.0.1:$port/videoplayback",
                outputFile = dest
            )
            serverThread.join(3000)
            assertTrue("Genuine M4A HTTP response must succeed", attempt.success)
            assertNotNull(attempt.file)
            assertTrue(FlacStreamBufferManager.isValidAudioFile(attempt.file!!))
        }
    }

    // -------------------------------------------------------------------------
    // 6. HTTP 5xx temporary error recovers on fresh extraction
    // -------------------------------------------------------------------------
    @Test
    fun `06 http 503 triggers bounded fresh recovery and succeeds with valid audio`() = runBlocking {
        val freshUrl = "https://rr3---sn-example.googlevideo.com/videoplayback?expire=4102444800&mime=audio%2Fmp4"
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_5XX,
                    errorMessage = "HTTP Error 503: Service Unavailable",
                    failureStage = "download",
                    httpStatus = 503
                )
            },
            extractHandler = { _, _, _ ->
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("http503rec1", freshUrl))
                )
            }
        )

        val item = SearchResultItem(
            id = "yt_http503rec1",
            title = "Temporary Outage Track",
            artist = "Nova",
            album = "Recovery",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=http503rec1"
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { _, _, dest, _ ->
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = true,
                    file = writeValidM4aAudio(dest),
                    httpCode = 200,
                    contentType = "audio/mp4"
                )
            }
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Success)
        assertEquals(1, engine.extractFreshCalls.get())
    }

    // -------------------------------------------------------------------------
    // 7. Unsupported / unavailable track fails cleanly without infinite retries
    // -------------------------------------------------------------------------
    @Test
    fun `07 private or DRM track fails fast without fresh extraction retries`() = runBlocking {
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.DRM_PROTECTED,
                    errorMessage = "This video is DRM protected",
                    failureStage = "metadata"
                )
            },
            extractHandler = { _, _, _ ->
                throw AssertionError("DRM_PROTECTED tracks must not retry extractInfoFresh")
            }
        )

        val item = SearchResultItem(
            id = "yt_drmtrack001",
            title = "DRM Track",
            artist = "Label",
            album = "Protected",
            durationSeconds = 200,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=drmtrack001"
        )

        val res = UnifiedExtractionCoordinator.resolveForPlayback(
            context = context,
            item = item,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> }
        )

        assertTrue(res is UnifiedExtractionCoordinator.PlaybackResolution.Failure)
        assertEquals(DownloadErrorCategory.EXTRACTION_FAILURE, (res as UnifiedExtractionCoordinator.PlaybackResolution.Failure).errorCategory)
        assertEquals(0, engine.extractCalls.get())
    }

    // -------------------------------------------------------------------------
    // 8. Media3 recovery classification, terminal error deduplication, stale
    //    callback protection, and permanent download preservation
    // -------------------------------------------------------------------------
    @Test
    fun `08 media3 recovery classifies IO_UNSPECIFIED and InvalidContentType deduplicates terminal errors and protects permanent files`() {
        val ioUnspecified = PlaybackException(
            "Source error",
            java.io.IOException("Unexpected EOF"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        )
        assertTrue(PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(ioUnspecified))

        val htmlDataSpec = DataSpec(Uri.parse("https://rr1.googlevideo.com/videoplayback?sig=SECRET123&pot=TOKEN999"))
        val invalidContentCause = HttpDataSource.InvalidContentTypeException("text/html; charset=utf-8", htmlDataSpec)
        val invalidContentErr = PlaybackException(
            "Invalid content type",
            invalidContentCause,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
        )
        assertTrue(PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(invalidContentErr))
        assertEquals("text/html; charset=utf-8", PlayerErrorRecoveryCoordinator.extractInvalidContentType(invalidContentErr))
        assertEquals(DownloadErrorCategory.INVALID_MEDIA_URL, PlayerErrorRecoveryCoordinator.classifyPlaybackError(invalidContentErr))
        assertTrue(PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(invalidContentErr).contains("invalid response", ignoreCase = true))

        // Verify terminal error deduplication in PlaybackErrorRecoveryHandler when offline (non-recoverable path)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val activeReqId = AtomicLong(42L)
            val errorMsgCount = AtomicInteger(0)
            val errorCallbackCount = AtomicInteger(0)
            val currentTrack = DownloadedTrack(
                id = 77L,
                title = "Offline Track",
                artist = "Artist",
                album = "Offline Album",
                durationSeconds = 210,
                localFilePath = "/storage/emulated/0/Music/permanent_song.flac",
                providerSource = "Local"
            )
            val handler = PlaybackErrorRecoveryHandler(
                context = context,
                scope = scope,
                playerLock = Any(),
                activePlaybackRequestId = activeReqId,
                resolvedStreamUrls = ConcurrentHashMap(),
                getStreamCacheKey = { "key_${it.id}" },
                queuePrefetchManager = QueuePrefetchCacheManager(context, scope),
                isOfflineModeProvider = { true },
                currentPlayingTrackProvider = { currentTrack },
                setCurrentPlayingTrack = {},
                setCurrentLoadingType = {},
                isReleasedProvider = { false },
                withPlayer = {},
                buildMediaItem = { _, uri -> MediaItem.fromUri(uri) },
                clampSeekTargetMs = { pos, _, _ -> pos },
                cancelBufferingWatchdog = {},
                stopPlayingFlagsForUnrecoverableError = {},
                emitAuthoritativeState = {},
                skipToNextInternal = {},
                pausePlayer = {},
                onLoadingStateChanged = {},
                onErrorMessage = { errorMsgCount.incrementAndGet() },
                onError = { errorCallbackCount.incrementAndGet() }
            )

            // Fire the same error twice for requestId=42 -> must only emit terminal error ONCE
            val nonRecoverable = PlaybackException(
                "Decoder failed",
                IllegalStateException("codec error"),
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            )
            handler.handlePlayerError(nonRecoverable)
            handler.handlePlayerError(nonRecoverable)
            assertEquals("Duplicate terminal error messages for same requestId must be suppressed", 1, errorMsgCount.get())
            assertEquals("Duplicate terminal onError callbacks for same requestId must be suppressed", 1, errorCallbackCount.get())
        } finally {
            scope.cancel()
        }

        // Permanent download outside cacheDir must NEVER be deleted by invalidateFailedPlaybackSource
        val permanentDir = File(context.filesDir, "permanent_downloads_test_${System.nanoTime()}").apply { mkdirs() }
        val permanentFile = writeValidM4aAudio(File(permanentDir, "saved_album_track.m4a"))
        try {
            UnifiedExtractionCoordinator.invalidateFailedPlaybackSource(context, permanentFile.absolutePath)
            assertTrue("Permanent download file must never be deleted during stream recovery", permanentFile.exists())
        } finally {
            permanentDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 9. Structured diagnostic redaction (never logs secrets or signed URLs)
    // -------------------------------------------------------------------------
    @Test
    fun `09 diagnostic summaries strictly redact signed URLs bearer tokens cookies and pot parameters`() {
        val leakyCause = java.io.IOException(
            "Failed https://rr1---sn-abc.googlevideo.com/videoplayback?sig=TOP_SECRET_SIG&pot=PRIVATE_POT&expire=1700000000 " +
                "Authorization: Bearer SUPER_SECRET_JWT Cookie: SID=PRIVATE_COOKIE"
        )
        val playbackEx = PlaybackException(
            "Source error",
            leakyCause,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        )
        val summary = PlayerErrorRecoveryCoordinator.formatDiagnosticSummary(
            error = playbackEx,
            trackId = 1234L,
            provider = "YouTube (yt-dlp)"
        )
        assertTrue(summary.contains("trackId=1234"))
        assertTrue(summary.contains("provider=YouTube (yt-dlp)"))
        assertTrue(summary.contains("ERROR_CODE_IO_UNSPECIFIED"))
        assertFalse("Must never leak signature", summary.contains("TOP_SECRET_SIG"))
        assertFalse("Must never leak PO token", summary.contains("PRIVATE_POT"))
        assertFalse("Must never leak Bearer token", summary.contains("SUPER_SECRET_JWT"))
        assertFalse("Must never leak Cookie", summary.contains("PRIVATE_COOKIE"))
    }
}
