package com.anuj.obsidian.data.remote

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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

    // Public official YouTube Music Top Charts playlists (credential-free flat-playlist extraction)
    internal const val YT_TOP_SONGS_GLOBAL_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i"
    internal const val YT_TOP_SONGS_INDIA_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn40WjZ6utkIuj2rNg-7iGsq"
    internal const val YT_TOP_MUSIC_VIDEOS_VIRAL_PLAYLIST = "https://www.youtube.com/playlist?list=PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM"

    @VisibleForTesting
    @Volatile
    internal var ytDlpEngineOverrideForTesting: com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine? = null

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
    }

    private fun chartCacheControl(forceRefresh: Boolean): CacheControl =
        if (forceRefresh) {
            CacheControl.FORCE_NETWORK
        } else {
            CacheControl.Builder().maxAge(30, TimeUnit.MINUTES).build()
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
            return com.anuj.obsidian.util.runCatchingCancellable { existing.await() }.getOrDefault(trackEndpointCache[cacheKey]?.items.orEmpty())
        }

        val deferred = CompletableDeferred<List<SearchResultItem>>()
        val prior = inFlightTrackEndpoints.putIfAbsent(cacheKey, deferred)
        if (prior != null) {
            return com.anuj.obsidian.util.runCatchingCancellable { prior.await() }.getOrDefault(trackEndpointCache[cacheKey]?.items.orEmpty())
        }

        return try {
            val fresh = activeConcurrencySemaphore().withPermit {
                loader()
            }
            val result = if (fresh.isNotEmpty()) {
                trackEndpointCache[cacheKey] = TimedTrackCache(fresh, System.currentTimeMillis())
                fresh
            } else {
                // Stale fallback if network blipped
                trackEndpointCache[cacheKey]?.items.orEmpty()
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
     * Fetches live YouTube Top Chart tracks via embedded credential-free yt-dlp flat-playlist extraction,
     * normalizes titles/artists, and registers each track's YouTube videoId in [UnifiedTrackCandidateStore]
     * so tapping any trending song starts playback immediately with zero fallback search latency.
     */
    internal suspend fun fetchYouTubeTopChartTracks(
        playlistUrl: String,
        limit: Int = 25,
        chartLabel: String = "YouTube Top Charts"
    ): List<SearchResultItem> {
        val engine = ytDlpEngineOverrideForTesting ?: run {
            if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
                com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(
                    com.anuj.obsidian.ObsidianApplication.instance
                )
            } else null
        } ?: return emptyList()

        return com.anuj.obsidian.util.runCatchingCancellable {
            val timeoutMs = if (engine is com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine &&
                !engine.isInitializedInMemory()
            ) {
                12_000L
            } else {
                8_000L
            }
            val response = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                engine.fetchPlaylistTracks(playlistUrl, limit = limit)
            }
            if (response == null || !response.ok || response.tracks.isEmpty()) {
                return@runCatchingCancellable emptyList()
            }
            val total = response.tracks.size
            val results = ArrayList<SearchResultItem>(total)
            for ((index, ytTrack) in response.tracks.withIndex()) {
                val (item, candidate) = com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
                    .toSearchResultItemAndCandidate(
                        track = ytTrack,
                        canResolveOnDemand = true
                    )
                val rankedItem = item.copy(
                    provider = chartLabel,
                    popularityScore = item.popularityScore.coerceAtLeast(((total - index).coerceAtLeast(1) * 50_000L)),
                    isMetadataOnly = false
                )
                val norm = com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.normalizeItem(
                    rankedItem,
                    ytTrack.webpageUrl
                )
                com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.registerRecord(
                    com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord(
                        primaryItem = rankedItem,
                        canonicalKey = norm.canonicalBucketKey,
                        candidates = listOf(candidate)
                    )
                )
                results.add(rankedItem)
            }
            results
        }.onFailure { err ->
            Log.d(TAG, "YouTube top chart fetch note ($chartLabel): ${err.message}")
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
                        chartLabel = "YouTube Top India"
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

                // Prioritize live YouTube Top India songs first, supplemented seamlessly by Apple/Saavn
                addUnique(ytIndiaTopDef.await())
                addUnique(indiaRssDef.await())
                addUnique(saavnIndiaPrimaryDef.await())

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

                combined.take(16)
            }
        }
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
                            chartLabel = "YouTube Top Global"
                        )
                        "viral_hits" -> fetchYouTubeTopChartTracks(
                            playlistUrl = YT_TOP_MUSIC_VIDEOS_VIRAL_PLAYLIST,
                            limit = 22,
                            chartLabel = "YouTube Trending"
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
