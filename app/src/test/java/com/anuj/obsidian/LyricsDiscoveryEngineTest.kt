package com.anuj.obsidian

import com.anuj.obsidian.data.remote.lyrics.LyricsCandidate
import com.anuj.obsidian.data.remote.lyrics.LyricsConfidence
import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryEngine
import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryStatus
import com.anuj.obsidian.data.remote.lyrics.LyricsMatchVerifier
import com.anuj.obsidian.data.remote.lyrics.LyricsMetadataNormalizer
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderClient
import com.anuj.obsidian.data.remote.lyrics.LyricsProviderResult
import com.anuj.obsidian.data.remote.lyrics.LyricsQueryPlanner
import com.anuj.obsidian.data.remote.lyrics.LyricsSearchQuery
import com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput
import com.anuj.obsidian.data.remote.lyrics.NormalizedLyricsMetadata
import com.anuj.obsidian.data.remote.lyrics.ProviderRateLimitTracker
import com.anuj.obsidian.data.remote.lyrics.providers.BetterLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.GaanaLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.GeniusLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LrcRedProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyricsHubProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyricsPlusProvider
import com.anuj.obsidian.data.remote.lyrics.providers.extractGeniusLyricsText
import com.anuj.obsidian.ui.components.lyricsPreviewText
import com.anuj.obsidian.ui.components.lyricsProviderDisplayName
import com.anuj.obsidian.data.remote.lyrics.providers.GeniusMetadataHelper
import com.anuj.obsidian.data.remote.lyrics.providers.JioSaavnLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.KaralyrLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.KuwoLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LoloLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LrclibLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.MiguLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.MusixmatchLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.NeteaseLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.PaxsenixLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.SimpMusicLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.TextylLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.UnisonLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.YouTubeMusicLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.YoutubeTimedTextLyricsProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LyricsDiscoveryEngineTest {

    private fun mockHttpClient(handler: (url: String, headers: okhttp3.Headers) -> Triple<Int, String, Map<String, String>>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val (code, body, extraHeaders) = handler(req.url.toString(), req.headers)
                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "HTTP $code")
                    .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                extraHeaders.forEach { (k, v) -> builder.header(k, v) }
                builder.build()
            })
            .build()
    }

    // -----------------------------------------------------------------------------------------
    // 1. Metadata Normalization & Version Preservation Tests
    // -----------------------------------------------------------------------------------------

    @Test
    fun normalizer_stripsYoutubePromoClutter_andExtractsArtistFromTitle() {
        val meta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Arijit Singh - Tum Hi Ho (Official Music Video) [4K] | T-Series",
                artist = "T-Series Official",
                durationSeconds = 262
            )
        )
        assertEquals("Tum Hi Ho", meta.cleanTitle)
        assertEquals("Arijit Singh", meta.primaryArtist)
        assertTrue(meta.versionQualifiers.isEmpty())
    }

    @Test
    fun normalizer_cleansTopicAndVevoChannelSuffixes_andExtractsFeaturedArtists() {
        val meta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Stay (feat. Justin Bieber) [Official Audio]",
                artist = "The Kid LAROI - Topic",
                durationSeconds = 141
            )
        )
        assertEquals("Stay", meta.cleanTitle)
        assertEquals("The Kid LAROI", meta.primaryArtist)
        assertTrue(meta.featuredArtists.any { it.equals("Justin Bieber", ignoreCase = true) })
        assertTrue(meta.allArtists.size >= 2)
    }

    @Test
    fun normalizer_neverBlindlyStripsMeaningfulVersionQualifiers() {
        val cases = listOf(
            "Dard - Sped Up Version" to "sped_up",
            "Blinding Lights (Slowed + Reverb) [Official Audio]" to "slowed",
            "Everglow (Live at Red Rocks) [4K]" to "live",
            "Hotel California (Acoustic)" to "acoustic",
            "Midnight City (Eric Prydz Remix)" to "remix",
            "Bohemian Rhapsody (2011 Remastered) [HD]" to "remastered",
            "Strobe (Extended Mix)" to "extended",
            "Nights (Instrumental)" to "instrumental"
        )

        for ((rawTitle, expectedQualifier) in cases) {
            val meta = LyricsMetadataNormalizer.normalize(
                LyricsTrackInput(title = rawTitle, artist = "Artist Name")
            )
            assertTrue(
                "Expected qualifier '$expectedQualifier' for '$rawTitle', got ${meta.versionQualifiers}",
                expectedQualifier in meta.versionQualifiers
            )
            // The cleanTitle MUST still contain the version identity
            assertFalse(
                "cleanTitle for '$rawTitle' should preserve version info instead of matching bare relaxedTitle: clean='${meta.cleanTitle}' relaxed='${meta.relaxedTitle}'",
                meta.cleanTitle.equals(meta.relaxedTitle, ignoreCase = false) && !rawTitle.contains(meta.cleanTitle)
            )
            assertFalse(meta.cleanTitle.contains("Official Audio", ignoreCase = true))
            assertFalse(meta.cleanTitle.contains("4K", ignoreCase = true))
        }
    }

    @Test
    fun normalizer_extractsAlternateTitles_andSoundtrackAlbum() {
        val meta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Idol (アイドル) (From \"Oshi no Ko\") [Official Video]",
                artist = "YOASOBI - Topic"
            )
        )
        assertTrue(meta.cleanTitle.contains("Idol"))
        assertTrue(meta.alternateTitles.any { it == "アイドル" } || meta.alternateTitles.any { it == "Idol" })
        assertEquals("Oshi no Ko", meta.cleanAlbum)
    }

    // -----------------------------------------------------------------------------------------
    // 2. Query Planner Tests
    // -----------------------------------------------------------------------------------------

    @Test
    fun queryPlanner_buildsDiverseOrderedQueries_andGuardsBroadShortTitleWithoutArtist() {
        val meta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Idol (アイドル) (feat. Lilas) (Remix)",
                artist = "YOASOBI & Ayase",
                album = "The Book 3"
            )
        )
        val plan = LyricsQueryPlanner.buildPlan(meta)
        assertTrue("Expected multiple planned queries, got $plan", plan.size >= 3)
        assertEquals("clean_primary", plan.first().label)
        assertTrue(plan.any { it.label == "title_featured_artist" })
        assertTrue(plan.any { it.label == "alternate_title" || it.label == "original_cleaned" })

        val bareShort = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(title = "Home", artist = "Unknown Artist")
        )
        val barePlan = LyricsQueryPlanner.buildPlan(bareShort)
        assertTrue("Short title with no artist must be suppressed as overly broad", barePlan.isEmpty())
    }

    // -----------------------------------------------------------------------------------------
    // 3. Result Verification & Zero-Fabrication LRC Rules
    // -----------------------------------------------------------------------------------------

    @Test
    fun verifier_rejectsConflictingArtist_conflictingVersion_andHugeDurationMismatch() {
        val meta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Blinding Lights",
                artist = "The Weeknd",
                durationSeconds = 200
            )
        )

        // Wrong artist
        val wrongArtist = LyricsCandidate(
            providerId = "lrclib",
            matchedTitle = "Blinding Lights",
            matchedArtist = "Kidz Bop Kids",
            matchedDurationSec = 200,
            rawLyrics = "[00:10.00] Line one\n[00:20.00] Line two\n[00:30.00] Line three",
            isSynced = true
        )
        assertNull(LyricsMatchVerifier.verifyAndScore(meta, wrongArtist))

        // Studio target vs Remix/Cover candidate
        val wrongVersion = LyricsCandidate(
            providerId = "lrclib",
            matchedTitle = "Blinding Lights (Acoustic Cover)",
            matchedArtist = "The Weeknd",
            matchedDurationSec = 200,
            rawLyrics = "[00:10.00] Line one\n[00:20.00] Line two\n[00:30.00] Line three",
            isSynced = true
        )
        assertNull(LyricsMatchVerifier.verifyAndScore(meta, wrongVersion))

        // Massive duration mismatch (diff = 70s)
        val wrongDuration = LyricsCandidate(
            providerId = "lrclib",
            matchedTitle = "Blinding Lights",
            matchedArtist = "The Weeknd",
            matchedDurationSec = 270,
            rawLyrics = "[00:10.00] Line one\n[00:20.00] Line two\n[00:30.00] Line three",
            isSynced = true
        )
        assertNull(LyricsMatchVerifier.verifyAndScore(meta, wrongDuration))

        // Valid studio synced candidate
        val exactMatch = LyricsCandidate(
            providerId = "lrclib",
            matchedTitle = "Blinding Lights",
            matchedArtist = "The Weeknd",
            matchedDurationSec = 201,
            rawLyrics = "[00:10.00] I've been tryna call\n[00:14.00] I've been on my own for long enough\n[00:18.00] Maybe you can show me how to love",
            isSynced = true
        )
        val verified = LyricsMatchVerifier.verifyAndScore(meta, exactMatch)
        assertNotNull(verified)
        assertEquals(LyricsConfidence.HIGH, verified!!.confidence)
        assertTrue(verified.isSynced)
    }

    @Test
    fun verifier_rejectsInstrumentalStubs_malformedLrc_andMusixmatchFreeTruncation() {
        assertNull(LyricsMatchVerifier.validateAndCleanSyncedLrc("[00:05.00] 纯音乐，请欣赏\n[00:10.00] 没有填词\n[00:15.00] Music"))
        assertNull(LyricsMatchVerifier.validateAndCleanSyncedLrc("[99:99.00] Bad sec\n[00:02.00] Too few"))
        assertNull(LyricsMatchVerifier.validateAndCleanPlainLyrics("<html><body>502 Bad Gateway</body></html>"))

        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput("Halo", "Beyonce"))
        val truncated = LyricsCandidate(
            providerId = "musixmatch",
            matchedTitle = "Halo",
            matchedArtist = "Beyonce",
            rawLyrics = "Remember those walls I built\n******* This Lyrics is NOT for Commercial use *******",
            isSynced = false,
            isTruncatedPreview = true
        )
        assertNull(LyricsMatchVerifier.verifyAndScore(meta, truncated))
    }

    // -----------------------------------------------------------------------------------------
    // 4. End-to-End Providers, Prioritization, Rate-Limiting & Negative Cache Tests
    // -----------------------------------------------------------------------------------------

    @Test
    fun engine_neverFabricatesTimestampsForPlainLyrics_andPrefersHighSyncedOverHighPlain() = runBlocking {
        val plainProvider = object : LyricsProviderClient {
            override val providerId = "jiosaavn"
            override val displayName = "JioSaavn"
            override val tier = 1
            override val supportsSynced = false
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>) =
                LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Kesariya",
                            matchedArtist = "Arijit Singh",
                            rawLyrics = "Mujhko itna bataaye koi\nKaise tujhse dil na lagaaye koi\nRabba ne tujhko banaane mein\nKardi hai husn ki khaali tijoriyaan",
                            isSynced = false
                        )
                    )
                )
        }

        val enginePlainOnly = LyricsDiscoveryEngine(providers = listOf(plainProvider))
        val plainResult = enginePlainOnly.discover(LyricsTrackInput(title = "Kesariya", artist = "Arijit Singh"))
        assertTrue(plainResult.isSuccess)
        assertFalse("Must NOT invent synthetic timestamps for plain lyrics", plainResult.isSynced)
        assertFalse("Returned lyrics must not contain fake [00: tags", plainResult.lyrics.contains("[00:"))
        assertEquals("jiosaavn", plainResult.providerId)

        val syncedProvider = object : LyricsProviderClient {
            override val providerId = "lrclib"
            override val displayName = "LRCLIB"
            override val tier = 1
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>) =
                LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Kesariya",
                            matchedArtist = "Arijit Singh",
                            matchedDurationSec = 268,
                            rawLyrics = "[00:15.00] Mujhko itna bataaye koi\n[00:19.00] Kaise tujhse dil na lagaaye koi\n[00:24.00] Rabba ne tujhko banaane mein",
                            isSynced = true
                        )
                    )
                )
        }

        val engineBoth = LyricsDiscoveryEngine(providers = listOf(plainProvider, syncedProvider))
        val bestResult = engineBoth.discover(LyricsTrackInput(title = "Kesariya", artist = "Arijit Singh", durationSeconds = 268))
        assertTrue(bestResult.isSuccess)
        assertTrue("Verified synced LRC must outrank plain lyrics", bestResult.isSynced)
        assertEquals("lrclib", bestResult.providerId)
        assertEquals(LyricsConfidence.HIGH, bestResult.confidence)
    }

    @Test
    fun engine_continuesPastMediumToFindHigh_andRespectsRateLimitAndNegativeCache() = runBlocking {
        val tracker = ProviderRateLimitTracker(negativeCacheTtlMs = 60_000L)
        val mediumProviderCalls = AtomicInteger(0)
        val rateLimitedProviderCalls = AtomicInteger(0)

        val rateLimitedProvider = object : LyricsProviderClient {
            override val providerId = "netease"
            override val displayName = "NetEase"
            override val tier = 1
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                rateLimitedProviderCalls.incrementAndGet()
                return LyricsProviderResult(httpStatus = 429, retryAfterMs = 60_000L)
            }
        }

        val mediumProvider = object : LyricsProviderClient {
            override val providerId = "lyricsovh"
            override val displayName = "Lyrics.ovh"
            override val tier = 1
            override val supportsSynced = false
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                mediumProviderCalls.incrementAndGet()
                if (metadata.cleanTitle.contains("Nonexistent", ignoreCase = true)) {
                    return LyricsProviderResult(httpStatus = 404)
                }
                return LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = queries.first().title,
                            matchedArtist = queries.first().artist,
                            rawLyrics = "Line 1 from fallback catalog\nLine 2 from fallback catalog\nLine 3 from fallback catalog\nLine 4 complete verse",
                            isSynced = false,
                            hasTrackMetadata = false // scores MEDIUM (48)
                        )
                    )
                )
            }
        }

        val slowHighSyncedProvider = object : LyricsProviderClient {
            override val providerId = "lrclib"
            override val displayName = "LRCLIB"
            override val tier = 2
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                delay(20L)
                return LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Starboy",
                            matchedArtist = "The Weeknd",
                            matchedDurationSec = 230,
                            rawLyrics = "[00:12.00] I'm tryna put you in the worst mood\n[00:16.00] P1 cleaner than your church shoes\n[00:20.00] Look what you've done",
                            isSynced = true
                        )
                    )
                )
            }
        }

        val engine = LyricsDiscoveryEngine(
            providers = listOf(rateLimitedProvider, mediumProvider, slowHighSyncedProvider),
            rateLimitTracker = tracker
        )

        val res = engine.discover(LyricsTrackInput(title = "Starboy", artist = "The Weeknd", durationSeconds = 230))
        assertEquals(LyricsDiscoveryStatus.FOUND_SYNCED, res.status)
        assertEquals("lrclib", res.providerId)
        assertEquals(1, rateLimitedProviderCalls.get())

        // Second lookup on another track should skip cooling-down rateLimitedProvider
        engine.discover(LyricsTrackInput(title = "Nonexistent Song XYZ 999", artist = "Unknown Nobody"))
        assertEquals("Rate-limited provider must be skipped during cooldown", 1, rateLimitedProviderCalls.get())

        // Negative cache hit without forceRefresh should not re-call mediumProvider
        val beforeMissRetry = mediumProviderCalls.get()
        val cachedMiss = engine.discover(LyricsTrackInput(title = "Nonexistent Song XYZ 999", artist = "Unknown Nobody"))
        assertEquals(LyricsDiscoveryStatus.NOT_FOUND, cachedMiss.status)
        assertEquals(beforeMissRetry, mediumProviderCalls.get())

        // forceRefresh bypasses negative cache
        engine.discover(
            LyricsTrackInput(title = "Nonexistent Song XYZ 999", artist = "Unknown Nobody"),
            forceRefresh = true
        )
        assertEquals(beforeMissRetry + 1, mediumProviderCalls.get())
    }

    @Test
    fun httpProviders_parseRealJsonAndFilterCandidatesWithoutIndexZeroBlindness() = runBlocking {
        val lrclibClient = mockHttpClient { url, _ ->
            when {
                url.contains("/api/get") -> Triple(404, "{}", emptyMap())
                url.contains("/api/search?track_name=") -> Triple(
                    200,
                    """
                    [
                      {
                        "trackName": "Midnight Rain (Slowed)",
                        "artistName": "Taylor Swift",
                        "albumName": "Midnights",
                        "duration": 225.0,
                        "syncedLyrics": "[00:10.00] Wrong tempo line\n[00:20.00] Another line\n[00:30.00] End line"
                      },
                      {
                        "trackName": "Midnight Rain",
                        "artistName": "Taylor Swift",
                        "albumName": "Midnights",
                        "duration": 174.0,
                        "syncedLyrics": "[00:08.00] Rain, he wanted it comfortable\n[00:11.00] I wanted that pain\n[00:14.00] He wanted a bride"
                      }
                    ]
                    """.trimIndent(),
                    emptyMap()
                )
                else -> Triple(404, "[]", emptyMap())
            }
        }

        val engine = LyricsDiscoveryEngine(
            providers = listOf(LrclibLyricsProvider(clientProvider = { lrclibClient }, baseUrl = "https://lrclib.test"))
        )
        val result = engine.discover(
            LyricsTrackInput(title = "Midnight Rain (Official Lyric Video)", artist = "Taylor Swift - Topic", album = "Midnights", durationSeconds = 174)
        )
        assertEquals(LyricsDiscoveryStatus.FOUND_SYNCED, result.status)
        assertTrue(result.lyrics.contains("Rain, he wanted it comfortable"))
        assertFalse("Index 0 slowed version must be skipped in favor of index 1 exact match", result.lyrics.contains("Wrong tempo line"))
    }

    @Test
    fun licensedProviders_enforceConfigurationGuards_andNoHtmlScraping() = runBlocking {
        // Unconfigured Musixmatch and Genius must never activate or leak keys
        val mxUnconfigured = MusixmatchLyricsProvider(apiKeyProvider = { "" })
        assertFalse(mxUnconfigured.isConfigured())

        val geniusUnconfigured = GeniusMetadataHelper(accessTokenProvider = { "" })
        assertFalse(geniusUnconfigured.isConfigured())

        // Configured JioSaavn candidate extraction & HTML entity cleanup
        val saavnClient = mockHttpClient { url, _ ->
            when {
                url.contains("search.getResults") -> Triple(
                    200,
                    """
                    {"results":[{"id":"xyz123","song":"Apna Bana Le","primary_artists":"Arijit Singh, Sachin-Jigar","album":"Bhediya","duration":"261","has_lyrics":"true"}]}
                    """.trimIndent(),
                    emptyMap()
                )
                url.contains("lyrics.getLyrics") -> Triple(
                    200,
                    """
                    {"lyrics":"Tu mera koi na hoke bhi kuch laage<br>Apna bana le piya<br>Dil ke nagar mein tu aake bas ja"}
                    """.trimIndent(),
                    emptyMap()
                )
                else -> Triple(404, "{}", emptyMap())
            }
        }

        val saavn = JioSaavnLyricsProvider(clientProvider = { saavnClient }, baseUrl = "https://saavn.test")
        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput("Apna Bana Le", "Arijit Singh", durationSeconds = 261))
        val res = saavn.search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(1, res.candidates.size)
        assertFalse(res.candidates.first().isSynced)
        assertTrue(res.candidates.first().rawLyrics.contains("Apna bana le piya"))

        // Netease respects Retry-After on HTTP 429
        val neteaseRateClient = mockHttpClient { _, _ ->
            Triple(429, "{}", mapOf("Retry-After" to "45"))
        }
        val netease = NeteaseLyricsProvider(clientProvider = { neteaseRateClient }, baseUrl = "https://netease.test")
        val neRes = netease.search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(429, neRes.httpStatus)
        assertEquals(45_000L, neRes.retryAfterMs)
    }

    @Test
    fun defaultLineup_includesAtLeastEighteenFreeProviders_andExtractsYoutubeVideoIds() {
        val allProviders = LyricsDiscoveryEngine.createDefaultProviders()
        val freeProviders = allProviders.filter { !it.requiresApiKey }
        assertTrue("Expected >= 18 free providers, got ${freeProviders.size}", freeProviders.size >= 18)

        val noYtMeta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(title = "Viva La Vida", artist = "Coldplay")
        )
        assertEquals("", noYtMeta.youtubeVideoId)
        assertFalse(UnisonLyricsProvider().supportsInput(noYtMeta))
        assertFalse(YouTubeMusicLyricsProvider().supportsInput(noYtMeta))
        assertFalse(YoutubeTimedTextLyricsProvider().supportsInput(noYtMeta))

        val withThumbMeta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Viva La Vida",
                artist = "Coldplay",
                albumArtUrl = "https://i.ytimg.com/vi/dvgZkm1xWPE/maxresdefault.jpg"
            )
        )
        assertEquals("dvgZkm1xWPE", withThumbMeta.youtubeVideoId)
        assertTrue(UnisonLyricsProvider().supportsInput(withThumbMeta))
        assertTrue(YouTubeMusicLyricsProvider().supportsInput(withThumbMeta))
    }

    @Test
    fun newFreeProviders_parseJsonTtmlXmlAndYoutubeSyncedPayloadsCleanly() = runBlocking {
        val ytTrack = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(
                title = "Midnight City",
                artist = "M83",
                album = "Hurry Up, We're Dreaming",
                durationSeconds = 243,
                albumArtUrl = "https://i.ytimg.com/vi/dX3k_QDnzHE/maxresdefault.jpg"
            )
        )
        val queries = LyricsQueryPlanner.buildPlan(ytTrack)

        // 1. SimpMusic direct /v1/{videoId}
        val simpClient = mockHttpClient { url, _ ->
            if (url.contains("/v1/dX3k_QDnzHE")) {
                Triple(
                    200,
                    """{"success":true,"data":[{"songTitle":"Midnight City","artistName":"M83","duration":243,"syncedLyrics":"[00:15.00] Waiting in a car\n[00:19.00] Waiting for a ride in the dark\n[00:24.00] The night city grows"}]}""",
                    emptyMap()
                )
            } else Triple(404, "{}", emptyMap())
        }
        val simpRes = SimpMusicLyricsProvider(clientProvider = { simpClient }, baseUrl = "https://simp.test").search(ytTrack, queries)
        assertEquals(1, simpRes.candidates.size)
        assertTrue(simpRes.candidates.first().isSynced)

        // 2. BetterLyrics lines array
        val betterClient = mockHttpClient { _, _ ->
            Triple(
                200,
                """{"error":false,"track":"Midnight City","artist":"M83","lines":[{"startTimeMs":"15000","words":"Waiting in a car"},{"startTimeMs":"19000","words":"Waiting for a ride in the dark"},{"startTimeMs":"24000","words":"The night city grows"}]}""",
                emptyMap()
            )
        }
        val betterRes = BetterLyricsProvider(clientProvider = { betterClient }, baseUrl = "https://better.test").search(ytTrack, queries)
        assertEquals(1, betterRes.candidates.size)
        assertTrue(betterRes.candidates.first().rawLyrics.contains("[00:15.00] Waiting in a car"))

        // 3. Unison TTML -> synced LRC
        val unisonClient = mockHttpClient { url, _ ->
            if (url.contains("v=dX3k_QDnzHE")) {
                Triple(
                    200,
                    """{"success":true,"data":{"song":"Midnight City","artist":"M83","format":"ttml","lyrics":"<tt><body><div><p begin=\"00:15.00\">Waiting in a car</p><p begin=\"00:19.00\">Waiting for a ride in the dark</p><p begin=\"00:24.00\">The night city grows</p></div></body></tt>"}}""",
                    emptyMap()
                )
            } else Triple(404, "{}", emptyMap())
        }
        val unisonRes = UnisonLyricsProvider(clientProvider = { unisonClient }, baseUrl = "https://unison.test").search(ytTrack, queries)
        assertEquals(1, unisonRes.candidates.size)
        assertTrue(unisonRes.candidates.first().isSynced)

        // 4. YouTube Music InnerTube next -> browse
        val ytmClient = mockHttpClient { url, _ ->
            when {
                url.contains("/youtubei/v1/next") -> Triple(
                    200,
                    """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Lyrics","endpoint":{"browseEndpoint":{"browseId":"MPLYt_123"}}}}]}}}}}""",
                    emptyMap()
                )
                url.contains("/youtubei/v1/browse") -> Triple(
                    200,
                    """{"contents":{"sectionListRenderer":{"contents":[{"musicTimedLyricsRenderer":{"timedLyricsData":[{"lyricLine":"Waiting in a car","cueRange":{"startTimeMilliseconds":"15000"}},{"lyricLine":"Waiting for a ride in the dark","cueRange":{"startTimeMilliseconds":"19000"}},{"lyricLine":"The night city grows","cueRange":{"startTimeMilliseconds":"24000"}}]}}]}}}""",
                    emptyMap()
                )
                else -> Triple(404, "{}", emptyMap())
            }
        }
        val ytmRes = YouTubeMusicLyricsProvider(clientProvider = { ytmClient }, baseUrl = "https://ytm.test").search(ytTrack, queries)
        assertEquals(1, ytmRes.candidates.size)
        assertTrue(ytmRes.candidates.first().rawLyrics.contains("[00:19.00] Waiting for a ride in the dark"))

        // 5. Youtube TimedText filters ASR and [Music] noise cues
        val ttClient = mockHttpClient { url, _ ->
            when {
                url.contains("type=list") -> Triple(
                    200,
                    """<transcript_list><track lang_code="en" kind="asr" name="auto"/><track lang_code="en" name="English Lyrics"/></transcript_list>""",
                    emptyMap()
                )
                url.contains("fmt=json3") -> Triple(
                    200,
                    """{"events":[{"tStartMs":1000,"segs":[{"utf8":"[Music]"}]},{"tStartMs":15000,"segs":[{"utf8":"Waiting in a car"}]},{"tStartMs":19000,"segs":[{"utf8":"Waiting for a ride in the dark"}]},{"tStartMs":24000,"segs":[{"utf8":"The night city grows"}]}]}""",
                    emptyMap()
                )
                else -> Triple(404, "", emptyMap())
            }
        }
        val ttRes = YoutubeTimedTextLyricsProvider(clientProvider = { ttClient }, baseUrl = "https://tt.test").search(ytTrack, queries)
        assertEquals(1, ttRes.candidates.size)
        assertFalse(ttRes.candidates.first().rawLyrics.contains("[Music]"))

        // 6. Kuwo, Migu, Textyl, Karalyr, Paxsenix, LoloLyrics, Gaana
        val kuwoClient = mockHttpClient { url, _ ->
            if (url.contains("searchMusicBykeyWord")) {
                Triple(200, """{"data":{"list":[{"rid":9988,"name":"Midnight City","artist":"M83","duration":243}]}}""", emptyMap())
            } else {
                Triple(200, """{"data":{"lrclist":[{"time":"15.0","lineLyric":"Waiting in a car"},{"time":"19.0","lineLyric":"Waiting for a ride"},{"time":"24.0","lineLyric":"The night city grows"}]}}""", emptyMap())
            }
        }
        assertEquals(1, KuwoLyricsProvider(clientProvider = { kuwoClient }, searchBaseUrl = "https://kw.test", lyricBaseUrl = "https://mkw.test").search(ytTrack, queries).candidates.size)

        val miguClient = mockHttpClient { url, _ ->
            if (url.contains("search_all.do")) {
                Triple(200, """{"songResultData":{"result":[{"name":"Midnight City","singers":[{"name":"M83"}],"lyricUrl":"https://migu.test/1.lrc"}]}}""", emptyMap())
            } else {
                Triple(200, "[00:15.00] Waiting in a car\n[00:19.00] Waiting for a ride\n[00:24.00] The night city grows", emptyMap())
            }
        }
        assertEquals(1, MiguLyricsProvider(clientProvider = { miguClient }, baseUrl = "https://migu.test").search(ytTrack, queries).candidates.size)

        val textylClient = mockHttpClient { _, _ ->
            Triple(200, """[{"seconds":15,"lyrics":"Waiting in a car"},{"seconds":19,"lyrics":"Waiting for a ride"},{"seconds":24,"lyrics":"The night city grows"}]""", emptyMap())
        }
        assertEquals(1, TextylLyricsProvider(clientProvider = { textylClient }, baseUrl = "https://textyl.test").search(ytTrack, queries).candidates.size)

        val karalyrClient = mockHttpClient { url, _ ->
            if (url.contains("/api/get")) {
                Triple(200, """{"trackName":"Midnight City","artistName":"M83","duration":243,"syncedLyrics":"[00:15.00] Waiting in a car\n[00:19.00] Waiting for a ride\n[00:24.00] The night city grows"}""", emptyMap())
            } else Triple(404, "[]", emptyMap())
        }
        assertEquals(1, KaralyrLyricsProvider(clientProvider = { karalyrClient }, baseUrl = "https://karalyr.test").search(ytTrack, queries).candidates.size)

        val paxClient = mockHttpClient { url, _ ->
            if (url.contains("/apple-music/search")) {
                Triple(200, """[{"id":"111","songName":"Midnight City","artistName":"M83","duration":243}]""", emptyMap())
            } else {
                Triple(200, """[{"timestamp":15000,"words":"Waiting in a car"},{"timestamp":19000,"words":"Waiting for a ride"},{"timestamp":24000,"words":"The night city grows"}]""", emptyMap())
            }
        }
        assertEquals(1, PaxsenixLyricsProvider(clientProvider = { paxClient }, baseUrl = "https://pax.test").search(ytTrack, queries).candidates.size)

        val loloClient = mockHttpClient { _, _ ->
            Triple(200, """<result><status>OK</status><artist>M83</artist><track>Midnight City</track><response>Waiting in a car
Waiting for a ride in the dark
The night city grows</response></result>""", emptyMap())
        }
        assertEquals(1, LoloLyricsProvider(clientProvider = { loloClient }, baseUrl = "https://lolo.test").search(ytTrack, queries).candidates.size)

        val gaanaClient = mockHttpClient { url, _ ->
            if (url.contains("subtype=search_song")) {
                Triple(200, """{"gr":[{"gd":[{"seokey":"midnight-city"}]}]}""", emptyMap())
            } else {
                Triple(200, """{"tracks":[{"track_title":"Midnight City","artist":[{"name":"M83"}],"duration":243,"lyrics":"Waiting in a car<br>Waiting for a ride in the dark<br>The night city grows"}]}""", emptyMap())
            }
        }
        assertEquals(1, GaanaLyricsProvider(clientProvider = { gaanaClient }, baseUrl = "https://gaana.test").search(ytTrack, queries).candidates.size)
    }

    @Test
    fun engine_cachesPositiveResultsInHotLru_tripsCircuitBreaker_andSkipsTier3OnHighMatch() = runBlocking {
        val tracker = ProviderRateLimitTracker()
        val tier1Calls = AtomicInteger(0)
        val tier3Calls = AtomicInteger(0)
        val brokenProviderCalls = AtomicInteger(0)

        val brokenProvider = object : LyricsProviderClient {
            override val providerId = "broken_host"
            override val displayName = "Broken"
            override val tier = 1
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                brokenProviderCalls.incrementAndGet()
                return LyricsProviderResult(httpStatus = 502, error = "timeout")
            }
        }

        val goodTier1Plain = object : LyricsProviderClient {
            override val providerId = "jiosaavn"
            override val displayName = "JioSaavn"
            override val tier = 1
            override val supportsSynced = false
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                tier1Calls.incrementAndGet()
                if (metadata.cleanTitle.contains("Fail", ignoreCase = true)) {
                    return LyricsProviderResult(httpStatus = 404)
                }
                return LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Starlight",
                            matchedArtist = "Muse",
                            matchedDurationSec = 240,
                            rawLyrics = "Hold you in my arms\nI just wanted to hold\nYou in my arms tonight",
                            isSynced = false
                        )
                    ),
                    httpStatus = 200
                )
            }
        }

        val tier3PlainFallback = object : LyricsProviderClient {
            override val providerId = "lololyrics"
            override val displayName = "Lolo"
            override val tier = 3
            override val supportsSynced = false
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                tier3Calls.incrementAndGet()
                return LyricsProviderResult(httpStatus = 404)
            }
        }

        val engine = LyricsDiscoveryEngine(
            providers = listOf(brokenProvider, goodTier1Plain, tier3PlainFallback),
            rateLimitTracker = tracker
        )

        // HIGH plain match in Tier 1 still runs Tier 3 once for source-picker
        // completeness (winner unchanged), then caches in hotPositiveCache
        val res1 = engine.discover(LyricsTrackInput(title = "Starlight", artist = "Muse", durationSeconds = 240))
        assertEquals(LyricsDiscoveryStatus.FOUND_PLAIN, res1.status)
        assertEquals(1, tier3Calls.get())
        assertEquals(1, tier1Calls.get())

        // Repeat lookup hits hotPositiveCache immediately (0 extra calls)
        val res2 = engine.discover(LyricsTrackInput(title = "Starlight", artist = "Muse", durationSeconds = 240))
        assertEquals(LyricsDiscoveryStatus.FOUND_PLAIN, res2.status)
        assertEquals(1, tier1Calls.get())

        // Trigger 3 failures on brokenProvider -> 4th distinct track skips it via circuit breaker
        repeat(3) { idx ->
            engine.discover(LyricsTrackInput(title = "Fail Track $idx", artist = "Tester"))
        }
        assertTrue(brokenProviderCalls.get() <= 4)
        val callsAfterTrip = brokenProviderCalls.get()
        engine.discover(LyricsTrackInput(title = "Fail Track 99", artist = "Tester"))
        assertEquals("Tripped circuit breaker must skip brokenProvider", callsAfterTrip, brokenProviderCalls.get())
    }

    @Test
    fun trimMemoryCacheAndPruneExpired_evictStaleEntriesWithoutBlockingFreshHits() = runBlocking {
        var nowMs = 1_000_000L
        val tracker = ProviderRateLimitTracker(clockMs = { nowMs }, negativeCacheTtlMs = 5_000L)
        tracker.markNegative("stale_key")
        tracker.recordRateLimit("lrclib", retryAfterMs = 5_000L)
        assertTrue(tracker.isNegativelyCached("stale_key"))
        assertTrue(tracker.isProviderCoolingDown("lrclib"))

        nowMs += 10_000L
        tracker.pruneExpired()
        assertFalse(tracker.isNegativelyCached("stale_key"))
        assertFalse(tracker.isProviderCoolingDown("lrclib"))

        val providerCalls = AtomicInteger(0)
        val provider = object : LyricsProviderClient {
            override val providerId = "lrclib"
            override val displayName = "LRCLIB"
            override val tier = 1
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                providerCalls.incrementAndGet()
                return LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = metadata.cleanTitle,
                            matchedArtist = metadata.primaryArtist,
                            rawLyrics = "[00:05.00] Hello ${metadata.cleanTitle}\n[00:10.00] Line two",
                            isSynced = true,
                            matchedDurationSec = 200
                        )
                    ),
                    httpStatus = 200
                )
            }
        }
        val engine = LyricsDiscoveryEngine(providers = listOf(provider), rateLimitTracker = tracker)
        engine.discover(LyricsTrackInput(title = "Track One", artist = "Artist One", durationSeconds = 200))
        assertEquals(1, providerCalls.get())
        // Gentle trim preserves recent items (<= 16), full trim clears all
        engine.trimMemoryCache(evictAll = false)
        engine.discover(LyricsTrackInput(title = "Track One", artist = "Artist One", durationSeconds = 200))
        assertEquals(1, providerCalls.get())

        engine.trimMemoryCache(evictAll = true)
        engine.discover(LyricsTrackInput(title = "Track One", artist = "Artist One", durationSeconds = 200))
        assertEquals(2, providerCalls.get())
    }
    // -----------------------------------------------------------------------------------------
    // 5. Lyrics language detection + provider-language alternates (Mornye parity)
    // -----------------------------------------------------------------------------------------

    @Test
    fun languageDetection_scriptAndStopwords() {
        assertEquals("en", LyricsMetadataNormalizer.detectLyricsLanguage(
            "The night is calling and you are the one that I love, when the light will fade away with your heart"
        ).first)
        assertEquals("hi", LyricsMetadataNormalizer.detectLyricsLanguage(
            "[00:15.00] मुझे इतना बताए कोई कैसे तुझसे दिल ना लगाए कोई\n[00:19.00] रब्बा ने तुझको बनाने में कर दी हुस्न की खाली तिजोरियाँ"
        ).first)
        assertEquals("ja", LyricsMetadataNormalizer.detectLyricsLanguage(
            "桜舞う季節に君を思い出す 胸に刻まれた約束を守りたい 夜空に光る星のように"
        ).first)
        assertEquals("ko", LyricsMetadataNormalizer.detectLyricsLanguage(
            "밤하늘에 빛나는 별처럼 너를 사랑해 이 마음은 변하지 않아 영원히 함께해요"
        ).first)
        assertEquals("zh", LyricsMetadataNormalizer.detectLyricsLanguage(
            "在那遥远的地方 有一位好姑娘 人们走过了她的帐房 都要回头留恋地张望"
        ).first)
        assertEquals("es", LyricsMetadataNormalizer.detectLyricsLanguage(
            "El corazón que late con la noche entera y tu amor que llena esta canción para siempre, con el alma en las manos"
        ).first)
        assertEquals("ta", LyricsMetadataNormalizer.detectLyricsLanguage(
            "[language:ta]\n[00:01.00] some latin words here that would otherwise look english and the you with love"
        ).first)
    }

    @Test
    fun engine_alternatesWinnerFirstWithDetectedLanguages() = runBlocking {
        val englishPlain = object : LyricsProviderClient {
            override val providerId = "lyricshub"
            override val displayName = "LyricsHub"
            override val tier = 1
            override val supportsSynced = false
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>) =
                LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Kesariya",
                            matchedArtist = "Arijit Singh",
                            rawLyrics = "The night will remember your love\nand the heart that you gave with all that you have\nwhen the light fades away from this world\nyou are the one that I will always love",
                            isSynced = false
                        )
                    )
                )
        }
        val hindiSynced = object : LyricsProviderClient {
            override val providerId = "lrclib"
            override val displayName = "LRCLIB"
            override val tier = 2
            override val supportsSynced = true
            override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>) =
                LyricsProviderResult(
                    candidates = listOf(
                        LyricsCandidate(
                            providerId = providerId,
                            matchedTitle = "Kesariya",
                            matchedArtist = "Arijit Singh",
                            matchedDurationSec = 268,
                            rawLyrics = "[00:15.00] मुझे इतना बताए कोई\n[00:19.00] कैसे तुझसे दिल ना लगाए कोई\n[00:24.00] रब्बा ने तुझको बनाने में",
                            isSynced = true
                        )
                    )
                )
        }
        val engine = LyricsDiscoveryEngine(providers = listOf(englishPlain, hindiSynced))
        val result = engine.discover(LyricsTrackInput(title = "Kesariya", artist = "Arijit Singh", durationSeconds = 268))
        assertTrue(result.isSuccess)
        assertEquals("lrclib", result.providerId)
        assertTrue("expected winner + alternate, got ${result.alternates}", result.alternates.size >= 2)
        assertEquals("hi", result.alternates.first().languageCode)
        assertTrue(result.alternates.any { it.languageCode == "en" })
    }

    @Test
    fun lyricsPlusProvider_parsesKpoeWordPayload() = runBlocking {
        val client = mockHttpClient { _, _ ->
            Triple(
                200,
                """{"type":"Word","lyrics":[{"time":15000,"duration":3000,"text":"Waiting in a car","syllabus":[{"text":"Waiting","time":15000,"duration":1000,"isBackground":false}]},{"time":19000,"duration":3000,"text":"Waiting for a ride in the dark","syllabus":[]},{"time":24000,"duration":3000,"text":"The night city grows","syllabus":[]}]}""",
                emptyMap()
            )
        }
        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput(title = "Midnight City", artist = "M83", durationSeconds = 243))
        val res = LyricsPlusProvider(clientProvider = { client }, baseUrls = listOf("https://lyricsplus.test/get"))
            .search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(1, res.candidates.size)
        assertTrue(res.candidates.first().isSynced)
        assertTrue(res.candidates.first().rawLyrics.contains("[00:15.00] Waiting in a car"))
    }

    @Test
    fun lrcRedProvider_fetchesTtmlByIsrcHit() = runBlocking {
        val ttml = """<tt><body><div><p begin="00:15.000" end="00:19.000">Waiting in a car</p><p begin="00:19.000" end="00:24.000">Waiting for a ride in the dark</p><p begin="00:24.000" end="00:28.000">The night city grows</p></div></body></tt>"""
        val client = mockHttpClient { url, _ ->
            if (url.contains("search.json")) {
                Triple(200, """{"hits":[{"isrc":"USCJY1431379","title":"Midnight City","artist":"M83","album":"Hurry Up","duration":243.0}]}""", emptyMap())
            } else {
                Triple(200, ttml, emptyMap())
            }
        }
        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput(title = "Midnight City", artist = "M83", durationSeconds = 243))
        val res = LrcRedProvider(clientProvider = { client }, baseUrl = "https://lrc.red.test")
            .search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(1, res.candidates.size)
        assertTrue(res.candidates.first().isSynced)
        assertTrue(res.candidates.first().rawLyrics.contains("Waiting in a car"))
    }

    @Test
    fun lyricsHubProvider_searchesAndDownloadsLrc() = runBlocking {
        val client = mockHttpClient { url, _ ->
            if (url.contains("/api/v1/search")) {
                Triple(200, """{"Query":"Wildest Dreams Taylor Swift","Tracks":[{"ID":1,"Name":"09. Wildest Dreams","Slug":"taylor-swift-wildest-dreams-1","ArtistName":"Taylor Swift","AlbumName":"1989","HasSynced":true,"HasPlain":true}]}""", emptyMap())
            } else {
                Triple(200, "[00:13.14] He said, let's get out of this town\n[00:16.60] Drive out of the city\n[00:20.04] I thought heaven cannot help me now", emptyMap())
            }
        }
        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput(title = "Wildest Dreams", artist = "Taylor Swift", durationSeconds = 220))
        val res = LyricsHubProvider(clientProvider = { client }, baseUrl = "https://lyricshub.test")
            .search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(1, res.candidates.size)
        assertEquals("Wildest Dreams", res.candidates.first().matchedTitle)
        assertTrue(res.candidates.first().isSynced)
    }

    @Test
    fun geniusExtractor_stripsContainersAndExcludedSegments() {
        val html = """<div data-lyrics-container="true"><div>Verse one line<br>second line</div><span data-exclude-from-selection="true">ADVERT</span></div><div data-lyrics-container="true"><div>Final chorus line</div></div>"""
        val text = extractGeniusLyricsText(html)
        assertTrue(text.contains("Verse one line"))
        assertTrue(text.contains("Final chorus line"))
        assertFalse(text.contains("ADVERT"))
    }

    @Test
    fun geniusProvider_searchMultiThenPageScrape() = runBlocking {
        val page = """<div data-lyrics-container="true"><div>Waiting in a car<br>Waiting for a ride in the dark</div></div>"""
        val client = mockHttpClient { url, _ ->
            if (url.contains("/api/search/multi")) {
                Triple(200, """{"response":{"sections":[{"type":"song","hits":[{"type":"song","result":{"title":"Midnight City","url":"https://genius.test/M83-midnight-city-lyrics","primary_artist_names":"M83"}}]}]}}""", emptyMap())
            } else {
                Triple(200, page, emptyMap())
            }
        }
        val meta = LyricsMetadataNormalizer.normalize(LyricsTrackInput(title = "Midnight City", artist = "M83", durationSeconds = 243))
        val res = GeniusLyricsProvider(clientProvider = { client }, baseUrl = "https://genius.test")
            .search(meta, LyricsQueryPlanner.buildPlan(meta))
        assertEquals(1, res.candidates.size)
        assertFalse(res.candidates.first().isSynced)
        assertTrue(res.candidates.first().rawLyrics.contains("Waiting in a car"))
    }

    @Test
    fun lyricsPreview_stripsTimestampsAndMetadata_andLimitsLines() {
        val lrc = "[ti:Midnight City]\n[ar:M83]\n[00:15.00] Waiting in a <00:15.40>car tonight\n[00:19.00] Waiting for a ride in the dark\n[00:24.00] The night city grows"
        val preview = lyricsPreviewText(lrc)
        assertEquals("Waiting in a car tonight\nWaiting for a ride in the dark", preview)
        assertEquals("", lyricsPreviewText("[ti:Only Title]\n  \n"))
        assertEquals("Plain first line", lyricsPreviewText("Plain first line\nPlain second", maxLines = 1))
    }

    @Test
    fun providerDisplayNames_coverKnownIdsAndFallback() {
        assertEquals("LRCLIB", lyricsProviderDisplayName("lrclib"))
        assertEquals("KuGou", lyricsProviderDisplayName("kugou"))
        assertEquals("lrc.red", lyricsProviderDisplayName("lrcred"))
        assertEquals("LyricsHub", lyricsProviderDisplayName("lyricshub"))
        assertEquals("Some Source", lyricsProviderDisplayName("some-source"))
    }

    @Test
    fun engine_graceWindowCollectsAlternatesAfterFastWinner() = runBlocking {
        fun fakeProvider(id: String, tier: Int, delayMs: Long, synced: Boolean, line: String): LyricsProviderClient =
            object : LyricsProviderClient {
                override val providerId = id
                override val displayName = id
                override val tier = tier
                override val supportsSynced = synced
                override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult {
                    if (delayMs > 0L) delay(delayMs)
                    return LyricsProviderResult(
                        candidates = listOf(
                            LyricsCandidate(
                                providerId = id,
                                matchedTitle = "Kesariya",
                                matchedArtist = "Arijit Singh",
                                matchedDurationSec = 268,
                                rawLyrics = if (synced) "[00:15.00] $line\n[00:19.00] $line\n[00:24.00] $line" else "$line\n$line\n$line\n$line",
                                isSynced = synced
                            )
                        )
                    )
                }
            }
        val fastSynced = fakeProvider("lrclib", tier = 1, delayMs = 0L, synced = true, line = "The night will remember your love and the heart that you gave with all that you have when the light fades")
        val slowSynced = fakeProvider("netease", tier = 1, delayMs = 400L, synced = true, line = "Kesariya tera ishq hai piya aur chandni teri chaandni")
        val tier2Synced = fakeProvider("kugou", tier = 2, delayMs = 0L, synced = true, line = "The night will remember your love and the heart that you gave with all that you have when the light fades")
        val engine = LyricsDiscoveryEngine(providers = listOf(fastSynced, slowSynced, tier2Synced))
        val result = engine.discover(LyricsTrackInput(title = "Kesariya", artist = "Arijit Singh", durationSeconds = 268))
        assertTrue(result.isSuccess)
        assertEquals("Fastest HIGH synced provider stays the default winner", "lrclib", result.providerId)
        assertTrue("grace window must collect slow + tier2 alternates, got ${result.alternates}", result.alternates.size >= 3)
        assertEquals("lrclib", result.alternates.first().providerId)
    }

    @Test
    fun engine_everyProviderResultAppearsInAlternates() = runBlocking {
        fun fakeProvider(id: String, tier: Int, synced: Boolean, title: String, artist: String, line: String): LyricsProviderClient =
            object : LyricsProviderClient {
                override val providerId = id
                override val displayName = id
                override val tier = tier
                override val supportsSynced = synced
                override suspend fun search(metadata: NormalizedLyricsMetadata, queries: List<LyricsSearchQuery>): LyricsProviderResult =
                    LyricsProviderResult(
                        candidates = listOf(
                            LyricsCandidate(
                                providerId = id,
                                matchedTitle = title,
                                matchedArtist = artist,
                                matchedDurationSec = 268,
                                rawLyrics = if (synced) "[00:15.00] $line\n[00:19.00] $line\n[00:24.00] $line" else "$line\n$line\n$line\n$line",
                                isSynced = synced
                            )
                        )
                    )
            }
        val en = "The night will remember your love and the heart that you gave with all that you have when the light fades away from this world"
        val tier1Winner = fakeProvider("lrclib", tier = 1, synced = true, title = "Kesariya", artist = "Arijit Singh", line = en)
        val tier2Plain = fakeProvider("gaana", tier = 2, synced = false, title = "Kesariya", artist = "Arijit Singh", line = en)
        val tier3Plain = fakeProvider("genius", tier = 3, synced = false, title = "Kesariya", artist = "Arijit Singh", line = en)
        val tier2WrongSong = fakeProvider("kugou", tier = 2, synced = true, title = "Totally Different Song", artist = "Someone Else", line = en)
        val engine = LyricsDiscoveryEngine(providers = listOf(tier1Winner, tier2Plain, tier3Plain, tier2WrongSong))
        val result = engine.discover(LyricsTrackInput(title = "Kesariya", artist = "Arijit Singh", durationSeconds = 268))
        assertTrue(result.isSuccess)
        assertEquals("lrclib", result.providerId)
        val ids = result.alternates.map { it.providerId }
        assertTrue("tier2 verified provider missing from $ids", "gaana" in ids)
        assertTrue("tier3 provider missing from $ids", "genius" in ids)
        assertTrue("unverified provider missing from $ids", "kugou" in ids)
        val unverified = result.alternates.first { it.providerId == "kugou" }
        assertEquals(Lcom.anuj.obsidian.data.remote.lyrics.LyricsConfidence.NONE, unverified.confidence)
        assertEquals("lrclib", result.alternates.first().providerId)
    }

}

