package com.anuj.obsidian

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.model.DownloadStatus
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.partylink.NodeMeshPeerSyncCoordinator
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import com.anuj.obsidian.data.remote.unified.ExtractionCandidate
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAudioFormat
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.ui.screens.DecentralizedNodeSyncPhase
import com.anuj.obsidian.ui.screens.computeBatchNodeSyncSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive regression suite verifying:
 * - HTTP 403 classification, URL invalidation, header-preserving fresh extraction recovery,
 *   bounded exponential backoff, fallback provider switching, and immediate cancellation propagation.
 * - Optional Node Mesh peer timeout bounding, duplicate retry prevention, partial vs complete
 *   failure reporting, queue banner error classification, and isolation from ordinary downloads.
 * - Log & error message redaction (never leaking signed URLs, tokens, cookies, or auth headers).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class Http403AndNodeMeshStabilizationTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "http403_nodemesh_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        UnifiedTrackCandidateStore.clear()
    }

    @After
    fun tearDown() {
        UnifiedTrackCandidateStore.clear()
        runCatching { tempDir.deleteRecursively() }
    }

    private fun writeValidM4aAudio(target: File, sizeBytes: Int = 65_536): File {
        target.parentFile?.mkdirs()
        val payload = ByteArray(sizeBytes)
        // Valid ISO BMFF / M4A ftyp box header ("....ftypM4A ")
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

    private class FakeYtDlpEngine(
        private val downloadHandler: suspend (String, File, String) -> YtDlpDownloadResult,
        private val extractHandler: suspend (String, Int) -> YtDlpExtractResponse = { _, _ ->
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.EXTRACTION_FAILURE)
        },
        private val searchHandler: suspend (String) -> YtDlpSearchResponse = {
            YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE)
        }
    ) : YtDlpEngine {
        val downloadCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)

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

        override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse =
            searchHandler(query)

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
            downloadCalls.incrementAndGet()
            return downloadHandler(url, outputDir, fileStem)
        }
    }

    private fun buildTrackInfo(
        videoId: String,
        url: String,
        headers: Map<String, String> = mapOf("User-Agent" to "AuvelisTestAgent/1.0", "Origin" to "https://www.youtube.com")
    ): YtDlpTrackInfo {
        return YtDlpTrackInfo(
            videoId = videoId,
            webpageUrl = "https://www.youtube.com/watch?v=$videoId",
            title = "Midnight Echoes",
            artist = "Solaris",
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
    // 1. Successful extraction (primary path, zero fallback/re-extraction)
    // -------------------------------------------------------------------------
    @Test
    fun `01 successful primary extraction completes without unnecessary retries`() = runBlocking {
        val backoffDelays = mutableListOf<Long>()
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, outDir, stem ->
                val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = file.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = file.length(),
                    videoId = "dQw4w9WgXcQ",
                    durationSeconds = 210
                )
            }
        )

        val dest = File(tempDir, "dl_primary.m4a")
        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Midnight Echoes",
            artist = "Solaris",
            album = "Neon Drift",
            streamUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            durationSeconds = 210,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_dQw4w9WgXcQ",
            destinationTempFile = dest,
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { ms -> backoffDelays.add(ms) }
        ) { _, _, _ -> }

        assertTrue("Expected successful download", result.success)
        assertNotNull(result.downloadedFile)
        assertTrue(result.downloadedFile!!.exists())
        assertEquals("YouTube (yt-dlp)", result.resolvedProviderLabel)
        assertEquals(1, engine.downloadCalls.get())
        assertEquals(0, engine.extractCalls.get())
        assertTrue("Primary success must not sleep for retry backoff", backoffDelays.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 2. First extraction URL returning 403 -> invalidated, headers preserved,
    //    never retried
    // -------------------------------------------------------------------------
    @Test
    fun `02 first extraction url returning 403 invalidates failed url and preserves request headers`() = runBlocking {
        val staleUrl = "https://rr1---sn-stale.googlevideo.com/videoplayback?expire=4102444800&sig=STALE_SECRET"
        val freshUrl = "https://rr2---sn-fresh.googlevideo.com/videoplayback?expire=4102444800&sig=FRESH_SECRET"
        val expectedHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 Auvelis/1.0",
            "Referer" to "https://www.youtube.com/"
        )

        // Seed candidate store with the stale URL to verify store-level invalidation
        val item = SearchResultItem(
            id = "yt_abc12345678",
            title = "Midnight Echoes",
            artist = "Solaris",
            album = "Neon Drift",
            durationSeconds = 210,
            coverUrl = "",
            provider = "YouTube (yt-dlp)",
            streamUrl = "https://www.youtube.com/watch?v=abc12345678"
        )
        UnifiedTrackCandidateStore.registerRecord(
            UnifiedTrackRecord(
                primaryItem = item,
                canonicalKey = "test_key_403",
                candidates = listOf(
                    ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = ExtractionProviderType.YT_DLP,
                        sourceTrackId = "yt_abc12345678",
                        sourceUrl = "https://www.youtube.com/watch?v=abc12345678",
                        youtubeVideoId = "abc12345678",
                        directStreamUrls = listOf(staleUrl),
                        title = item.title,
                        artist = item.artist,
                        durationSeconds = item.durationSeconds
                    )
                )
            )
        )

        val attemptedUrls = mutableListOf<String>()
        val capturedHeaders = mutableListOf<Map<String, String>>()

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, attempt ->
                val url = if (attempt == 1) staleUrl else freshUrl
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("abc12345678", url, expectedHeaders))
                )
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = item.title,
            artist = item.artist,
            album = item.album,
            streamUrl = item.streamUrl,
            durationSeconds = item.durationSeconds,
            isrc = "",
            providerSource = item.provider,
            sourceTrackId = item.id,
            destinationTempFile = File(tempDir, "dl_403_first.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, headers, dest, _ ->
                attemptedUrls.add(url)
                capturedHeaders.add(headers)
                if (url == staleUrl) {
                    FlacStreamBufferManager.StreamDownloadAttemptResult(
                        success = false,
                        httpCode = 403,
                        errorCategory = DownloadErrorCategory.HTTP_403,
                        diagnosticMessage = "HTTP 403 Forbidden"
                    )
                } else {
                    val file = writeValidM4aAudio(dest)
                    FlacStreamBufferManager.StreamDownloadAttemptResult(
                        success = true,
                        file = file,
                        httpCode = 200
                    )
                }
            }
        ) { _, _, _ -> }

        assertTrue("Fresh second extraction should recover from 403", result.success)
        assertEquals(listOf(staleUrl, freshUrl), attemptedUrls)
        assertEquals("Failed URL must never be retried twice", 1, attemptedUrls.count { it == staleUrl })
        assertEquals(expectedHeaders, capturedHeaders[0])
        assertEquals(expectedHeaders, capturedHeaders[1])

        // Verify staleUrl was purged from UnifiedTrackCandidateStore while canonical candidate remained intact
        val remaining = UnifiedTrackCandidateStore.getCandidatesForItem(item)
        assertFalse(
            "Stale 403 URL should be removed from candidate store",
            remaining.flatMap { it.directStreamUrls }.contains(staleUrl)
        )
    }

    // -------------------------------------------------------------------------
    // 3. Fresh extraction succeeding after 403 (with canonical metadata preserved)
    // -------------------------------------------------------------------------
    @Test
    fun `03 fresh extraction succeeds after primary 403 and validates audio stream`() = runBlocking {
        val freshUrl = "https://rr3---sn-ok.googlevideo.com/videoplayback?expire=4102444800&sig=OK"
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "ERROR: unable to download video data: HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(buildTrackInfo("xyz98765432", freshUrl))
                )
            }
        )

        val transferredUrls = mutableListOf<String>()
        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Canonical Title",
            artist = "Canonical Artist",
            album = "Canonical Album",
            streamUrl = "https://www.youtube.com/watch?v=xyz98765432",
            durationSeconds = 210,
            isrc = "USABC2400001",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_xyz98765432",
            destinationTempFile = File(tempDir, "dl_403_recovered.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, _, dest, _ ->
                transferredUrls.add(url)
                val validFile = writeValidM4aAudio(dest)
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = true,
                    file = validFile,
                    httpCode = 200
                )
            }
        ) { _, _, _ -> }

        assertTrue(result.success)
        assertNotNull(result.downloadedFile)
        assertTrue(FlacStreamBufferManager.isValidAudioFile(result.downloadedFile!!))
        assertEquals(1, engine.extractCalls.get())
        assertEquals(listOf(freshUrl), transferredUrls)
    }

    // -------------------------------------------------------------------------
    // 4. Fresh extraction also returning 403 -> bounded retries, never infinite,
    //    never retries identical URL
    // -------------------------------------------------------------------------
    @Test
    fun `04 fresh extraction also returning 403 stops boundedly and never retries same url`() = runBlocking {
        val urlA = "https://rr1.googlevideo.com/videoplayback?expire=4102444800&id=A"
        val urlB = "https://rr2.googlevideo.com/videoplayback?expire=4102444800&id=B"
        val attemptedUrls = mutableListOf<String>()

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, attempt ->
                // Attempt 1 returns urlA, Attempt 2 returns both urlA (already failed!) and urlB
                val formats = if (attempt == 1) {
                    listOf(buildTrackInfo("vid403bound", urlA).formats.first())
                } else {
                    listOf(
                        buildTrackInfo("vid403bound", urlA).formats.first(),
                        buildTrackInfo("vid403bound", urlB).formats.first()
                    )
                }
                YtDlpExtractResponse(
                    ok = true,
                    tracks = listOf(
                        YtDlpTrackInfo(
                            videoId = "vid403bound",
                            webpageUrl = "https://www.youtube.com/watch?v=vid403bound",
                            title = "Restricted Song",
                            artist = "Artist",
                            durationSeconds = 200,
                            formats = formats
                        )
                    )
                )
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Restricted Song",
            artist = "Artist",
            album = "Album",
            streamUrl = "https://www.youtube.com/watch?v=vid403bound",
            durationSeconds = 200,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_vid403bound",
            destinationTempFile = File(tempDir, "dl_403_bounded.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> },
            urlTransferOverride = { url, _, _, _ ->
                attemptedUrls.add(url)
                FlacStreamBufferManager.StreamDownloadAttemptResult(
                    success = false,
                    httpCode = 403,
                    errorCategory = DownloadErrorCategory.HTTP_403,
                    diagnosticMessage = "HTTP 403 Forbidden"
                )
            }
        ) { _, _, _ -> }

        assertFalse("Should fail after bounded fresh extraction attempts", result.success)
        assertEquals(DownloadErrorCategory.HTTP_403, result.errorCategory)
        assertEquals("Fresh extraction attempts must be strictly bounded to 2", 2, engine.extractCalls.get())
        assertEquals("urlA must NOT be retried on attempt 2", listOf(urlA, urlB), attemptedUrls)
    }

    // -------------------------------------------------------------------------
    // 5. Fallback provider succeeding when yt-dlp persistently fails with 403
    // -------------------------------------------------------------------------
    @Test
    fun `05 fallback catalog provider succeeds after yt-dlp persistent 403`() = runBlocking {
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            }
        )

        val fallbackInvocations = AtomicInteger(0)
        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Fallback Anthem",
            artist = "Aurora",
            album = "Horizon",
            streamUrl = "https://www.youtube.com/watch?v=fb123456789",
            durationSeconds = 210,
            isrc = "USFBK2400009",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_fb123456789",
            destinationTempFile = File(tempDir, "dl_fallback_ok.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp", "jiosaavn"),
            backoffDelayOverride = { _ -> },
            catalogDownloadOverride = { dest ->
                fallbackInvocations.incrementAndGet()
                writeValidM4aAudio(dest)
            }
        ) { _, _, _ -> }

        assertTrue("Catalog fallback must succeed after yt-dlp 403", result.success)
        assertEquals(1, fallbackInvocations.get())
        assertNotNull(result.downloadedFile)
        assertTrue(FlacStreamBufferManager.isValidAudioFile(result.downloadedFile!!))
    }

    // -------------------------------------------------------------------------
    // 6. All providers failing -> useful classified final error + redacted logs
    // -------------------------------------------------------------------------
    @Test
    fun `06 all providers failing returns classified error and redacts sensitive url details`() = runBlocking {
        val leakyRawError =
            "ERROR: HTTP Error 403: Forbidden on https://rr1.googlevideo.com/videoplayback?sig=TOPSECRET123&pot=PO_SECRET_TOKEN Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret"
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = leakyRawError
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = leakyRawError
                )
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "All Fail Track",
            artist = "Ghost",
            album = "Void",
            streamUrl = "https://www.youtube.com/watch?v=af123456789",
            durationSeconds = 180,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_af123456789",
            destinationTempFile = File(tempDir, "dl_all_fail.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp", "jiosaavn"),
            backoffDelayOverride = { _ -> },
            catalogDownloadOverride = { null }
        ) { _, _, _ -> }

        assertFalse(result.success)
        assertEquals(DownloadErrorCategory.HTTP_403, result.errorCategory)
        assertTrue(result.errorMessage.contains("403"))
        assertFalse("Must never leak signed query sig=", result.errorMessage.contains("TOPSECRET123"))
        assertFalse("Must never leak PO token", result.errorMessage.contains("PO_SECRET_TOKEN"))
        assertFalse("Must never leak Bearer token", result.errorMessage.contains("eyJhbGciOiJIUzI1NiJ9"))

        // Directly verify DownloadErrorClassifier redaction & all distinct error categories
        val sanitized = DownloadErrorClassifier.sanitizeDiagnosticMessage(leakyRawError)
        assertFalse(sanitized.contains("TOPSECRET123"))
        assertFalse(sanitized.contains("PO_SECRET_TOKEN"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(sanitized.contains("[redacted]"))

        assertEquals(DownloadErrorCategory.HTTP_403, DownloadErrorClassifier.classifyHttpStatus(403))
        assertEquals(DownloadErrorCategory.HTTP_429, DownloadErrorClassifier.classifyHttpStatus(429))
        assertEquals(DownloadErrorCategory.CONNECTION_TIMEOUT, DownloadErrorClassifier.classifyThrowable(SocketTimeoutException("read timed out")))
        assertEquals(DownloadErrorCategory.DNS_FAILURE, DownloadErrorClassifier.classifyThrowable(UnknownHostException("unable to resolve host")))
        assertEquals(DownloadErrorCategory.EXTRACTION_FAILURE, DownloadErrorClassifier.classifyFromMessage("Signature extraction challenge failed"))
        assertEquals(DownloadErrorCategory.INVALID_MEDIA_URL, DownloadErrorClassifier.classifyFromMessage("HTTP 410 Gone expired stream"))
        assertEquals(DownloadErrorCategory.UNSUPPORTED_FORMAT, DownloadErrorClassifier.classifyFromMessage("Requested format is not available"))
        assertEquals(DownloadErrorCategory.PEER_TIMEOUT, DownloadErrorClassifier.classifyFromMessage("Peer timed out during sync"))
        assertEquals(DownloadErrorCategory.INSUFFICIENT_STORAGE, DownloadErrorClassifier.classifyThrowable(IOException("ENOSPC: No space left on device")))
        assertEquals(DownloadErrorCategory.USER_CANCELLED, DownloadErrorClassifier.classifyThrowable(CancellationException("cancelled")))
    }

    // -------------------------------------------------------------------------
    // 7. Network timeout classification & bounded recovery
    // -------------------------------------------------------------------------
    @Test
    fun `07 network timeout is classified as CONNECTION_TIMEOUT and fails cleanly`() = runBlocking {
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.CONNECTION_TIMEOUT,
                    errorMessage = "Read timed out contacting media CDN"
                )
            },
            extractHandler = { _, _ ->
                throw SocketTimeoutException("connect timed out")
            }
        )

        val result = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Slow Network Song",
            artist = "Drift",
            album = "Latency",
            streamUrl = "https://www.youtube.com/watch?v=to123456789",
            durationSeconds = 190,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_to123456789",
            destinationTempFile = File(tempDir, "dl_timeout.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { _ -> }
        ) { _, _, _ -> }

        assertFalse(result.success)
        assertEquals(DownloadErrorCategory.CONNECTION_TIMEOUT, result.errorCategory)
        assertTrue(result.errorMessage.contains("timed out", ignoreCase = true))
        assertEquals(2, engine.extractCalls.get())
    }

    // -------------------------------------------------------------------------
    // 8. Cancellation during retry propagates immediately without continuing
    // -------------------------------------------------------------------------
    @Test
    fun `08 cancellation during retry backoff propagates CancellationException immediately`() = runBlocking {
        val backoffEntered = CompletableDeferred<Unit>()
        val extractCallsAfterCancel = AtomicInteger(0)

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, _ ->
                extractCallsAfterCancel.incrementAndGet()
                YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.HTTP_403)
            }
        )

        val job = launch {
            UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
                context = context,
                title = "Cancel Me",
                artist = "Interrupt",
                album = "Stop",
                streamUrl = "https://www.youtube.com/watch?v=cn123456789",
                durationSeconds = 200,
                isrc = "",
                providerSource = "YouTube (yt-dlp)",
                sourceTrackId = "yt_cn123456789",
                destinationTempFile = File(tempDir, "dl_cancel.m4a"),
                estimatedTotalBytes = 65_536L,
                ytDlpEngine = engine,
                enabledIdsOverride = setOf("yt-dlp"),
                backoffDelayOverride = {
                    backoffEntered.complete(Unit)
                    delay(10_000L) // Will be cancelled immediately
                }
            ) { _, _, _ -> }
        }

        backoffEntered.await()
        job.cancel()
        job.join()

        assertTrue("Job must terminate in cancelled state", job.isCancelled)
        assertEquals("No fresh extraction should run after cancellation", 0, extractCallsAfterCancel.get())
    }

    // -------------------------------------------------------------------------
    // 9. Peer timeout + accurate partial vs complete failure reporting & UI banner
    // -------------------------------------------------------------------------
    @Test
    fun `09 peer timeout is bounded and distinguishes partial success from complete failure`() = runBlocking {
        val coordinator = NodeMeshPeerSyncCoordinator(
            connectTimeoutMs = 60L,
            maxAttempts = 2,
            baseBackoffMs = 20L,
            maxBackoffMs = 100L,
            backoffDelayFn = { _ -> }
        )

        val singleResult = coordinator.syncPeer("192.168.1.44") {
            delay(1_000L) // Exceeds 60ms timeout
            true
        }
        assertTrue(singleResult is NodeMeshPeerSyncCoordinator.PeerSyncResult.Failed)
        val failed = singleResult as NodeMeshPeerSyncCoordinator.PeerSyncResult.Failed
        assertEquals(DownloadErrorCategory.PEER_TIMEOUT, failed.errorCategory)
        assertEquals(2, failed.attemptsUsed)
        assertFalse(coordinator.isSyncInFlight("192.168.1.44"))

        // Partial success vs complete failure batch reporting
        val progressUpdates = mutableListOf<Float>()
        val partialReport = coordinator.syncPeers(
            peerIds = listOf("peer-ok", "peer-timeout"),
            onProgress = { progressUpdates.add(it) }
        ) { peerId, _ ->
            if (peerId == "peer-ok") {
                true
            } else {
                delay(500L)
                true
            }
        }
        assertTrue(partialReport.isPartialSuccess)
        assertFalse(partialReport.isCompleteFailure)
        assertFalse(partialReport.isCompleteSuccess)
        assertEquals(1, partialReport.syncedCount)
        assertEquals(1, partialReport.failedCount)
        assertEquals(DownloadErrorCategory.PEER_TIMEOUT, partialReport.failedPeers["peer-timeout"])
        assertEquals(0.5f, partialReport.progress, 0.01f)
        assertEquals(listOf(0.5f, 1.0f), progressUpdates)

        // Verify HomeDownloadQueueCards banner does NOT mislabel HTTP 403 as PEER TIMEOUT
        val http403Banner = computeBatchNodeSyncSummary(
            listOf(
                DownloadTask(
                    taskId = 10L,
                    title = "Track 403",
                    artist = "Artist",
                    album = "Album",
                    status = DownloadStatus.FAILED,
                    provider = "YouTube (yt-dlp)",
                    errorMessage = DownloadErrorCategory.HTTP_403.userMessage
                )
            )
        )
        assertEquals(DecentralizedNodeSyncPhase.DEGRADED_NODE_RETRY, http403Banner.phase)
        assertFalse("Banner must not report PEER TIMEOUT for HTTP 403", http403Banner.statusHeadline.contains("PEER TIMEOUT"))
        assertTrue("Banner should report HTTP 403 FORBIDDEN", http403Banner.statusHeadline.contains("HTTP 403 FORBIDDEN"))
        assertFalse(http403Banner.isPartialSuccess)

        val partialBanner = computeBatchNodeSyncSummary(
            listOf(
                DownloadTask(
                    taskId = 11L,
                    title = "Track OK",
                    artist = "Artist",
                    album = "Album",
                    status = DownloadStatus.COMPLETED,
                    progress = 1f,
                    provider = "YouTube (yt-dlp)"
                ),
                DownloadTask(
                    taskId = 12L,
                    title = "Track Timeout",
                    artist = "Artist",
                    album = "Album",
                    status = DownloadStatus.FAILED,
                    provider = "PartyLink",
                    errorMessage = DownloadErrorCategory.PEER_TIMEOUT.userMessage
                )
            )
        )
        assertTrue(partialBanner.isPartialSuccess)
        assertTrue(partialBanner.statusHeadline.contains("PARTIAL SYNC"))
        assertTrue(partialBanner.statusHeadline.contains("PEER TIMEOUT"))
        assertTrue(partialBanner.statusHeadline.contains("1 FAILED • 1 SYNCED"))
    }

    // -------------------------------------------------------------------------
    // 10. Node Mesh failure while ordinary downloads remain operational
    // -------------------------------------------------------------------------
    @Test
    fun `10 node mesh peer timeout never blocks or breaks ordinary audio downloads`() = runBlocking {
        val peerCoordinator = NodeMeshPeerSyncCoordinator(
            connectTimeoutMs = 50L,
            maxAttempts = 2,
            backoffDelayFn = { _ -> }
        )

        val peerJob = async {
            peerCoordinator.syncPeers(listOf("10.0.0.99", "10.0.0.100")) { _, _ ->
                delay(500L)
                false
            }
        }

        val engine = FakeYtDlpEngine(
            downloadHandler = { _, outDir, stem ->
                val file = writeValidM4aAudio(File(outDir, "$stem.m4a"))
                YtDlpDownloadResult(
                    ok = true,
                    filePath = file.absolutePath,
                    ext = "m4a",
                    fileSizeBytes = file.length(),
                    videoId = "indep123456",
                    durationSeconds = 210
                )
            }
        )

        val downloadResult = UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Independent Download",
            artist = "Local Hero",
            album = "Resilience",
            streamUrl = "https://www.youtube.com/watch?v=indep123456",
            durationSeconds = 210,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_indep123456",
            destinationTempFile = File(tempDir, "dl_independent.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp")
        ) { _, _, _ -> }

        val peerReport = peerJob.await()

        assertTrue("Peer batch should report complete failure cleanly", peerReport.isCompleteFailure)
        assertEquals(2, peerReport.failedCount)
        assertTrue("Ordinary download must still succeed independently", downloadResult.success)
        assertNotNull(downloadResult.downloadedFile)
        assertTrue(FlacStreamBufferManager.isValidAudioFile(downloadResult.downloadedFile!!))
    }

    // -------------------------------------------------------------------------
    // 11. Duplicate retry / sync prevention
    // -------------------------------------------------------------------------
    @Test
    fun `11 duplicate concurrent peer sync requests are suppressed cleanly`() = runBlocking {
        val coordinator = NodeMeshPeerSyncCoordinator(
            connectTimeoutMs = 2_000L,
            maxAttempts = 1,
            backoffDelayFn = { _ -> }
        )
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val probeCount = AtomicInteger(0)

        val first = async {
            coordinator.syncPeer("192.168.1.77") {
                probeCount.incrementAndGet()
                firstStarted.complete(Unit)
                releaseFirst.await()
                true
            }
        }

        firstStarted.await()
        assertTrue(coordinator.isSyncInFlight("192.168.1.77"))

        // Second concurrent sync for the same peer must be immediately suppressed
        val duplicate = coordinator.syncPeer("192.168.1.77") {
            probeCount.incrementAndGet()
            true
        }

        releaseFirst.complete(Unit)
        val firstResult = first.await()

        assertTrue(firstResult is NodeMeshPeerSyncCoordinator.PeerSyncResult.Synced)
        assertTrue(duplicate is NodeMeshPeerSyncCoordinator.PeerSyncResult.DuplicateIgnored)
        assertEquals("Underlying probe must execute exactly once", 1, probeCount.get())
        assertFalse(coordinator.isSyncInFlight("192.168.1.77"))
    }

    // -------------------------------------------------------------------------
    // 12. Retry exponential backoff (both 403 extraction & Node Mesh peer sync)
    // -------------------------------------------------------------------------
    @Test
    fun `12 exponential backoff increases monotonically and stays bounded`() = runBlocking {
        // Direct formula checks
        assertEquals(350L, DownloadErrorClassifier.computeBackoffMs(attempt = 1, baseDelayMs = 350L, maxDelayMs = 4_000L))
        assertEquals(700L, DownloadErrorClassifier.computeBackoffMs(attempt = 2, baseDelayMs = 350L, maxDelayMs = 4_000L))
        assertEquals(1_400L, DownloadErrorClassifier.computeBackoffMs(attempt = 3, baseDelayMs = 350L, maxDelayMs = 4_000L))
        assertEquals(2_800L, DownloadErrorClassifier.computeBackoffMs(attempt = 4, baseDelayMs = 350L, maxDelayMs = 4_000L))
        assertEquals(4_000L, DownloadErrorClassifier.computeBackoffMs(attempt = 5, baseDelayMs = 350L, maxDelayMs = 4_000L))
        assertEquals(4_000L, DownloadErrorClassifier.computeBackoffMs(attempt = 10, baseDelayMs = 350L, maxDelayMs = 4_000L))

        // Verify UnifiedExtractionCoordinator records strictly increasing backoff delays on retries
        val extractionDelays = mutableListOf<Long>()
        val engine = FakeYtDlpEngine(
            downloadHandler = { _, _, _ ->
                YtDlpDownloadResult(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            },
            extractHandler = { _, _ ->
                YtDlpExtractResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.HTTP_403,
                    errorMessage = "HTTP Error 403: Forbidden"
                )
            }
        )

        UnifiedExtractionCoordinator.downloadTrackUsingUnifiedProviders(
            context = context,
            title = "Backoff Track",
            artist = "Timer",
            album = "Cadence",
            streamUrl = "https://www.youtube.com/watch?v=bk123456789",
            durationSeconds = 200,
            isrc = "",
            providerSource = "YouTube (yt-dlp)",
            sourceTrackId = "yt_bk123456789",
            destinationTempFile = File(tempDir, "dl_backoff.m4a"),
            estimatedTotalBytes = 65_536L,
            ytDlpEngine = engine,
            enabledIdsOverride = setOf("yt-dlp"),
            backoffDelayOverride = { ms -> extractionDelays.add(ms) }
        ) { _, _, _ -> }

        assertEquals(listOf(350L, 700L), extractionDelays)

        // Verify NodeMeshPeerSyncCoordinator records strictly increasing bounded backoff delays
        val peerDelays = mutableListOf<Long>()
        val peerCoordinator = NodeMeshPeerSyncCoordinator(
            connectTimeoutMs = 100L,
            maxAttempts = 4,
            baseBackoffMs = 350L,
            maxBackoffMs = 1_000L,
            backoffDelayFn = { ms -> peerDelays.add(ms) }
        )

        val peerRes = peerCoordinator.syncPeer("192.168.1.99") { false }
        assertTrue(peerRes is NodeMeshPeerSyncCoordinator.PeerSyncResult.Failed)
        assertEquals(listOf(350L, 700L, 1_000L), peerDelays)
    }
}
