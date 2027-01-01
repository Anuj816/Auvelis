package com.anuj.obsidian.data.remote

import android.util.Log
import android.util.Xml
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer
import com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Modular live charts, trending feeds, Stay Indie discovery, and search suggestion engine
 * extracted from MusicApiService.
 *
 * Online-lag protections:
 * - Per-endpoint TTL caching (15 min fresh, 60 min stale-while-revalidate window) so RSS feeds,
 *   discovery lists, and chart endpoints are never re-fetched redundantly across Home sections.
 * - In-flight request deduplication so concurrent callers for the same endpoint share one HTTP call.
 * - Bounded concurrency [Semaphore] capping simultaneous network requests so connecting to Wi-Fi/5G
 *   never triggers a 50+ socket stampede that starves Compose UI rendering or audio playback.
 */
internal object MusicApiChartsModule {
    private const val TAG = "ObsidianChartsApi"
    private const val ENDPOINT_FRESH_TTL_MS = 15 * 60 * 1000L
    private const val SUGGESTIONS_TTL_MS = 3 * 60 * 1000L
    private const val MAX_SUGGESTION_CACHE_ENTRIES = 32

    // Public official YouTube Music Top Charts playlists (Atom feed primary, yt-dlp flat-playlist fallback)
    internal const val YT_TOP_SONGS_GLOBAL_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i"
    internal const val YT_TOP_SONGS_INDIA_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn40WjZ6utkIuj2rNg-7iGsq"
    internal const val YT_TOP_MUSIC_VIDEOS_VIRAL_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM"

    private const val YOUTUBE_ATOM_NAMESPACE = "http://www.w3.org/2005/Atom"
    private const val YOUTUBE_VIDEO_NAMESPACE = "http://www.youtube.com/xml/schemas/2015"
    private const val YOUTUBE_MEDIA_NAMESPACE = "http://search.yahoo.com/mrss/"
    private val YOUTUBE_PLAYLIST_QUERY_ID_REGEX = Regex("""[?&](?:list|playlist_id)=([A-Za-z0-9_-]+)""")
    private val YOUTUBE_PLAYLIST_ID_REGEX = Regex("""^[A-Za-z0-9_-]{10,}$""")

    @VisibleForTesting
    @Volatile
    internal var ytDlpEngineOverrideForTesting: com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine? = null

    /** Test seam for the Atom feed HTTP layer (primary path); null uses the real OkHttp client. */
    @VisibleForTesting
    @Volatile
    internal var youtubeAtomFeedOverrideForTesting:
        (suspend (playlistId: String, limit: Int, forceRefresh: Boolean) -> YouTubeAtomFeedResult)? = null

    internal data class YouTubeAtomFeedResult(
        val tracks: List<YtDlpTrackInfo>,
        val fromHttpCache: Boolean,
        val httpCode: Int
    )

    /** Last fetch outcome per playlist, exposed for regression tests and diagnostics only. */
    internal data class YouTubeChartFetchInfo(
        val chartId: String,
        val playlistId: String,
        val fetchedAtMs: Long,
        val fromHttpCache: Boolean,
        val atomEntryCount: Int,
        val fallbackUsed: Boolean,
        val validEntryCount: Int,
        val listChanged: Boolean
    )

    private val lastYouTubePlaylistVideoIds = ConcurrentHashMap<String, List<String>>()
    private val lastYouTubeChartFetchInfo = ConcurrentHashMap<String, YouTubeChartFetchInfo>()

    @VisibleForTesting
    internal fun lastYouTubeChartInfoForTesting(playlistId: String): YouTubeChartFetchInfo? =
        lastYouTubeChartFetchInfo[playlistId]

    private val discoveryRefreshCycle = AtomicInteger(0)

    private data class TimedTrackCache(
        val items: List<SearchResultItem>,
        val fetchedAtMs: Long
    )

    private data class TimedSuggestionCache(
        val items: List<String>,
        val fetchedAtMs: Long
    )

    private val trackEndpointCache = ConcurrentHashMap<String, TimedTrackCache>()
    private val inFlightTrackEndpoints = ConcurrentHashMap<String, CompletableDeferred<List<SearchResultItem>>>()

    private val suggestionCacheLock = Any()
    private val suggestionCache = object : LinkedHashMap<String, TimedSuggestionCache>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedSuggestionCache>?): Boolean {
            return size > MAX_SUGGESTION_CACHE_ENTRIES
        }
    }
    private val inFlightSuggestions = ConcurrentHashMap<String, CompletableDeferred<List<String>>>()

    // Bounded concurrency for chart/discovery upstream requests & RSS-to-stream enrichments
    private val lowTierSemaphore = Semaphore(permits = 2)
    private val normalTierSemaphore = Semaphore(permits = 3)
    private val rssEnrichSemaphore = Semaphore(permits = 2)

    private fun activeConcurrencySemaphore(): Semaphore {
        val tier = DevicePerformanceManager.getDeviceTier(null)
        return if (tier <= DevicePerformanceTier.LOW || DevicePerformanceManager.runtimeThrottleLevel > 0) {
            lowTierSemaphore
        } else {
            normalTierSemaphore
        }
    }

    private val apiClient: OkHttpClient
        get() = MusicApiService.apiClient

    fun trimMemoryCache() {
        trackEndpointCache.clear()
        synchronized(suggestionCacheLock) {
            suggestionCache.clear()
        }
    }

    @VisibleForTesting
    internal fun clearCacheForTesting() {
        trimMemoryCache()
        inFlightTrackEndpoints.clear()
        inFlightSuggestions.clear()
        lastYouTubePlaylistVideoIds.clear()
        lastYouTubeChartFetchInfo.clear()
    }

    private fun chartCacheControl(forceRefresh: Boolean): CacheControl =
        if (forceRefresh) {
            CacheControl.FORCE_NETWORK
        } else {
            // Align the OkHttp cache lifetime with ENDPOINT_FRESH_TTL_MS so an expired chart is
            // actually re-contacted upstream instead of being served from the HTTP cache.
            CacheControl.Builder().maxAge(15, TimeUnit.MINUTES).build()
        }

    private fun currentDailyCycleSeed(incrementCycle: Boolean = false): Int {
        val epochDay = (System.currentTimeMillis() / 86_400_000L).toInt()
        val extra = if (incrementCycle) discoveryRefreshCycle.incrementAndGet() else discoveryRefreshCycle.get()
        return epochDay + extra
    }

    /**
     * Peek stale-or-fresh cached endpoint tracks synchronously (0 network cost) for stale-while-revalidate.
     */
    fun peekCachedEndpoint(cacheKey: String): List<SearchResultItem>? =
        trackEndpointCache[cacheKey]?.items

    private suspend fun getOrFetchTrackEndpoint(
        cacheKey: String,
        forceRefresh: Boolean,
        ttlMs: Long = ENDPOINT_FRESH_TTL_MS,
        loader: suspend () -> List<SearchResultItem>
    ): List<SearchResultItem> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            trackEndpointCache[cacheKey]?.let { cached ->
                if (cached.items.isNotEmpty() && (now - cached.fetchedAtMs) < ttlMs) {
                    return cached.items
                }
            }
        }

        // In-flight single-flight deduplication
        inFlightTrackEndpoints[cacheKey]?.let { existing ->
            return awaitInFlightEndpoint(existing, cacheKey)
        }

        val deferred = CompletableDeferred<List<SearchResultItem>>()
        val prior = inFlightTrackEndpoints.putIfAbsent(cacheKey, deferred)
        if (prior != null) {
            return awaitInFlightEndpoint(prior, cacheKey)
        }

        return try {
            val fresh = activeConcurrencySemaphore().withPermit {
                loader()
            }
            val result = if (fresh.isNotEmpty()) {
                trackEndpointCache[cacheKey] = TimedTrackCache(fresh, System.currentTimeMillis())
                fresh
            } else {
                // Keep the last good payload (and its timestamp) cached; report the failure so
                // callers never advance their last-successful-refresh timestamp.
                emptyList()
            }
            deferred.complete(result)
            result
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightTrackEndpoints.remove(cacheKey, deferred)
        }
    }

    /**
     * Waits on another caller's in-flight fetch. If that owner fails or is cancelled, this caller
     * keeps the last good cached payload instead of inheriting the owner's exception/cancellation.
     */
    private suspend fun awaitInFlightEndpoint(
        deferred: CompletableDeferred<List<SearchResultItem>>,
        cacheKey: String
    ): List<SearchResultItem> = try {
        deferred.await()
    } catch (ce: CancellationException) {
        currentCoroutineContext().ensureActive()
        trackEndpointCache[cacheKey]?.items.orEmpty()
    } catch (t: Throwable) {
        if (t is VirtualMachineError || t is LinkageError) throw t
        trackEndpointCache[cacheKey]?.items.orEmpty()
    }

    @VisibleForTesting
    internal suspend fun getOrFetchTrackEndpointForTesting(
        cacheKey: String,
        forceRefresh: Boolean,
        ttlMs: Long = ENDPOINT_FRESH_TTL_MS,
        loader: suspend () -> List<SearchResultItem>
    ): List<SearchResultItem> = getOrFetchTrackEndpoint(cacheKey, forceRefresh, ttlMs, loader)

    @VisibleForTesting
    internal fun chartCacheControlForTesting(forceRefresh: Boolean): CacheControl =
        chartCacheControl(forceRefresh)

    internal fun extractYouTubePlaylistId(playlistUrl: String): String? {
        val raw = playlistUrl.trim()
        if (raw.isBlank()) return null
        YOUTUBE_PLAYLIST_QUERY_ID_REGEX.find(raw)?.let { return it.groupValues[1] }
        return raw.takeIf { YOUTUBE_PLAYLIST_ID_REGEX.matches(it) }
    }

    @VisibleForTesting
    internal fun parseYouTubePlaylistAtomFeed(xml: String, limit: Int): List<YtDlpTrackInfo> {
        if (xml.isBlank() || limit <= 0) return emptyList()
        val safeLimit = limit.coerceAtMost(50)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(xml))
        val tracks = ArrayList<YtDlpTrackInfo>(safeLimit)
        var inEntry = false
        var inAuthor = false
        var videoId = ""
        var title = ""
        var channel = ""
        var published = ""
        var thumbnailUrl = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT && tracks.size < safeLimit) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name
                    val namespace = parser.namespace
                    val isAtom = namespace == YOUTUBE_ATOM_NAMESPACE || namespace.isNullOrBlank()
                    when {
                        name == "entry" && isAtom -> {
                            inEntry = true
                            inAuthor = false
                            videoId = ""
                            title = ""
                            channel = ""
                            published = ""
                            thumbnailUrl = ""
                        }
                        inEntry && name == "author" && isAtom -> inAuthor = true
                        inEntry && name == "videoId" && namespace == YOUTUBE_VIDEO_NAMESPACE ->
                            if (videoId.isBlank()) videoId = parser.nextText().trim()
                        inEntry && name == "title" && namespace == YOUTUBE_ATOM_NAMESPACE ->
                            if (title.isBlank()) title = parser.nextText().trim()
                        inEntry && name == "name" && namespace == YOUTUBE_ATOM_NAMESPACE && inAuthor ->
                            if (channel.isBlank()) channel = parser.nextText().trim()
                        inEntry && name == "published" && namespace == YOUTUBE_ATOM_NAMESPACE ->
                            published = parser.nextText().trim()
                        inEntry && name == "thumbnail" && namespace == YOUTUBE_MEDIA_NAMESPACE ->
                            if (thumbnailUrl.isBlank()) {
                                thumbnailUrl = parser.getAttributeValue(null, "url")?.trim().orEmpty()
                            }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name
                    val namespace = parser.namespace
                    val isAtom = namespace == YOUTUBE_ATOM_NAMESPACE || namespace.isNullOrBlank()
                    if (inEntry && name == "author" && isAtom) {
                        inAuthor = false
                    } else if (inEntry && name == "entry" && isAtom) {
                        val cleanId = videoId.trim()
                        val cleanTitle = title.trim()
                        if (cleanId.isNotBlank() && cleanTitle.isNotBlank() &&
                            !cleanTitle.equals("[deleted video]", ignoreCase = true) &&
                            !cleanTitle.equals("[private video]", ignoreCase = true)
                        ) {
                            val cleanChannel = channel.trim()
                            val releaseYear = published.take(4).takeIf { year ->
                                year.length == 4 && year.all(Char::isDigit)
                            }.orEmpty()
                            tracks.add(
                                YtDlpTrackInfo(
                                    videoId = cleanId,
                                    webpageUrl = "https://www.youtube.com/watch?v=$cleanId",
                                    title = cleanTitle,
                                    artist = cleanChannel.ifBlank { "YouTube" },
                                    channel = cleanChannel,
                                    durationSeconds = 0,
                                    thumbnailUrl = thumbnailUrl,
                                    releaseYear = releaseYear
                                )
                            )
                        }
                        inEntry = false
                        inAuthor = false
                    }
                }
            }
            eventType = parser.next()
        }
        return tracks
    }

    private suspend fun fetchYouTubePlaylistFeedTracks(
        playlistUrl: String,
        limit: Int,
        forceRefresh: Boolean
    ): YouTubeAtomFeedResult {
        val playlistId = extractYouTubePlaylistId(playlistUrl)
            ?: return YouTubeAtomFeedResult(emptyList(), fromHttpCache = false, httpCode = 0)
        youtubeAtomFeedOverrideForTesting?.let { override ->
            return override(playlistId, limit, forceRefresh)
        }
        val feedUrl = "https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId"
        val request = Request.Builder()
            .url(feedUrl)
            .cacheControl(chartCacheControl(forceRefresh))
            .header("Accept", "application/atom+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()
        return apiClient.executeCancellable(request) { response ->
            // A conditional 304 has both cacheResponse and networkResponse: the network was hit.
            val fromHttpCache = response.cacheResponse != null && response.networkResponse == null
            if (!response.isSuccessful) {
                Log.d(TAG, "YouTube chart feed HTTP ${response.code} for playlist $playlistId")
                return@executeCancellable YouTubeAtomFeedResult(emptyList(), fromHttpCache, response.code)
            }
            val body = response.body?.string().orEmpty()
            YouTubeAtomFeedResult(
                tracks = parseYouTubePlaylistAtomFeed(body, limit.coerceIn(1, 50)),
                fromHttpCache = fromHttpCache,
                httpCode = response.code
            )
        }
    }

    private suspend fun fetchYouTubeChartTracksViaYtDlp(
        engine: YtDlpEngine,
        playlistUrl: String,
        limit: Int,
        chartLabel: String
    ): List<YtDlpTrackInfo> = com.anuj.obsidian.util.runCatchingCancellable {
        val timeoutMs = if (engine is ChaquopyYtDlpEngine && !engine.isInitializedInMemory()) {
            20_000L
        } else {
            15_000L
        }
        val response = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            engine.fetchPlaylistTracks(playlistUrl, limit = limit)
        }
        if (response == null) {
            Log.d(TAG, "YouTube top chart yt-dlp timed out after ${timeoutMs}ms ($chartLabel)")
            return@runCatchingCancellable emptyList()
        }
        if (!response.ok || response.tracks.isEmpty()) {
            Log.d(TAG, "YouTube top chart yt-dlp unavailable ($chartLabel): ${response.errorKind} ${response.errorMessage}")
            return@runCatchingCancellable emptyList()
        }
        response.tracks
    }.onFailure { err ->
        Log.d(TAG, "YouTube top chart yt-dlp note ($chartLabel): ${err.message}")
    }.getOrDefault(emptyList())

    /**
     * Fetches live YouTube Top Chart tracks from YouTube's public Atom playlist feed (~1s, auto-updating),
     * falling back to embedded credential-free yt-dlp flat-playlist extraction when the feed fails or has
     * no valid entries, normalizes titles/artists, and registers each track's YouTube videoId in
     * [UnifiedTrackCandidateStore] so tapping any trending song starts playback immediately with zero
     * fallback search latency.
     */
    internal suspend fun fetchYouTubeTopChartTracks(
        playlistUrl: String,
        limit: Int = 25,
        chartLabel: String = "YouTube Top Charts",
        forceRefresh: Boolean = false,
        chartId: String = chartLabel
    ): List<SearchResultItem> {
        val playlistId = extractYouTubePlaylistId(playlistUrl).orEmpty()
        var fallbackUsed = false

        val atomOverride = youtubeAtomFeedOverrideForTesting
        val feed = when {
            atomOverride != null -> atomOverride(playlistId, limit, forceRefresh)
            ytDlpEngineOverrideForTesting != null ->
                YouTubeAtomFeedResult(emptyList(), fromHttpCache = false, httpCode = 0)
            else -> com.anuj.obsidian.util.runCatchingCancellable {
                fetchYouTubePlaylistFeedTracks(playlistUrl, limit, forceRefresh)
            }.onFailure { err ->
                Log.d(TAG, "YouTube top chart feed note ($chartLabel): ${err.message}")
            }.getOrDefault(YouTubeAtomFeedResult(emptyList(), fromHttpCache = false, httpCode = 0))
        }
        val atomEntryCount = feed.tracks.size
        val fromHttpCache = feed.fromHttpCache

        val rawTracks: List<YtDlpTrackInfo> = if (feed.tracks.isNotEmpty()) {
            feed.tracks
        } else {
            val engine = ytDlpEngineOverrideForTesting ?: if (ObsidianApplication.isInitialized) {
                ChaquopyYtDlpEngine.getInstance(ObsidianApplication.instance)
            } else {
                null
            }
            if (engine != null) {
                fallbackUsed = true
                fetchYouTubeChartTracksViaYtDlp(engine, playlistUrl, limit, chartLabel)
            } else {
                emptyList()
            }
        }

        // A 200 (or cached body) does not mean the chart changed: only valid entries are published,
        // and the returned video IDs are compared with the previous successful list.
        val validTracks = rawTracks
            .filter { it.videoId.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.videoId }
        val videoIds = validTracks.map { it.videoId }
        val listChanged = if (videoIds.isEmpty() || playlistId.isBlank()) {
            false
        } else {
            lastYouTubePlaylistVideoIds.put(playlistId, videoIds) != videoIds
        }
        val fetchedAtMs = System.currentTimeMillis()
        if (playlistId.isNotBlank()) {
            lastYouTubeChartFetchInfo[playlistId] = YouTubeChartFetchInfo(
                chartId = chartId,
                playlistId = playlistId,
                fetchedAtMs = fetchedAtMs,
                fromHttpCache = fromHttpCache,
                atomEntryCount = atomEntryCount,
                fallbackUsed = fallbackUsed,
                validEntryCount = validTracks.size,
                listChanged = listChanged
            )
        }
        Log.i(
            TAG,
            "yt-chart chart=$chartId playlist=$playlistId at=$fetchedAtMs " +
                "source=${if (fromHttpCache) "http-cache" else "network"} " +
                "atomEntries=$atomEntryCount validEntries=${validTracks.size} " +
                "fallback=$fallbackUsed listChanged=$listChanged"
        )
        if (validTracks.isEmpty()) return emptyList()
        return com.anuj.obsidian.util.runCatchingCancellable {
            val total = validTracks.size
            val results = ArrayList<SearchResultItem>(total)
            for ((index, ytTrack) in validTracks.withIndex()) {
                val (item, candidate) = UnifiedTrackCandidateStore
                    .toSearchResultItemAndCandidate(
                        track = ytTrack,
                        canResolveOnDemand = true
                    )
                val rankedItem = item.copy(
                    provider = chartLabel,
                    popularityScore = item.popularityScore.coerceAtLeast(((total - index).coerceAtLeast(1) * 50_000L)),
                    isMetadataOnly = false
                )
                val norm = UnifiedTrackNormalizer.normalizeItem(
                    rankedItem,
                    ytTrack.webpageUrl
                )
                UnifiedTrackCandidateStore.registerRecord(
                    UnifiedTrackRecord(
                        primaryItem = rankedItem,
                        canonicalKey = norm.canonicalBucketKey,
                        candidates = listOf(candidate)
                    )
                )
                results.add(rankedItem)
            }
            results
        }.onFailure { err ->
            Log.d(TAG, "YouTube top chart normalization note ($chartLabel): ${err.message}")
        }.getOrDefault(emptyList())
    }

    suspend fun fetchRealTrending(
        chartUrl: String = "https://itunes.apple.com/us/rss/topsongs/limit=50/json",
        limit: Int = 50,
        forceRefresh: Boolean = false
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val cacheKey = "rss::$chartUrl"
        val fullList = getOrFetchTrackEndpoint(
            cacheKey = cacheKey,
            forceRefresh = forceRefresh,
            ttlMs = ENDPOINT_FRESH_TTL_MS
        ) {
            val list = mutableListOf<SearchResultItem>()
            try {
                // Prefer Apple Music's daily-updated Marketing Tools JSON feed when querying IN/US charts,
                // then fall back to classic iTunes RSS JSON so charts always reflect today's live rankings.
                val countryCode = when {
                    chartUrl.contains("/in/", ignoreCase = true) -> "in"
                    chartUrl.contains("/us/", ignoreCase = true) -> "us"
                    chartUrl.contains("/gb/", ignoreCase = true) -> "gb"
                    else -> null
                }
                if (countryCode != null) {
                    val appleV2Url = "https://rss.applemarketingtools.com/api/v2/$countryCode/music/most-played/25/songs.json"
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val v2Req = Request.Builder()
                            .url(appleV2Url)
                            .cacheControl(chartCacheControl(forceRefresh))
                            .build()
                        apiClient.executeCancellable(v2Req) { resp ->
                            if (resp.isSuccessful) {
                                val body = resp.body?.string()
                                if (!body.isNullOrBlank()) {
                                    val results = JSONObject(body).optJSONObject("feed")?.optJSONArray("results")
                                    if (results != null) {
                                        for (i in 0 until results.length()) {
                                            val item = results.optJSONObject(i) ?: continue
                                            val title = item.optString("name", "").trim()
                                            val artist = item.optString("artistName", "").trim()
                                            if (title.isBlank() || artist.isBlank()) continue
                                            val rawArt = item.optString("artworkUrl100", "")
                                            val coverUrl = if (rawArt.isNotBlank()) {
                                                FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                                                    rawArt.replace("100x100bb", "1400x1400bb").replace("600x600bb", "1400x1400bb")
                                                )
                                            } else ""
                                            val releaseYear = item.optString("releaseDate", "2026").take(4).ifBlank { "2026" }
                                            val rawId = item.optString("id", "${title.hashCode()}_${artist.hashCode()}")
                                            list.add(
                                                SearchResultItem(
                                                    id = "apple_chart_${countryCode}_$rawId",
                                                    title = title,
                                                    artist = artist,
                                                    album = item.optString("collectionName", "Single").ifBlank { "Single" },
                                                    durationSeconds = 210,
                                                    coverUrl = coverUrl,
                                                    bitDepth = "16-bit",
                                                    sampleRate = "44.1 kHz",
                                                    provider = "Obsidian Full-Length Stream",
                                                    isrc = "",
                                                    releaseYear = releaseYear,
                                                    isExplicit = item.optString("contentAdvisoryRating", "").equals("Explicit", ignoreCase = true),
                                                    streamUrl = "",
                                                    isMetadataOnly = false
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (list.isEmpty()) {
                    val request = Request.Builder()
                        .url(chartUrl)
                        .cacheControl(chartCacheControl(forceRefresh))
                        .build()
                    apiClient.executeCancellable(request) { response ->
                        if (response.isSuccessful) {
                            val body = response.body?.string() ?: return@getOrFetchTrackEndpoint emptyList()
                            val root = JSONObject(body)
                            val feed = root.optJSONObject("feed") ?: return@getOrFetchTrackEndpoint emptyList()
                            val entryArray = feed.optJSONArray("entry")
                            if (entryArray != null) {
                                for (i in 0 until entryArray.length()) {
                                    val item = entryArray.optJSONObject(i) ?: continue
                                    val title = item.optJSONObject("im:name")?.optString("label", "Unknown Track") ?: "Unknown Track"
                                    val artist = item.optJSONObject("im:artist")?.optString("label", "Unknown Artist") ?: "Unknown Artist"
                                    val album = item.optJSONObject("im:collection")?.optJSONObject("im:name")?.optString("label", "Single") ?: "Single"

                                    var coverUrl = ""
                                    val images = item.optJSONArray("im:image")
                                    if (images != null && images.length() > 0) {
                                        coverUrl = images.optJSONObject(images.length() - 1)?.optString("label", "") ?: ""
                                        coverUrl = FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                                            coverUrl.replace("170x170bb", "1400x1400bb").replace("600x600bb", "1400x1400bb")
                                        )
                                    }

                                    val id = "trend_${title.hashCode()}_${artist.hashCode()}"
                                    list.add(
                                        SearchResultItem(
                                            id = id,
                                            title = title,
                                            artist = artist,
                                            album = album,
                                            durationSeconds = 210,
                                            coverUrl = coverUrl,
                                            bitDepth = "16-bit",
                                            sampleRate = "44.1 kHz",
                                            provider = "Obsidian Full-Length Stream",
                                            isrc = "",
                                            releaseYear = "2026",
                                            isExplicit = false,
                                            streamUrl = "",
                                            isMetadataOnly = false
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Trending fetch note: ${e.message}")
            }
            list
        }
        fullList.take(limit)
    }

    private suspend fun fetchDeezerLiveChartTracks(limit: Int = 25, forceRefresh: Boolean = false): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        try {
            val url = "https://api.deezer.com/chart/0/tracks?limit=$limit"
            val request = Request.Builder()
                .url(url)
                .cacheControl(chartCacheControl(forceRefresh))
                .build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return emptyList()
                    val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
                    for (i in 0 until data.length()) {
                        val item = data.optJSONObject(i) ?: continue
                        val id = item.optLong("id", 0L)
                        val title = item.optString("title", "").trim()
                        val artistObj = item.optJSONObject("artist")
                        val artist = artistObj?.optString("name", "")?.trim().orEmpty()
                        if (title.isBlank() || artist.isBlank()) continue
                        val albumObj = item.optJSONObject("album")
                        val album = albumObj?.optString("title", "Single")?.ifBlank { "Single" } ?: "Single"
                        val rawCover = albumObj?.optString("cover_xl", "")
                            ?.ifBlank { albumObj.optString("cover_big", "") }
                            ?.ifBlank { albumObj.optString("cover_medium", "") }
                            .orEmpty()
                        val coverUrl = FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(rawCover)
                        val duration = item.optInt("duration", 210).let { if (it > 45) it else 210 }
                        val artistIdRaw = artistObj?.optLong("id", 0L) ?: 0L
                        val canonicalSingerId = if (artistIdRaw > 0L) "deezer_art_$artistIdRaw" else MusicApiMatchScoring.generateSingerFingerprint(artist)
                        list.add(
                            SearchResultItem(
                                id = "deezer_chart_$id",
                                title = title,
                                artist = artist,
                                album = album,
                                durationSeconds = duration,
                                coverUrl = coverUrl,
                                bitDepth = "16-bit",
                                sampleRate = "44.1 kHz",
                                provider = "Deezer",
                                isrc = "",
                                releaseYear = "2026",
                                isExplicit = item.optBoolean("explicit_lyrics", false),
                                streamUrl = "",
                                artistId = canonicalSingerId,
                                artistIds = listOf(canonicalSingerId),
                                singerMatchScore = 1.0f,
                                isMetadataOnly = false
                            )
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "fetchDeezerLiveChartTracks note: ${e.message}")
        }
        return list
    }

    private suspend fun fetchJamendoFeedTracks(
        order: String = "popularity_week",
        tag: String = "",
        limit: Int = 20,
        forceRefresh: Boolean = false
    ): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        try {
            val tagParam = if (tag.isNotBlank()) "&tags=${URLEncoder.encode(tag, "UTF-8")}" else ""
            val jamendoUrl = "https://api.jamendo.com/v3.0/tracks/?client_id=56d30c95&format=json&limit=$limit&order=$order$tagParam&audioformat=mp32"
            val request = Request.Builder()
                .url(jamendoUrl)
                .cacheControl(chartCacheControl(forceRefresh))
                .build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return emptyList()
                    val json = JSONObject(body)
                    val resultsArray = json.optJSONArray("results") ?: JSONArray()
                    for (i in 0 until resultsArray.length()) {
                        val item = resultsArray.optJSONObject(i) ?: continue
                        val id = item.optString("id", "")
                        val title = item.optString("name", "Unknown Track")
                        val artist = item.optString("artist_name", "Unknown Artist")
                        val artistIdRaw = item.optString("artist_id", "")
                        val canonicalSingerId = if (artistIdRaw.isNotBlank()) "jamendo_art_$artistIdRaw" else MusicApiMatchScoring.generateSingerFingerprint(artist)
                        val album = item.optString("album_name", "Single")
                        val duration = item.optInt("duration", 210)
                        val audioUrl = item.optString("audio", "")
                        val image = FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(item.optString("image", ""))
                        if (audioUrl.isNotBlank() && MusicApiService.isSafeFullLengthUrl(audioUrl)) {
                            list.add(
                                SearchResultItem(
                                    id = "jamendo_$id",
                                    title = title,
                                    artist = artist,
                                    album = album,
                                    durationSeconds = if (duration > 45) duration else 210,
                                    coverUrl = image,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "SoundCloud",
                                    isrc = "",
                                    releaseYear = "2024",
                                    isExplicit = false,
                                    streamUrl = audioUrl,
                                    artistId = canonicalSingerId,
                                    artistIds = listOf(canonicalSingerId),
                                    singerMatchScore = 1.0f,
                                    isMetadataOnly = false
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "fetchJamendoFeedTracks note: ${e.message}")
        }
        return list
    }

    suspend fun fetchLiveTrendingIndia(forceRefresh: Boolean = false): List<SearchResultItem> = withContext(Dispatchers.IO) {
        getOrFetchTrackEndpoint(
            cacheKey = "endpoint::india_trending",
            forceRefresh = forceRefresh
        ) {
            val cycle = currentDailyCycleSeed(incrementCycle = false)
            val primaryIndiaQueries = listOf(
                "trending india top hits",
                "top bollywood hits",
                "india top 50 songs",
                "latest hindi trending songs",
                "arijit singh top hits"
            )
            val secondaryIndiaQueries = listOf(
                "punjabi trending hits",
                "indian pop indie hits",
                "bollywood romantic hits",
                "diljit dosanjh karan aujla hits",
                "anuv jain prateek kuhad hits"
            )
            val q1 = primaryIndiaQueries[cycle.mod(primaryIndiaQueries.size)]
            val q2 = secondaryIndiaQueries[(cycle + 1).mod(secondaryIndiaQueries.size)]

            supervisorScope {
                val ytIndiaTopDef = async {
                    fetchYouTubeTopChartTracks(
                        playlistUrl = YT_TOP_SONGS_INDIA_PLAYLIST,
                        limit = 25,
                        chartLabel = "YouTube Top India",
                        forceRefresh = forceRefresh,
                        chartId = "india_top_50"
                    )
                }

                val indiaRssDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val rssItems = fetchRealTrending(
                            chartUrl = "https://itunes.apple.com/in/rss/topsongs/limit=25/json",
                            limit = 18,
                            forceRefresh = forceRefresh
                        )
                        // Eagerly resolve only top 2 RSS items with bounded concurrency (max 2);
                        // remaining tracks resolve instantly on tap via SearchPlaybackCoordinator.
                        val eagerCount = 2
                        val resolvedTop = rssItems.take(eagerCount).map { rssItem ->
                            async {
                                rssEnrichSemaphore.withPermit {
                                    com.anuj.obsidian.util.runCatchingCancellable {
                                        val enc = URLEncoder.encode("${rssItem.title} ${rssItem.artist}", "UTF-8")
                                        val match = MusicApiService.fetchSaavnTracks(enc).firstOrNull { cand ->
                                            cand.streamUrl.split(",").any { u -> u.isNotBlank() && MusicApiService.isSafeFullLengthUrl(u.trim()) }
                                        }
                                        if (match != null) {
                                            match.copy(
                                                title = rssItem.title.ifBlank { match.title },
                                                artist = rssItem.artist.ifBlank { match.artist },
                                                coverUrl = rssItem.coverUrl.ifBlank { match.coverUrl },
                                                album = rssItem.album.ifBlank { match.album },
                                                isMetadataOnly = false
                                            )
                                        } else {
                                            rssItem.copy(isMetadataOnly = false)
                                        }
                                    }.getOrDefault(rssItem.copy(isMetadataOnly = false))
                                }
                            }
                        }.map { it.await() }
                        resolvedTop + rssItems.drop(eagerCount).map { it.copy(isMetadataOnly = false) }
                    }.getOrDefault(emptyList())
                }

                val saavnIndiaPrimaryDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val enc = URLEncoder.encode(q1, "UTF-8")
                        MusicApiService.fetchSaavnTracks(enc).filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }.ifEmpty {
                            MusicApiService.fetchItunesSearchTracks(enc, "JioSaavn")
                        }
                    }.getOrDefault(emptyList())
                }

                val combined = mutableListOf<SearchResultItem>()
                val seenKeys = HashSet<String>()
                fun addUnique(items: List<SearchResultItem>) {
                    for (item in items) {
                        val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
                        if (seenKeys.add(key)) {
                            combined.add(item.copy(isMetadataOnly = false))
                        }
                    }
                }

                // Round-robin interleave (RSS leads): the YouTube Top-100
                // playlist atom feed caps at 15 sticky entries, so filling
                // from it first froze the visible top-16 for weeks while the
                // daily-changing RSS/Saavn items sat below the fold.
                val ytList = ytIndiaTopDef.await()
                val rssList = indiaRssDef.await()
                val saavnList = saavnIndiaPrimaryDef.await()
                val sourceLists = listOf(rssList, ytList, saavnList)
                var cursor = 0
                var progressed = true
                while (progressed) {
                    progressed = false
                    for (source in sourceLists) {
                        if (cursor < source.size) {
                            addUnique(listOf(source[cursor]))
                            progressed = true
                        }
                    }
                    cursor++
                }

                // Only issue secondary query if primary + YouTube + RSS produced fewer than 16 items
                if (combined.size < 16) {
                    val secondary = com.anuj.obsidian.util.runCatchingCancellable {
                        val enc = URLEncoder.encode(q2, "UTF-8")
                        MusicApiService.fetchSaavnTracks(enc).filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                    }.getOrDefault(emptyList())
                    addUnique(secondary)
                }

                combined.take(30)
            }
        }
    }

    suspend fun fetchLiveFeaturedThisWeek(forceRefresh: Boolean = false): List<SearchResultItem> = withContext(Dispatchers.IO) {
        getOrFetchTrackEndpoint(
            cacheKey = "endpoint::featured_this_week",
            forceRefresh = forceRefresh
        ) {
            val cycle = currentDailyCycleSeed(incrementCycle = forceRefresh)
            val featuredQueries = listOf(
                "new releases hits",
                "global top hits",
                "trending india & global hits",
                "latest pop hits",
                "top music hits"
            )
            val primaryQuery = featuredQueries[cycle.mod(featuredQueries.size)]
            val secondaryQuery = featuredQueries[(cycle + 1).mod(featuredQueries.size)]

            supervisorScope {
                val rssTrendingDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val usRss = fetchRealTrending(
                            chartUrl = "https://itunes.apple.com/us/rss/topsongs/limit=25/json",
                            limit = 8,
                            forceRefresh = forceRefresh
                        )
                        val inRss = fetchRealTrending(
                            chartUrl = "https://itunes.apple.com/in/rss/topsongs/limit=25/json",
                            limit = 8,
                            forceRefresh = forceRefresh
                        )
                        val rssItems = (inRss.take(3) + usRss.take(3))
                        val eagerCount = 2
                        val resolvedTop = rssItems.take(eagerCount).map { rssItem ->
                            async {
                                rssEnrichSemaphore.withPermit {
                                    com.anuj.obsidian.util.runCatchingCancellable {
                                        val enc = URLEncoder.encode("${rssItem.title} ${rssItem.artist}", "UTF-8")
                                        val match = MusicApiService.fetchSaavnTracks(enc).firstOrNull { cand ->
                                            cand.streamUrl.split(",").any { u -> u.isNotBlank() && MusicApiService.isSafeFullLengthUrl(u.trim()) }
                                        }
                                        if (match != null) {
                                            match.copy(
                                                coverUrl = rssItem.coverUrl.ifBlank { match.coverUrl },
                                                album = rssItem.album.ifBlank { match.album },
                                                isMetadataOnly = false
                                            )
                                        } else {
                                            rssItem.copy(isMetadataOnly = false)
                                        }
                                    }.getOrDefault(rssItem.copy(isMetadataOnly = false))
                                }
                            }
                        }.map { it.await() }
                        resolvedTop + rssItems.drop(eagerCount).map { it.copy(isMetadataOnly = false) }
                    }.getOrDefault(emptyList())
                }

                val primarySearchDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(primaryQuery) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                }

                val jamendoWeeklyDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        fetchJamendoFeedTracks(order = "releasedate_desc", limit = 8, forceRefresh = forceRefresh)
                    }.getOrDefault(emptyList())
                }

                val combined = mutableListOf<SearchResultItem>()
                val seenKeys = HashSet<String>()
                fun addUnique(items: List<SearchResultItem>) {
                    for (item in items) {
                        val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
                        if (seenKeys.add(key)) {
                            combined.add(item)
                        }
                    }
                }

                addUnique(rssTrendingDef.await())
                addUnique(primarySearchDef.await())
                addUnique(jamendoWeeklyDef.await())

                if (combined.size < 12) {
                    val secondary = com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(secondaryQuery) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                    addUnique(secondary)
                }

                // Featured This Week is deliberately non-YouTube: drop any YouTube-sourced
                // provider that leaked in through the multi-provider search.
                combined.filterNot { isYouTubeProvider(it.provider) }.take(16)
            }
        }
    }

    private fun isYouTubeProvider(provider: String): Boolean {
        val p = provider.trim().lowercase()
        return p.contains("youtube") || p.startsWith("yt")
    }

    suspend fun fetchLiveStayIndie(
        forceRefresh: Boolean = false,
        excludeKeys: Set<String> = emptySet()
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val raw = getOrFetchTrackEndpoint(
            cacheKey = "endpoint::stay_indie",
            forceRefresh = forceRefresh
        ) {
            val cycle = currentDailyCycleSeed(incrementCycle = false)
            val indieQueries = listOf(
                "indie pop alternative",
                "indie india acoustic",
                "dream pop chill",
                "indie folk acoustic",
                "alternative indie hits"
            )
            val q1 = indieQueries[cycle.mod(indieQueries.size)]
            val q2 = indieQueries[(cycle + 2).mod(indieQueries.size)]

            supervisorScope {
                val indieSearch1 = async {
                    com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(q1) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                }
                val jamendoIndie = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        fetchJamendoFeedTracks(order = "popularity_week", tag = "indie", limit = 12, forceRefresh = forceRefresh)
                    }.getOrDefault(emptyList())
                }

                val combined = mutableListOf<SearchResultItem>()
                val seenKeys = HashSet<String>()
                fun addUnique(items: List<SearchResultItem>) {
                    for (item in items) {
                        val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
                        if (seenKeys.add(key)) {
                            combined.add(item)
                        }
                    }
                }

                addUnique(indieSearch1.await())
                addUnique(jamendoIndie.await())

                if (combined.size < 14) {
                    val secondary = com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(q2) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                    addUnique(secondary)
                }

                combined.take(24)
            }
        }

        if (excludeKeys.isEmpty()) return@withContext raw.take(14)
        val filtered = mutableListOf<SearchResultItem>()
        for (item in raw) {
            val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
            if (key !in excludeKeys && item.id !in excludeKeys) {
                filtered.add(item)
                if (filtered.size >= 14) break
            }
        }
        filtered
    }

    suspend fun fetchLiveTrendingChart(chartId: String, forceRefresh: Boolean = false): List<SearchResultItem> = withContext(Dispatchers.IO) {
        if (chartId == "india_top_50") {
            return@withContext fetchLiveTrendingIndia(forceRefresh)
        }
        getOrFetchTrackEndpoint(
            cacheKey = "chart::$chartId",
            forceRefresh = forceRefresh
        ) {
            val cycle = currentDailyCycleSeed(incrementCycle = false)
            val queries = when (chartId) {
                "viral_hits" -> listOf("viral hits trending", "trending india & global viral", "top dance pop hits", "new viral songs")
                "audiophile_masters" -> listOf("classic rock remastered", "acoustic live unplugged", "jazz studio master", "audiophile vocal sessions")
                else -> listOf("top global hits", "billboard hot hits", "popular songs", "global pop hits")
            }
            val primaryQuery = queries[cycle.mod(queries.size)]
            val secondaryQuery = queries[(cycle + 1).mod(queries.size)]

            supervisorScope {
                // Primary live YouTube Music Top Charts feed (updated directly from YouTube Top lists)
                val ytTopChartDef = async {
                    when (chartId) {
                        "global_top_50" -> fetchYouTubeTopChartTracks(
                            playlistUrl = YT_TOP_SONGS_GLOBAL_PLAYLIST,
                            limit = 25,
                            chartLabel = "YouTube Top Global",
                            forceRefresh = forceRefresh,
                            chartId = chartId
                        )
                        "viral_hits" -> fetchYouTubeTopChartTracks(
                            playlistUrl = YT_TOP_MUSIC_VIDEOS_VIRAL_PLAYLIST,
                            limit = 22,
                            chartLabel = "YouTube Trending",
                            forceRefresh = forceRefresh,
                            chartId = chartId
                        )
                        else -> emptyList()
                    }
                }

                // Live daily internet chart feeds (Apple Music daily chart + Deezer daily global chart)
                val liveChartPrimaryDef = async {
                    when (chartId) {
                        "global_top_50" -> com.anuj.obsidian.util.runCatchingCancellable {
                            val usChart = fetchRealTrending(
                                chartUrl = "https://itunes.apple.com/us/rss/topsongs/limit=25/json",
                                limit = 20,
                                forceRefresh = forceRefresh
                            )
                            enrichTopChartItems(usChart, eagerCount = 2)
                        }.getOrDefault(emptyList())

                        "viral_hits" -> com.anuj.obsidian.util.runCatchingCancellable {
                            val ukChart = fetchRealTrending(
                                chartUrl = "https://itunes.apple.com/gb/rss/topsongs/limit=25/json",
                                limit = 16,
                                forceRefresh = forceRefresh
                            )
                            enrichTopChartItems(ukChart, eagerCount = 2)
                        }.getOrDefault(emptyList())

                        else -> emptyList()
                    }
                }

                val deezerLiveChartDef = async {
                    if (chartId == "global_top_50" || chartId == "viral_hits") {
                        com.anuj.obsidian.util.runCatchingCancellable {
                            val deezerTracks = fetchDeezerLiveChartTracks(limit = 20, forceRefresh = forceRefresh)
                            if (chartId == "viral_hits") deezerTracks.drop(6) + deezerTracks.take(6) else deezerTracks
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                }

                val d1 = async {
                    com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(primaryQuery) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                }

                val d3 = async {
                    when (chartId) {
                        "viral_hits" -> com.anuj.obsidian.util.runCatchingCancellable {
                            fetchJamendoFeedTracks(order = "popularity_week", limit = 8, forceRefresh = forceRefresh)
                        }.getOrDefault(emptyList())
                        "audiophile_masters" -> com.anuj.obsidian.util.runCatchingCancellable {
                            fetchJamendoFeedTracks(order = "popularity_week", tag = "acoustic", limit = 10, forceRefresh = forceRefresh)
                        }.getOrDefault(emptyList())
                        else -> com.anuj.obsidian.util.runCatchingCancellable {
                            fetchJamendoFeedTracks(order = "popularity_week", limit = 8, forceRefresh = forceRefresh)
                        }.getOrDefault(emptyList())
                    }
                }

                val combined = mutableListOf<SearchResultItem>()
                val seen = HashSet<String>()
                fun addAllUnique(list: List<SearchResultItem>) {
                    for (item in list) {
                        val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
                        if (seen.add(key)) {
                            combined.add(item.copy(isMetadataOnly = false))
                        }
                    }
                }

                addAllUnique(ytTopChartDef.await())
                addAllUnique(liveChartPrimaryDef.await())
                addAllUnique(deezerLiveChartDef.await())
                addAllUnique(d1.await())
                addAllUnique(d3.await())

                if (combined.size < 16) {
                    val secondary = com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(secondaryQuery) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                    addAllUnique(secondary)
                }

                combined.take(30)
            }
        }
    }

    private suspend fun enrichTopChartItems(
        chartItems: List<SearchResultItem>,
        eagerCount: Int
    ): List<SearchResultItem> = supervisorScope {
        if (chartItems.isEmpty()) return@supervisorScope emptyList()
        val resolvedTop = chartItems.take(eagerCount).map { chartItem ->
            async {
                rssEnrichSemaphore.withPermit {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val enc = URLEncoder.encode("${chartItem.title} ${chartItem.artist}", "UTF-8")
                        val match = MusicApiService.fetchSaavnTracks(enc).firstOrNull { cand ->
                            cand.streamUrl.split(",").any { u -> u.isNotBlank() && MusicApiService.isSafeFullLengthUrl(u.trim()) }
                        }
                        if (match != null) {
                            match.copy(
                                title = chartItem.title.ifBlank { match.title },
                                artist = chartItem.artist.ifBlank { match.artist },
                                coverUrl = chartItem.coverUrl.ifBlank { match.coverUrl },
                                album = chartItem.album.ifBlank { match.album },
                                isMetadataOnly = false
                            )
                        } else {
                            chartItem.copy(isMetadataOnly = false)
                        }
                    }.getOrDefault(chartItem.copy(isMetadataOnly = false))
                }
            }
        }.map { it.await() }
        resolvedTop + chartItems.drop(eagerCount).map { it.copy(isMetadataOnly = false) }
    }

    suspend fun fetchLiveSearchSuggestions(rawQuery: String): List<String> = withContext(Dispatchers.IO) {
        val q = rawQuery.trim()
        val cacheKey = q.lowercase()
        val now = System.currentTimeMillis()
        synchronized(suggestionCacheLock) {
            suggestionCache[cacheKey]?.let { cached ->
                if ((now - cached.fetchedAtMs) < SUGGESTIONS_TTL_MS && cached.items.isNotEmpty()) {
                    return@withContext cached.items
                }
            }
        }

        inFlightSuggestions[cacheKey]?.let { existing ->
            return@withContext com.anuj.obsidian.util.runCatchingCancellable { existing.await() }.getOrDefault(emptyList())
        }
        val deferred = CompletableDeferred<List<String>>()
        val prior = inFlightSuggestions.putIfAbsent(cacheKey, deferred)
        if (prior != null) {
            return@withContext com.anuj.obsidian.util.runCatchingCancellable { prior.await() }.getOrDefault(emptyList())
        }

        try {
            val result: List<String> = if (q.isBlank()) {
                // Reuse cached IN/US RSS feeds (0 duplicate HTTP requests if discovery already ran!)
                val combinedTrending = supervisorScope {
                    val indiaDef = async {
                        com.anuj.obsidian.util.runCatchingCancellable {
                            fetchRealTrending(
                                chartUrl = "https://itunes.apple.com/in/rss/topsongs/limit=20/json",
                                limit = 6
                            )
                        }.getOrDefault(emptyList())
                    }
                    val globalDef = async {
                        com.anuj.obsidian.util.runCatchingCancellable {
                            fetchRealTrending(
                                chartUrl = "https://itunes.apple.com/us/rss/topsongs/limit=20/json",
                                limit = 6
                            )
                        }.getOrDefault(emptyList())
                    }
                    (indiaDef.await() + globalDef.await())
                }
                if (combinedTrending.isNotEmpty()) {
                    combinedTrending
                        .map { "${it.artist} - ${it.title}" }
                        .distinct()
                        .take(10)
                } else {
                    MusicApiService.getFeaturedTracks().map { "${it.artist} - ${it.title}" }
                }
            } else {
                val enc = URLEncoder.encode(q, "UTF-8")
                val suggestions = LinkedHashSet<String>()
                activeConcurrencySemaphore().withPermit {
                    supervisorScope {
                        val itunesDef = async {
                            val list = mutableListOf<String>()
                            try {
                                val req = Request.Builder()
                                    .url("https://itunes.apple.com/search?term=$enc&entity=song&limit=6")
                                    .build()
                                apiClient.executeCancellable(req) { resp ->
                                    if (resp.isSuccessful) {
                                        val body = resp.body?.string() ?: ""
                                        val arr = JSONObject(body).optJSONArray("results")
                                        if (arr != null) {
                                            for (i in 0 until arr.length()) {
                                                val obj = arr.optJSONObject(i) ?: continue
                                                val track = obj.optString("trackName", "").trim()
                                                val artist = obj.optString("artistName", "").trim()
                                                if (track.isNotBlank() && artist.isNotBlank()) {
                                                    list.add("$artist - $track")
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.d(TAG, "iTunes suggestion note: ${e.message}")
                            }
                            list
                        }

                        val deezerDef = async {
                            val list = mutableListOf<String>()
                            try {
                                val req = Request.Builder()
                                    .url("https://api.deezer.com/search?q=$enc&limit=6")
                                    .build()
                                apiClient.executeCancellable(req) { resp ->
                                    if (resp.isSuccessful) {
                                        val body = resp.body?.string() ?: ""
                                        val arr = JSONObject(body).optJSONArray("data")
                                        if (arr != null) {
                                            for (i in 0 until arr.length()) {
                                                val obj = arr.optJSONObject(i) ?: continue
                                                val track = obj.optString("title", "").trim()
                                                val artist = obj.optJSONObject("artist")?.optString("name", "")?.trim().orEmpty()
                                                if (track.isNotBlank() && artist.isNotBlank()) {
                                                    list.add("$artist - $track")
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.d(TAG, "Deezer suggestion note: ${e.message}")
                            }
                            list
                        }

                        suggestions.addAll(itunesDef.await())
                        suggestions.addAll(deezerDef.await())
                    }
                }
                suggestions.take(8)
            }
            if (result.isNotEmpty()) {
                synchronized(suggestionCacheLock) {
                    suggestionCache[cacheKey] = TimedSuggestionCache(result, System.currentTimeMillis())
                }
            }
            deferred.complete(result)
            result
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightSuggestions.remove(cacheKey, deferred)
        }
    }
}
