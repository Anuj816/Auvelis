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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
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

    suspend fun fetchRealTrending(
        chartUrl: String = "https://itunes.apple.com/us/rss/topsongs/limit=50/json",
        limit: Int = 50
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val cacheKey = "rss::$chartUrl"
        val fullList = getOrFetchTrackEndpoint(
            cacheKey = cacheKey,
            forceRefresh = false,
            ttlMs = ENDPOINT_FRESH_TTL_MS
        ) {
            val list = mutableListOf<SearchResultItem>()
            try {
                val request = Request.Builder().url(chartUrl).build()
                apiClient.newCall(request).execute().use { response ->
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
                                        releaseYear = "2024",
                                        isExplicit = false,
                                        streamUrl = ""
                                    )
                                )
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

    private fun fetchJamendoFeedTracks(order: String = "popularity_week", tag: String = "", limit: Int = 20): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        try {
            val tagParam = if (tag.isNotBlank()) "&tags=${URLEncoder.encode(tag, "UTF-8")}" else ""
            val jamendoUrl = "https://api.jamendo.com/v3.0/tracks/?client_id=56d30c95&format=json&limit=$limit&order=$order$tagParam&audioformat=mp32"
            val request = Request.Builder().url(jamendoUrl).build()
            apiClient.newCall(request).execute().use { response ->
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
            val cycle = if (forceRefresh) discoveryRefreshCycle.get() else 0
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
                val indiaRssDef = async {
                    com.anuj.obsidian.util.runCatchingCancellable {
                        val rssItems = fetchRealTrending(
                            chartUrl = "https://itunes.apple.com/in/rss/topsongs/limit=20/json",
                            limit = 16
                        )
                        // Eagerly resolve only top 4 RSS items with bounded concurrency (max 2);
                        // remaining tracks resolve instantly on tap via SearchPlaybackCoordinator.
                        val eagerCount = 4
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

                addUnique(indiaRssDef.await())
                addUnique(saavnIndiaPrimaryDef.await())

                // Only issue secondary query if primary + RSS produced fewer than 16 items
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
            val cycle = if (forceRefresh) discoveryRefreshCycle.incrementAndGet() else discoveryRefreshCycle.get()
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
                            chartUrl = "https://itunes.apple.com/us/rss/topsongs/limit=20/json",
                            limit = 8
                        )
                        val inRss = fetchRealTrending(
                            chartUrl = "https://itunes.apple.com/in/rss/topsongs/limit=20/json",
                            limit = 8
                        )
                        val rssItems = (inRss.take(3) + usRss.take(3))
                        val eagerCount = 3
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
                    com.anuj.obsidian.util.runCatchingCancellable { fetchJamendoFeedTracks(order = "releasedate_desc", limit = 8) }.getOrDefault(emptyList())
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
            val cycle = if (forceRefresh) discoveryRefreshCycle.get() else 0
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
                    com.anuj.obsidian.util.runCatchingCancellable { fetchJamendoFeedTracks(order = "popularity_week", tag = "indie", limit = 12) }
                        .getOrDefault(emptyList())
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
            val cycle = if (forceRefresh) discoveryRefreshCycle.get() else 0
            val queries = when (chartId) {
                "viral_hits" -> listOf("viral hits trending", "trending india & global viral", "top dance pop hits")
                "audiophile_masters" -> listOf("classic rock remastered", "acoustic live unplugged", "jazz studio master")
                else -> listOf("top global hits", "billboard hot hits", "popular songs")
            }
            val primaryQuery = queries[cycle.mod(queries.size)]
            val secondaryQuery = queries[(cycle + 1).mod(queries.size)]

            supervisorScope {
                val d1 = async {
                    com.anuj.obsidian.util.runCatchingCancellable { MusicApiService.searchTracks(primaryQuery) }.getOrDefault(emptyList())
                        .filter { item ->
                            item.streamUrl.split(",").any { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it.trim()) }
                        }
                }
                val d3 = async {
                    if (chartId == "viral_hits") {
                        com.anuj.obsidian.util.runCatchingCancellable { fetchJamendoFeedTracks(order = "popularity_week", limit = 10) }.getOrDefault(emptyList())
                    } else if (chartId == "audiophile_masters") {
                        com.anuj.obsidian.util.runCatchingCancellable { fetchJamendoFeedTracks(order = "popularity_month", tag = "instrumental", limit = 10) }.getOrDefault(emptyList())
                    } else {
                        com.anuj.obsidian.util.runCatchingCancellable { fetchJamendoFeedTracks(order = "popularity_tot", limit = 10) }.getOrDefault(emptyList())
                    }
                }

                val combined = mutableListOf<SearchResultItem>()
                val seen = HashSet<String>()
                fun addAllUnique(list: List<SearchResultItem>) {
                    for (item in list) {
                        val key = "${item.title.lowercase().trim()}::${item.artist.lowercase().trim()}"
                        if (seen.add(key)) {
                            combined.add(item)
                        }
                    }
                }

                addAllUnique(d1.await())
                addAllUnique(d3.await())

                if (combined.size < 14) {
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
                                apiClient.newCall(req).execute().use { resp ->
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
                                apiClient.newCall(req).execute().use { resp ->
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
