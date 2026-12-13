package com.anuj.obsidian

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiLinkResolvers
import com.anuj.obsidian.data.remote.MusicApiProviderSearch
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.UnifiedSearchMerger
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAudioFormat
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadProgress
import com.anuj.obsidian.data.remote.ytdlp.YtDlpDownloadResult
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpSearchResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnifiedSearchAndYtDlpTest {

    private class FakeYtDlpEngine(
        private val onSearch: suspend (String, Int) -> YtDlpSearchResponse = { _, _ ->
            YtDlpSearchResponse(ok = true, tracks = emptyList())
        },
        private val onExtract: suspend (String, String) -> YtDlpExtractResponse = { _, _ ->
            YtDlpExtractResponse(ok = false, errorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE)
        },
        private val onDownload: suspend (String, File, String, String, String, (YtDlpDownloadProgress) -> Unit) -> YtDlpDownloadResult =
            { _, _, _, _, _, _ -> YtDlpDownloadResult(ok = false, errorKind = YtDlpErrorKind.UNKNOWN) }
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
        override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse = onExtract(url, audioQualityId)
        override suspend fun downloadAudio(
            url: String,
            outputDir: File,
            fileStem: String,
            audioQualityId: String,
            preferredExt: String,
            onProgress: (YtDlpDownloadProgress) -> Unit
        ): YtDlpDownloadResult = onDownload(url, outputDir, fileStem, audioQualityId, preferredExt, onProgress)
    }

    @Before
    fun setUp() {
        UnifiedTrackCandidateStore.clear()
    }

    @After
    fun tearDown() {
        UnifiedTrackCandidateStore.clear()
    }

    @Test
    fun `searchUnifiedTracks executes catalog and yt-dlp concurrently and merges unique matches`() = runBlocking {
        val catalogStarted = AtomicInteger(0)
        val ytStarted = AtomicInteger(0)

        val catalogTracks = listOf(
            SearchResultItem(
                id = "saavn_nc_1",
                title = "Night Changes",
                artist = "One Direction",
                album = "FOUR",
                durationSeconds = 226,
                coverUrl = "https://cdn.example.com/four.jpg",
                provider = "JioSaavn",
                isrc = "GBHMU1400142",
                streamUrl = "https://aac.saavncdn.com/night_changes_320.mp4",
                popularityScore = 950_000L,
                isMetadataOnly = false
            ),
            SearchResultItem(
                id = "deezer_perf_1",
                title = "Perfect",
                artist = "One Direction",
                album = "Made In The A.M.",
                durationSeconds = 230,
                coverUrl = "https://cdn.example.com/mitam.jpg",
                provider = "Deezer",
                popularityScore = 700_000L
            )
        )

        val ytTracks = listOf(
            YtDlpTrackInfo(
                videoId = "syFZfO_wfMQ",
                webpageUrl = "https://www.youtube.com/watch?v=syFZfO_wfMQ",
                title = "One Direction - Night Changes (Official Video)",
                artist = "OneDirectionVEVO",
                channel = "OneDirectionVEVO",
                durationSeconds = 228,
                thumbnailUrl = "https://i.ytimg.com/vi/syFZfO_wfMQ/hqdefault.jpg",
                viewCount = 820_000_000L
            ),
            YtDlpTrackInfo(
                videoId = "aBcDeFgHiJk",
                webpageUrl = "https://www.youtube.com/watch?v=aBcDeFgHiJk",
                title = "One Direction - Night Changes (Slowed + Reverb)",
                artist = "NightVibes",
                channel = "NightVibes",
                durationSeconds = 259,
                viewCount = 4_200_000L
            )
        )

        val fakeEngine = FakeYtDlpEngine(
            onSearch = { _, _ ->
                ytStarted.incrementAndGet()
                delay(40)
                YtDlpSearchResponse(ok = true, tracks = ytTracks)
            }
        )

        val merged = MusicApiService.searchUnifiedTracks(
            rawQuery = "Night Changes One Direction",
            ytDlpEngineOverride = fakeEngine,
            catalogSearchOverride = {
                catalogStarted.incrementAndGet()
                delay(40)
                catalogTracks
            },
            enabledIdsOverride = setOf("jiosaavn", "deezer", "ytmusic-spotiflac")
        )

        assertEquals(1, catalogStarted.get())
        assertEquals(1, ytStarted.get())
        // Night Changes (catalog + yt-dlp) deduplicated to 1, plus Perfect, plus Night Changes (Slowed + Reverb) = 3
        assertEquals(3, merged.size)

        val nightChanges = merged.first { it.title.equals("Night Changes", ignoreCase = true) }
        assertFalse(nightChanges.isMetadataOnly)
        assertTrue(nightChanges.provider.contains("JioSaavn", ignoreCase = true))
        assertTrue(nightChanges.provider.contains("YouTube", ignoreCase = true))

        // Both extraction candidates (catalog direct + yt-dlp with videoId) must be retained behind the single item
        val candidates = UnifiedTrackCandidateStore.getCandidatesForItem(nightChanges)
        assertTrue(candidates.any { it.providerType == ExtractionProviderType.CATALOG_DIRECT })
        val ytCandidate = candidates.firstOrNull { it.providerType == ExtractionProviderType.YT_DLP }
        assertNotNull(ytCandidate)
        assertEquals("syFZfO_wfMQ", ytCandidate!!.youtubeVideoId)
        assertEquals("https://www.youtube.com/watch?v=syFZfO_wfMQ", ytCandidate.sourceUrl)

        // Distinct Slowed + Reverb edition must be preserved separately
        assertTrue(merged.any { it.title.contains("Slowed", ignoreCase = true) })
    }

    @Test
    fun `searchUnifiedTracks isolates provider failures independently`() = runBlocking {
        val ytOnly = listOf(
            YtDlpTrackInfo(
                videoId = "kJQP7kiw5Fk",
                webpageUrl = "https://www.youtube.com/watch?v=kJQP7kiw5Fk",
                title = "Luis Fonsi - Despacito ft. Daddy Yankee (Official Video)",
                artist = "LuisFonsiVEVO",
                durationSeconds = 281,
                viewCount = 8_000_000_000L
            )
        )
        val workingYt = FakeYtDlpEngine(onSearch = { _, _ -> YtDlpSearchResponse(ok = true, tracks = ytOnly) })

        // Case 1: Catalog throws -> yt-dlp results still succeed
        val fromYtWhenCatalogFails = MusicApiService.searchUnifiedTracks(
            rawQuery = "Despacito",
            ytDlpEngineOverride = workingYt,
            catalogSearchOverride = { throw RuntimeException("Simulated catalog 503 outage") },
            enabledIdsOverride = setOf("jiosaavn", "ytmusic-spotiflac")
        )
        assertEquals(1, fromYtWhenCatalogFails.size)
        assertEquals("Despacito ft. Daddy Yankee", fromYtWhenCatalogFails.first().title)
        assertFalse(fromYtWhenCatalogFails.first().isMetadataOnly)

        // Case 2: yt-dlp errors -> catalog results still succeed
        val failingYt = FakeYtDlpEngine(
            onSearch = { _, _ ->
                YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.NETWORK_ERROR, errorMessage = "Timeout")
            }
        )
        val catalogFallback = listOf(
            SearchResultItem(
                id = "saavn_desp",
                title = "Despacito",
                artist = "Luis Fonsi",
                album = "Vida",
                durationSeconds = 229,
                coverUrl = "",
                provider = "JioSaavn",
                streamUrl = "https://aac.saavncdn.com/despacito_320.mp4"
            )
        )
        val fromCatalogWhenYtFails = MusicApiService.searchUnifiedTracks(
            rawQuery = "Despacito",
            ytDlpEngineOverride = failingYt,
            catalogSearchOverride = { catalogFallback },
            enabledIdsOverride = setOf("jiosaavn", "ytmusic-spotiflac")
        )
        assertEquals(1, fromCatalogWhenYtFails.size)
        assertEquals("Despacito", fromCatalogWhenYtFails.first().title)
    }

    @Test
    fun `UnifiedSearchMerger preserves distinct versions remix live acoustic cover slowed`() {
        val original = SearchResultItem(
            id = "saavn_orig",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "",
            provider = "JioSaavn",
            streamUrl = "https://aac.saavncdn.com/blinding_320.mp4"
        )
        val variants = listOf(
            YtDlpTrackInfo("11111111111", "https://www.youtube.com/watch?v=11111111111", "The Weeknd - Blinding Lights (Official Audio)", "The Weeknd - Topic", durationSeconds = 200),
            YtDlpTrackInfo("22222222222", "https://www.youtube.com/watch?v=22222222222", "The Weeknd - Blinding Lights (Remix)", "DJ Mix", durationSeconds = 215),
            YtDlpTrackInfo("33333333333", "https://www.youtube.com/watch?v=33333333333", "The Weeknd - Blinding Lights (Live at SoFi)", "The Weeknd", durationSeconds = 210),
            YtDlpTrackInfo("44444444444", "https://www.youtube.com/watch?v=44444444444", "Blinding Lights (Acoustic Cover)", "Jane Doe", durationSeconds = 198),
            YtDlpTrackInfo("55555555555", "https://www.youtube.com/watch?v=55555555555", "The Weeknd - Blinding Lights (Instrumental)", "Backing Tracks", durationSeconds = 200)
        )

        val merged = UnifiedSearchMerger.mergeResults(
            query = "Blinding Lights",
            catalogItems = listOf(original),
            ytTracks = variants,
            enabledIds = setOf("jiosaavn", "ytmusic-spotiflac")
        )

        // Original + Official Audio merge into 1, while Remix, Live, Acoustic Cover, Instrumental all stay distinct = 5
        assertEquals(5, merged.size)
        val origCandidates = UnifiedTrackCandidateStore.getCandidatesForItem(
            merged.first { it.id == "saavn_orig" }
        )
        assertTrue(origCandidates.any { it.youtubeVideoId == "11111111111" })
        assertTrue(origCandidates.any { it.providerType == ExtractionProviderType.CATALOG_DIRECT })
    }

    @Test
    fun `sanitizeSearchResults preserves authentic short durations without fake 210s inflation`() {
        val shortInterlude = SearchResultItem(
            id = "saavn_short",
            title = "Intro Interlude",
            artist = "Artist A",
            album = "LP",
            durationSeconds = 38,
            coverUrl = "",
            provider = "JioSaavn",
            streamUrl = "https://aac.saavncdn.com/interlude_320.mp4"
        )
        val unknownDur = shortInterlude.copy(id = "saavn_zero", title = "Outro", durationSeconds = 0)
        val sanitized = MusicApiProviderSearch.sanitizeSearchResults(
            listOf(shortInterlude, unknownDur),
            allowMetadataOnly = false
        )
        assertEquals(38, sanitized.first { it.id == "saavn_short" }.durationSeconds)
        assertEquals(0, sanitized.first { it.id == "saavn_zero" }.durationSeconds)
    }

    @Test
    fun `resolveYouTubeMusicLink extracts watch and playlist URLs via yt-dlp and stores candidates`() = runBlocking {
        val watchTrack = YtDlpTrackInfo(
            videoId = "dQw4w9WgXcQ",
            webpageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Rick Astley - Never Gonna Give You Up (Official Music Video)",
            artist = "Rick Astley",
            durationSeconds = 213,
            formats = listOf(
                YtDlpAudioFormat(
                    formatId = "140",
                    ext = "m4a",
                    acodec = "mp4a.40.2",
                    abrKbps = 128,
                    tbrKbps = 128,
                    asrHz = 44100,
                    filesizeBytes = 3_400_000L,
                    url = "https://rr1---sn-example.googlevideo.com/videoplayback?id=140"
                )
            )
        )
        val fakeEngine = FakeYtDlpEngine(
            onExtract = { url, _ ->
                if (url.contains("list=")) {
                    YtDlpExtractResponse(
                        ok = true,
                        isPlaylist = true,
                        playlistTitle = "80s Classics",
                        tracks = listOf(
                            watchTrack,
                            watchTrack.copy(
                                videoId = "fJ9rUzIMcZQ",
                                webpageUrl = "https://www.youtube.com/watch?v=fJ9rUzIMcZQ",
                                title = "Queen - Bohemian Rhapsody",
                                artist = "Queen",
                                durationSeconds = 354
                            )
                        )
                    )
                } else {
                    YtDlpExtractResponse(ok = true, tracks = listOf(watchTrack))
                }
            }
        )

        val single = MusicApiLinkResolvers.resolveYouTubeMusicLink(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            ytDlpEngineOverride = fakeEngine
        )
        assertEquals(1, single.size)
        assertEquals("Never Gonna Give You Up", single.first().title)
        assertEquals("Rick Astley", single.first().artist)
        assertEquals(213, single.first().durationSeconds)
        val cands = UnifiedTrackCandidateStore.getCandidatesForItem(single.first())
        assertTrue(cands.any { it.youtubeVideoId == "dQw4w9WgXcQ" })

        val playlist = MusicApiLinkResolvers.resolveYouTubeMusicLink(
            "https://www.youtube.com/playlist?list=PL1234567890",
            ytDlpEngineOverride = fakeEngine
        )
        assertEquals(2, playlist.size)
        assertTrue(playlist.any { it.title.contains("Bohemian Rhapsody") })
    }

    @Test
    fun `YtDlpUpdater validates PyPI wheels version ordering and rejects native or traversal zip entries`() {
        assertTrue(YtDlpUpdater.compareVersions("2026.12.10", "2026.12.6") > 0)
        assertEquals(0, YtDlpUpdater.compareVersions("2026.12.06", "2026.12.6"))
        assertTrue(YtDlpUpdater.compareVersions("2026.11.1", "2026.12.6") < 0)

        val validSha = "a".repeat(64)
        val samplePyPi = """
            {
              "info": { "version": "2026.12.15" },
              "urls": [
                {
                  "packagetype": "sdist",
                  "filename": "yt_dlp-2026.12.15.tar.gz",
                  "url": "https://files.pythonhosted.org/packages/yt_dlp-2026.12.15.tar.gz",
                  "digests": { "sha256": "$validSha" },
                  "size": 123456
                },
                {
                  "packagetype": "bdist_wheel",
                  "filename": "yt_dlp-2026.12.15-py3-none-any.whl",
                  "url": "https://files.pythonhosted.org/packages/yt_dlp-2026.12.15-py3-none-any.whl",
                  "digests": { "sha256": "$validSha" },
                  "size": 3100000
                }
              ]
            }
        """.trimIndent()
        val parsed = YtDlpUpdater.parsePyPiWheelJson(samplePyPi, "yt-dlp")
        assertNotNull(parsed)
        assertEquals("2026.12.15", parsed!!.version)
        assertEquals(validSha, parsed.sha256)

        // Reject insecure http:// wheel URLs
        val insecurePyPi = samplePyPi.replace("https://files.pythonhosted.org", "http://files.pythonhosted.org")
        assertNull(YtDlpUpdater.parsePyPiWheelJson(insecurePyPi, "yt-dlp"))

        // Entry path allowlist checks
        assertTrue(YtDlpUpdater.isAllowedWheelEntryPath("yt_dlp/__init__.py"))
        assertTrue(YtDlpUpdater.isAllowedWheelEntryPath("yt_dlp_ejs/yt/solver/lib.min.js"))
        assertFalse(YtDlpUpdater.isAllowedWheelEntryPath("../evil.py"))
        assertFalse(YtDlpUpdater.isAllowedWheelEntryPath("yt_dlp/native.so"))
        assertFalse(YtDlpUpdater.isAllowedWheelEntryPath("yt_dlp/classes.dex"))
        assertFalse(YtDlpUpdater.isAllowedWheelEntryPath("yt_dlp/payload.jar"))

        // Valid pure-Python wheel extracts cleanly
        val tempRoot = java.nio.file.Files.createTempDirectory("ytdlp_updater_test").toFile()
        try {
            val goodWheel = File(tempRoot, "good.whl")
            ZipOutputStream(FileOutputStream(goodWheel)).use { zos ->
                zos.putNextEntry(ZipEntry("yt_dlp/version.py"))
                zos.write("__version__ = '2026.12.15'\n".toByteArray())
                zos.closeEntry()
            }
            val extractDir = File(tempRoot, "out_good")
            YtDlpUpdater.extractValidatedPurePythonWheel(goodWheel, extractDir)
            assertTrue(File(extractDir, "yt_dlp/version.py").exists())

            // Wheel containing a disguised ELF binary must throw SecurityException
            val badElfWheel = File(tempRoot, "bad_elf.whl")
            ZipOutputStream(FileOutputStream(badElfWheel)).use { zos ->
                zos.putNextEntry(ZipEntry("yt_dlp/evil.py"))
                zos.write(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x02))
                zos.closeEntry()
            }
            var threwElf = false
            try {
                YtDlpUpdater.extractValidatedPurePythonWheel(badElfWheel, File(tempRoot, "out_bad_elf"))
            } catch (_: SecurityException) {
                threwElf = true
            }
            assertTrue("Expected SecurityException for ELF payload inside wheel", threwElf)

            // Wheel containing .so binary must throw SecurityException
            val badSoWheel = File(tempRoot, "bad_so.whl")
            ZipOutputStream(FileOutputStream(badSoWheel)).use { zos ->
                zos.putNextEntry(ZipEntry("yt_dlp/libbad.so"))
                zos.write("not allowed".toByteArray())
                zos.closeEntry()
            }
            var threwSo = false
            try {
                YtDlpUpdater.extractValidatedPurePythonWheel(badSoWheel, File(tempRoot, "out_bad_so"))
            } catch (_: SecurityException) {
                threwSo = true
            }
            assertTrue("Expected SecurityException for .so binary inside wheel", threwSo)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `UnifiedTrackNormalizer extracts video IDs and rejects synthetic ISRCs`() {
        assertEquals("syFZfO_wfMQ", UnifiedTrackNormalizer.extractYouTubeVideoId("https://youtu.be/syFZfO_wfMQ?si=abc"))
        assertEquals("syFZfO_wfMQ", UnifiedTrackNormalizer.extractYouTubeVideoId("https://music.youtube.com/watch?v=syFZfO_wfMQ&feature=share"))
        assertEquals("syFZfO_wfMQ", UnifiedTrackNormalizer.extractYouTubeVideoId("yt_syFZfO_wfMQ"))
        assertTrue(UnifiedTrackNormalizer.isAuthenticIsrc("GBHMU1400142"))
        assertFalse(UnifiedTrackNormalizer.isAuthenticIsrc("USFLAC123456"))
        assertFalse(UnifiedTrackNormalizer.isAuthenticIsrc("JAM998877"))
    }

    @Test
    fun `YtDlpErrorKind distinguishes PO Token, JS challenge, and curly-apostrophe auth errors`() {
        assertEquals(
            YtDlpErrorKind.PO_TOKEN_REQUIRED,
            YtDlpErrorKind.fromCode("po_token_required", "GVS PO Token is missing for client")
        )
        assertEquals(
            YtDlpErrorKind.PO_TOKEN_REQUIRED,
            YtDlpErrorKind.fromCode("extraction_error", "HTTP Error 403: Forbidden; missing PO token")
        )
        assertEquals(
            YtDlpErrorKind.AUTH_REQUIRED,
            YtDlpErrorKind.fromCode("extraction_error", "Sign in to confirm you\u2019re not a bot")
        )
        assertEquals(
            YtDlpErrorKind.JS_CHALLENGE_FAILED,
            YtDlpErrorKind.fromCode("js_challenge_failed", "Signature solving failed: n challenge solver error")
        )
    }

    @Test
    fun `UnifiedExtractionCoordinator and SearchPlaybackCoordinator reject expired and preview URLs`() = runBlocking {
        val nowSec = 1_800_000_000L
        val expiredYtUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=140&expire=${nowSec - 60}"
        val almostExpiredUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=140&expire=${nowSec + 60}"
        val freshUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=140&expire=${nowSec + 3600}"
        val previewUrl = "https://cdns-preview-e.dzcdn.net/stream/c-1234567890.mp3"

        assertTrue(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isStreamUrlExpired(expiredYtUrl, nowSec))
        assertTrue(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isStreamUrlExpired(almostExpiredUrl, nowSec))
        assertFalse(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isStreamUrlExpired(freshUrl, nowSec))
        assertFalse(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isStreamUrlExpired("file:///tmp/song.m4a", nowSec))

        assertFalse(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(expiredYtUrl, nowSec))
        assertFalse(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(previewUrl, nowSec))
        assertTrue(com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(freshUrl, nowSec))

        val coordinator = com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator()
        val item = SearchResultItem(
            id = "ttl_test_1",
            title = "TTL Track",
            artist = "Artist",
            album = "Album",
            durationSeconds = 200,
            coverUrl = "",
            provider = "JioSaavn",
            streamUrl = ""
        )
        // Preview URL must never be stored by prewarmStreamUrl
        coordinator.prewarmStreamUrl(item, previewUrl)
        assertEquals(0, coordinator.cacheSize())

        // Stale TTL entry (> 20 min old) must be evicted instead of returned
        coordinator.putStreamCacheForTesting(
            item = item,
            url = "https://aac.saavncdn.com/track_320.mp4",
            cachedAtMs = System.currentTimeMillis() - (com.anuj.obsidian.ui.controller.SearchPlaybackCoordinator.REMOTE_STREAM_CACHE_TTL_MS + 60_000L)
        )
        assertEquals(1, coordinator.cacheSize())
        val resolved = coordinator.resolveStreamUrl(item.copy(isMetadataOnly = true))
        // Evicted expired entry (and metadata-only without provider returns null)
        assertNull(resolved)
        assertEquals(0, coordinator.cacheSize())
    }
}
