package com.anuj.obsidian.data.remote

import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

object MusicApiService {
    internal const val TAG = "ObsidianApi"
    const val BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    // Fast client for metadata, search, and lyric API requests
    val apiClient: OkHttpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .dns(ProviderNetworkDiagnostics.DiagnosticFallbackDns)
            .eventListenerFactory(ProviderNetworkDiagnostics.eventListenerFactory)
            .addInterceptor { chain ->
                val orig = chain.request()
                val builder = orig.newBuilder()
                if (orig.header("User-Agent") == null) {
                    builder.header("User-Agent", BROWSER_USER_AGENT)
                }
                if (orig.header("Accept-Language") == null) {
                    builder.header("Accept-Language", "en-US,en;q=0.9")
                }
                chain.proceed(builder.build())
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    // Streaming client with audio interceptors for downloading large files
    val client: OkHttpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .dns(ProviderNetworkDiagnostics.DiagnosticFallbackDns)
            .eventListenerFactory(ProviderNetworkDiagnostics.eventListenerFactory)
            .addInterceptor { chain ->
                val orig = chain.request()
                val builder = orig.newBuilder()
                if (orig.header("User-Agent") == null) {
                    builder.header("User-Agent", BROWSER_USER_AGENT)
                }
                if (orig.header("Accept-Language") == null) {
                    builder.header("Accept-Language", "en-US,en;q=0.9")
                }
                chain.proceed(builder.build())
            }
            .addInterceptor(FullAudioStreamInterceptor())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val POPULAR_SONG_CATALOG = listOf(
        SearchResultItem(
            id = "cat_1",
            title = "Espresso",
            artist = "Sabrina Carpenter",
            album = "Short n' Sweet",
            durationSeconds = 175,
            coverUrl = "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Qobuz Lossless",
            isrc = "USUM72403305",
            releaseYear = "2024",
            isExplicit = false,
            streamUrl = ""
        ),
        SearchResultItem(
            id = "cat_2",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200,
            coverUrl = "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Tidal HiFi Lossless",
            isrc = "USUM71922336",
            releaseYear = "2020",
            isExplicit = false,
            streamUrl = ""
        ),
        SearchResultItem(
            id = "cat_3",
            title = "Birds of a Feather",
            artist = "Billie Eilish",
            album = "HIT ME HARD AND SOFT",
            durationSeconds = 196,
            coverUrl = "https://images.unsplash.com/photo-1470225620780-dba8ba36b745?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Qobuz Lossless",
            isrc = "USUM72404122",
            releaseYear = "2024",
            isExplicit = false,
            streamUrl = ""
        ),
        SearchResultItem(
            id = "cat_4",
            title = "Cruel Summer",
            artist = "Taylor Swift",
            album = "Lover",
            durationSeconds = 178,
            coverUrl = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Apple Lossless",
            isrc = "USUG11901472",
            releaseYear = "2019",
            isExplicit = false,
            streamUrl = ""
        ),
        SearchResultItem(
            id = "cat_5",
            title = "Lose Yourself",
            artist = "Eminem",
            album = "8 Mile",
            durationSeconds = 326,
            coverUrl = "https://images.unsplash.com/photo-1493225457124-a3eb161ffa5f?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Qobuz Lossless",
            isrc = "USIR10211559",
            releaseYear = "2002",
            isExplicit = true,
            streamUrl = ""
        ),
        SearchResultItem(
            id = "cat_6",
            title = "Starboy",
            artist = "The Weeknd ft. Daft Punk",
            album = "Starboy",
            durationSeconds = 230,
            coverUrl = "https://images.unsplash.com/photo-1508700115892-45ecd05ae2ad?w=600&auto=format&fit=crop&q=80",
            bitDepth = "16-bit",
            sampleRate = "44.1 kHz",
            provider = "Tidal HiFi Lossless",
            isrc = "USUM71607312",
            releaseYear = "2016",
            isExplicit = true,
            streamUrl = ""
        )
    )

    suspend fun fetchRealTrending(
        chartUrl: String = "https://itunes.apple.com/us/rss/topsongs/limit=50/json",
        limit: Int = 50,
        forceRefresh: Boolean = false
    ): List<SearchResultItem> = MusicApiChartsModule.fetchRealTrending(chartUrl, limit, forceRefresh)

    fun getFeaturedTracks(): List<SearchResultItem> = POPULAR_SONG_CATALOG

    suspend fun fetchLiveTrendingIndia(forceRefresh: Boolean = false): List<SearchResultItem> =
        MusicApiChartsModule.fetchLiveTrendingIndia(forceRefresh)

    suspend fun fetchLiveFeaturedThisWeek(forceRefresh: Boolean = false): List<SearchResultItem> =
        MusicApiChartsModule.fetchLiveFeaturedThisWeek(forceRefresh)

    suspend fun fetchLiveStayIndie(
        forceRefresh: Boolean = false,
        excludeKeys: Set<String> = emptySet()
    ): List<SearchResultItem> = MusicApiChartsModule.fetchLiveStayIndie(forceRefresh, excludeKeys)

    suspend fun fetchLiveTrendingChart(chartId: String, forceRefresh: Boolean = false): List<SearchResultItem> =
        MusicApiChartsModule.fetchLiveTrendingChart(chartId, forceRefresh)

    suspend fun fetchLiveSearchSuggestions(rawQuery: String): List<String> =
        MusicApiChartsModule.fetchLiveSearchSuggestions(rawQuery)

    suspend fun resolveSpotifyMetadata(url: String): Pair<String, String>? =
        MusicApiLinkResolvers.resolveSpotifyMetadata(url)

    suspend fun resolveSpotifyAlbumOrPlaylistTracks(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveSpotifyAlbumOrPlaylistTracks(url)

    internal fun expandShortSpotifyUrlIfNeeded(rawUrl: String): String =
        MusicApiLinkResolvers.expandShortSpotifyUrlIfNeeded(rawUrl)

    internal fun isPlaceholderArtist(artist: String): Boolean =
        MusicApiMatchScoring.isPlaceholderArtist(artist)

    internal fun extractSpotifyArtistsFromJson(obj: org.json.JSONObject): String =
        MusicApiLinkResolvers.extractSpotifyArtistsFromJson(obj)

    internal fun extractBestSpotifyImageUrl(obj: org.json.JSONObject): String =
        MusicApiLinkResolvers.extractBestSpotifyImageUrl(obj)

    suspend fun enrichTracksWithCatalogMetadata(items: List<SearchResultItem>): List<SearchResultItem> =
        MusicApiLinkResolvers.enrichTracksWithCatalogMetadata(items)

    suspend fun resolveDeezerLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveDeezerLink(url)

    data class OEmbedMetadata(
        val title: String,
        val artist: String,
        val thumbnailUrl: String = ""
    )

    suspend fun resolveYouTubeOEmbedWithArtwork(url: String): OEmbedMetadata? =
        MusicApiLinkResolvers.resolveYouTubeOEmbedWithArtwork(url)

    suspend fun resolveYouTubeOEmbed(url: String): Pair<String, String>? {
        val meta = resolveYouTubeOEmbedWithArtwork(url) ?: return null
        return Pair(meta.title, meta.artist)
    }

    suspend fun resolveSoundCloudOEmbedWithArtwork(url: String): OEmbedMetadata? =
        MusicApiLinkResolvers.resolveSoundCloudOEmbedWithArtwork(url)

    suspend fun resolveSoundCloudOEmbed(url: String): Pair<String, String>? {
        val meta = resolveSoundCloudOEmbedWithArtwork(url) ?: return null
        return Pair(meta.title, meta.artist)
    }

    fun extractMusicServiceSlugQuery(url: String): String =
        MusicApiLinkResolvers.extractMusicServiceSlugQuery(url)

    suspend fun resolveYouTubeMusicLink(
        url: String,
        ytDlpEngineOverride: com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine? = null
    ): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveYouTubeMusicLink(url, ytDlpEngineOverride)

    suspend fun resolveSoundCloudLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveSoundCloudLink(url)

    suspend fun resolveTidalLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveTidalLink(url)

    suspend fun resolveQobuzLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveQobuzLink(url)

    suspend fun resolveAmazonMusicLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveAmazonMusicLink(url)

    suspend fun extractAmazonMusicTitleArtist(url: String): Pair<String, String>? =
        MusicApiLinkResolvers.extractAmazonMusicTitleArtist(url)


    suspend fun resolveGaanaLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveGaanaLink(url)

    suspend fun resolveMusicQueryFromLink(url: String): String =
        MusicApiLinkResolvers.resolveMusicQueryFromLink(url)

    suspend fun resolveJamendoLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveJamendoLink(url)

    suspend fun resolveBandcampLink(url: String): List<SearchResultItem> =
        MusicApiLinkResolvers.resolveBandcampLink(url)

    suspend fun queryTidalIsrcOrMetadata(isrc: String, title: String, artist: String): SearchResultItem? =
        MusicApiLinkResolvers.queryTidalIsrcOrMetadata(isrc, title, artist)

    fun decryptSaavnUrl(encryptedUrl: String): String =
        com.anuj.obsidian.data.remote.providers.JioSaavnProvider.decryptSaavnUrl(encryptedUrl)

    fun transformToFullLengthSaavnUrl(rawUrl: String): String =
        com.anuj.obsidian.data.remote.providers.JioSaavnProvider.transformToFullLengthSaavnUrl(rawUrl)

    suspend fun resolveFullLengthStreamUrlSync(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        artistId: String = "",
        trackId: String = "",
        isrc: String = "",
        providerSource: String = ""
    ): String = resolveFullLengthStreamUrl(
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artistId = artistId,
        trackId = trackId,
        isrc = isrc,
        providerSource = providerSource
    )

    fun isSafeFullLengthUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val lower = url.lowercase()
        if (lower.contains("audio-ssl.itunes.apple.com") || (lower.contains("itunes.apple.com") && lower.contains("/preview/"))) return false
        if (lower.contains("cdnt-preview.dzcdn.net") || lower.contains("e-cdn-proxy.dzcdn.net") || (lower.contains("deezer.com") && lower.contains("preview"))) return false
        if (lower.contains("p.scdn.co") || (lower.contains("spotify.com") && lower.contains("preview"))) return false
        if (lower.contains("preview.saavncdn.com")) return false
        if (lower.contains("_p.mp4") || lower.contains("_p.m4a") || lower.contains("_p.mp3")) return false
        if (lower.contains("preview") && (lower.contains(".mp3") || lower.contains(".m4a") || lower.contains(".mp4") || lower.contains(".ogg") || lower.contains(".aac"))) {
            return false
        }
        if (lower.contains("/preview/") || lower.contains("sample_") || lower.contains("/samples/") || lower.contains("snippet") || lower.contains("ringtone")) {
            return false
        }
        return true
    }

    suspend fun resolveFullLengthStreamUrl(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        artistId: String = "",
        trackId: String = "",
        isrc: String = "",
        providerSource: String = ""
    ): String = MusicApiStreamResolver.resolveFullLengthStreamUrl(
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artistId = artistId,
        trackId = trackId,
        isrc = isrc,
        providerSource = providerSource
    )

    suspend fun selectFirstWorkingStreamUrl(
        item: SearchResultItem,
        shouldContinue: () -> Boolean = { true }
    ): String =
        MusicApiStreamResolver.selectFirstWorkingStreamUrl(item, shouldContinue)

    suspend fun resolveMetadataStreamFromAlternativeProviders(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        isrc: String = ""
    ): String = MusicApiStreamResolver.resolveMetadataStreamFromAlternativeProviders(
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        isrc = isrc
    )

    @Volatile
    private var cachedEnabledExtensionIds: Set<String>? = null
    @Volatile
    private var cachedEnabledExtensionsTimestampMs: Long = 0L
    // 30s TTL: every provider toggle path calls
    // invalidateEnabledExtensionsCache() (ExtensionRegistryCoordinator), so
    // the cache only bounds how often a resolution burst re-queries Room.
    private const val ENABLED_EXTENSIONS_CACHE_TTL_MS = 30_000L

    fun invalidateEnabledExtensionsCache() {
        cachedEnabledExtensionIds = null
        cachedEnabledExtensionsTimestampMs = 0L
    }

    internal fun resolveEffectiveEnabledProviders(
        totalExtensionsInDb: Int,
        enabledInDb: Set<String>,
        singleProviderMode: Boolean,
        preferredProviderId: String,
        defaults: Set<String> = DEFAULT_ENABLED_PROVIDER_IDS
    ): Set<String> {
        val normalizedEnabled = enabledInDb.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        val normalizedPreferred = preferredProviderId.trim().lowercase()
        if (singleProviderMode && normalizedPreferred.isNotBlank()) {
            return if (normalizedPreferred in normalizedEnabled) setOf(normalizedPreferred) else emptySet()
        }
        return if (totalExtensionsInDb > 0) normalizedEnabled else defaults
    }

    private val DEFAULT_ENABLED_PROVIDER_IDS = setOf("jiosaavn", "deezer", "spotify-web", "soundcloud", "ytmusic-spotiflac")

    internal suspend fun getEnabledExtensionIds(): Set<String> {
        val now = System.currentTimeMillis()
        val cached = cachedEnabledExtensionIds
        if (cached != null && (now - cachedEnabledExtensionsTimestampMs) < ENABLED_EXTENSIONS_CACHE_TTL_MS) {
            return cached
        }
        return withContext(Dispatchers.IO) {
            try {
                val app = com.anuj.obsidian.ObsidianApplication.instance
                val db = com.anuj.obsidian.data.local.AppDatabase.getDatabase(app, com.anuj.obsidian.ObsidianApplication.applicationScope)
                var allInDb = db.extensionDao().getAllExtensionsDirect()
                if (allInDb.isEmpty()) {
                    try {
                        db.extensionDao().insertExtensions(com.anuj.obsidian.data.local.AppDatabase.DEFAULT_EXTENSIONS)
                        allInDb = db.extensionDao().getAllExtensionsDirect()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed seeding default extensions: ${e.message}")
                    }
                }
                val enabledInDb = db.extensionDao().getEnabledExtensionsDirect().map { it.id.lowercase() }.toSet()
                val prefs = app.getSharedPreferences("obsidian_audio_prefs", android.content.Context.MODE_PRIVATE)
                val singleMode = prefs.getBoolean("singleProviderMode", false)
                val preferred = prefs.getString("preferredProviderId", "")?.trim()?.lowercase().orEmpty()
                val resolved = resolveEffectiveEnabledProviders(
                    totalExtensionsInDb = allInDb.size,
                    enabledInDb = enabledInDb,
                    singleProviderMode = singleMode,
                    preferredProviderId = preferred
                )
                cachedEnabledExtensionIds = resolved
                cachedEnabledExtensionsTimestampMs = System.currentTimeMillis()
                resolved
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "getEnabledExtensionIds note: ${e.message}")
                DEFAULT_ENABLED_PROVIDER_IDS
            }
        }
    }

    fun canResolveStreamsOnDemand(enabledIds: Set<String>): Boolean =
        "jiosaavn" in enabledIds ||
            "soundcloud" in enabledIds ||
            "ytmusic-spotiflac" in enabledIds ||
            "yt-dlp" in enabledIds

    fun resolveEffectiveMetadataOnly(item: SearchResultItem, enabledIds: Set<String>): Boolean {
        if (item.hasValidStreamUrl()) return false
        return !canResolveStreamsOnDemand(enabledIds)
    }

    fun normalizeItemsPlayability(items: List<SearchResultItem>, enabledIds: Set<String>): List<SearchResultItem> {
        if (items.isEmpty()) return items
        return items.map { item ->
            val metadataOnly = resolveEffectiveMetadataOnly(item, enabledIds)
            if (item.isMetadataOnly == metadataOnly) item else item.copy(isMetadataOnly = metadataOnly)
        }
    }

    fun getDisplayNameForExtensionId(id: String): String {
        return when (id.lowercase()) {
            "jiosaavn" -> "JioSaavn"
            "deezer" -> "Deezer"
            "spotify-web" -> "Spotify Web"
            "ytmusic-spotiflac" -> "YouTube Music"
            "soundcloud" -> "SoundCloud"
            "tidal-web" -> "Tidal"
            "qobuz-web" -> "Qobuz"
            "amazon" -> "Amazon Music"
            "apple-music" -> "Apple Music"
            "bugs-music" -> "Bugs Music"
            "melon-music" -> "Melon Music"
            "genie-music" -> "Genie Music"
            else -> id
        }
    }

    suspend fun searchTracks(rawQuery: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isBlank()) return@withContext getFeaturedTracks()

        val enabledIds = getEnabledExtensionIds()
        if (enabledIds.isEmpty()) {
            Log.i(TAG, "searchTracks: 0 providers enabled, returning empty results")
            return@withContext emptyList()
        }

        val isUrlQuery = query.startsWith("http://", ignoreCase = true) ||
            query.startsWith("https://", ignoreCase = true) ||
            query.startsWith("spotify:", ignoreCase = true) ||
            query.startsWith("deezer:", ignoreCase = true)

        if (isUrlQuery) {
            if (query.contains("music.youtube.com", ignoreCase = true) ||
                query.contains("youtube.com", ignoreCase = true) ||
                query.contains("youtu.be", ignoreCase = true)
            ) {
                val ytmItems = resolveYouTubeMusicLink(query)
                Log.i(TAG, "searchTracks(YouTube link): returned ${ytmItems.size} metadata-only item(s), streamUrl=EMPTY")
                return@withContext ytmItems
            }

            val allowMetaForLinks = "jiosaavn" !in enabledIds && "soundcloud" !in enabledIds
            try {
                val extracted = SpotiFlacModule.extractLink(query)
                if (extracted.isNotEmpty()) {
                    return@withContext MusicApiProviderSearch.sanitizeSearchResults(extracted, allowMetadataOnly = allowMetaForLinks)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "SpotiFLAC link extraction error: ${e.message}")
            }

            val fallbackLinkResults = when {
                query.contains("deezer.com") || query.contains("deezer.page.link") -> resolveDeezerLink(query)
                query.contains("spotify.com") || query.contains("spotify.link") || query.contains("spoti.fi") || query.startsWith("spotify:") ->
                    resolveSpotifyAlbumOrPlaylistTracks(query)
                query.contains("soundcloud.com") -> resolveSoundCloudLink(query)
                query.contains("tidal.com") -> resolveTidalLink(query)
                query.contains("qobuz.com") -> resolveQobuzLink(query)
                query.contains("music.amazon.") || query.contains("amazon.com/music") -> resolveAmazonMusicLink(query)
                query.contains("jamendo.com") -> resolveJamendoLink(query)
                query.contains("bandcamp.com") -> resolveBandcampLink(query)
                else -> emptyList()
            }
            if (fallbackLinkResults.isNotEmpty()) {
                val resolved = SpotiFlacModule.resolveAndFilterAvailableTracks(fallbackLinkResults, keepMetadataOnly = true)
                return@withContext MusicApiProviderSearch.sanitizeSearchResults(resolved, allowMetadataOnly = allowMetaForLinks)
            }
        }

        val results = try {
            SpotiFlacModule.searchLossless(query)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "searchLossless error: ${e.message}")
            emptyList()
        }

        val allowMeta = !canResolveStreamsOnDemand(enabledIds)
        rankSearchResultsByPopularity(
            query = query,
            items = MusicApiProviderSearch.sanitizeSearchResults(results, allowMetadataOnly = allowMeta)
        )
    }

    private data class CachedUnifiedSearchEntry(
        val items: List<SearchResultItem>,
        val fetchedAtMs: Long
    )

    private const val UNIFIED_SEARCH_CACHE_TTL_MS = 90_000L
    private const val MAX_UNIFIED_SEARCH_CACHE_ENTRIES = 32
    private val unifiedSearchCacheLock = Any()
    private val unifiedSearchCache = object : LinkedHashMap<String, CachedUnifiedSearchEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedUnifiedSearchEntry>?): Boolean {
            return size > MAX_UNIFIED_SEARCH_CACHE_ENTRIES
        }
    }
    private val inFlightUnifiedSearches =
        java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<List<SearchResultItem>>>()

    fun trimUnifiedSearchCache() {
        synchronized(unifiedSearchCacheLock) {
            unifiedSearchCache.clear()
        }
    }

    /**
     * Unified multi-source concurrent search executing Auvelis catalog/stream providers AND
     * credential-free `yt-dlp` YouTube search simultaneously with independent error isolation,
     * TTL caching, single-flight deduplication, metadata normalization, intelligent duplicate
     * merging, and candidate retention.
     */
    suspend fun searchUnifiedTracks(
        rawQuery: String,
        ytDlpEngineOverride: com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine? = null,
        catalogSearchOverride: (suspend (String) -> List<SearchResultItem>)? = null,
        enabledIdsOverride: Set<String>? = null,
        onPartialResults: (suspend (List<SearchResultItem>) -> Unit)? = null
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isBlank()) return@withContext getFeaturedTracks()

        val enabledIds = enabledIdsOverride ?: getEnabledExtensionIds()
        if (enabledIds.isEmpty()) {
            Log.i(TAG, "searchUnifiedTracks: 0 providers enabled, returning empty results")
            return@withContext emptyList()
        }

        val isUrlQuery = query.startsWith("http://", ignoreCase = true) ||
            query.startsWith("https://", ignoreCase = true) ||
            query.startsWith("spotify:", ignoreCase = true) ||
            query.startsWith("deezer:", ignoreCase = true)

        if (isUrlQuery) {
            if (query.contains("music.youtube.com", ignoreCase = true) ||
                query.contains("youtube.com", ignoreCase = true) ||
                query.contains("youtu.be", ignoreCase = true)
            ) {
                return@withContext resolveYouTubeMusicLink(query, ytDlpEngineOverride)
            }
            val extracted = com.anuj.obsidian.util.runCatchingCancellable {
                SpotiFlacModule.extractLink(query).ifEmpty {
                    resolveSpotifyAlbumOrPlaylistTracks(query)
                }
            }.getOrDefault(emptyList())
            val allowMeta = !canResolveStreamsOnDemand(enabledIds)
            val sanitized = MusicApiProviderSearch.sanitizeSearchResults(extracted, allowMetadataOnly = allowMeta)
            return@withContext normalizeItemsPlayability(sanitized, enabledIds)
        }

        val useCache = ytDlpEngineOverride == null && catalogSearchOverride == null
        val cacheKey = if (useCache) {
            "${query.lowercase()}|${enabledIds.sorted().joinToString(",")}"
        } else ""

        if (useCache) {
            val nowMs = System.currentTimeMillis()
            synchronized(unifiedSearchCacheLock) {
                val cached = unifiedSearchCache[cacheKey]
                if (cached != null && (nowMs - cached.fetchedAtMs) < UNIFIED_SEARCH_CACHE_TTL_MS) {
                    return@withContext cached.items
                }
            }
            inFlightUnifiedSearches[cacheKey]?.let { existing ->
                return@withContext com.anuj.obsidian.util.runCatchingCancellable { existing.await() }.getOrDefault(emptyList())
            }
        }

        val ownDeferred = if (useCache) {
            val freshDef = kotlinx.coroutines.CompletableDeferred<List<SearchResultItem>>()
            val prior = inFlightUnifiedSearches.putIfAbsent(cacheKey, freshDef)
            if (prior != null) {
                return@withContext com.anuj.obsidian.util.runCatchingCancellable { prior.await() }.getOrDefault(emptyList())
            }
            freshDef
        } else null

        try {
            val hasCatalogProvider = enabledIds.any {
                it != "ytmusic-spotiflac" && it != "yt-dlp"
            }
            val ytEnabled = "ytmusic-spotiflac" in enabledIds || "yt-dlp" in enabledIds
            val activeYtEngine = if (ytEnabled) {
                ytDlpEngineOverride ?: run {
                    if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
                        com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(
                            com.anuj.obsidian.ObsidianApplication.instance
                        )
                    } else null
                }
            } else null

            // Adapt slow-branch timeout slightly when historical telemetry shows yt-dlp is struggling
            val ytSnap = com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker
                .getSnapshot(com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.PROVIDER_YT_DLP)
            val ytTimeoutMs = if (hasCatalogProvider && ytSnap.consecutiveFailures >= 2) 7_000L else 10_500L

            val (catalogItems, ytTracks) = supervisorScope {
                val catalogDef = async {
                    if (!hasCatalogProvider && catalogSearchOverride == null) {
                        emptyList()
                    } else {
                        val t0 = System.nanoTime()
                        com.anuj.obsidian.util.runCatchingCancellable {
                            withTimeoutOrNull(9_500L) {
                                catalogSearchOverride?.invoke(query) ?: SpotiFlacModule.searchLossless(
                                    query = query,
                                    enabledIdsOverride = enabledIds,
                                    excludeYouTubeMetadataFallback = ytEnabled
                                )
                            }.orEmpty()
                        }.onSuccess { items ->
                            val dtMs = (System.nanoTime() - t0) / 1_000_000L
                            if (items.isNotEmpty()) {
                                com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.recordSuccess(
                                    com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.PROVIDER_CATALOG,
                                    dtMs
                                )
                            }
                        }.onFailure { err ->
                            Log.w(TAG, "searchUnifiedTracks catalog branch note: ${err.message}")
                        }.getOrDefault(emptyList())
                    }
                }

                val ytDef = async {
                    if (!ytEnabled || activeYtEngine == null) {
                        emptyList()
                    } else {
                        val t0 = System.nanoTime()
                        com.anuj.obsidian.util.runCatchingCancellable {
                            withTimeoutOrNull(ytTimeoutMs) {
                                val resp = activeYtEngine.searchYouTube(query, limit = 18)
                                if (resp.ok) resp.tracks else emptyList()
                            }.orEmpty()
                        }.onSuccess { tracks ->
                            val dtMs = (System.nanoTime() - t0) / 1_000_000L
                            if (tracks.isNotEmpty()) {
                                com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.recordSuccess(
                                    com.anuj.obsidian.data.remote.unified.ProviderPerformanceTracker.PROVIDER_YT_DLP,
                                    dtMs
                                )
                            }
                        }.onFailure { err ->
                            Log.w(TAG, "searchUnifiedTracks yt-dlp branch note: ${err.message}")
                        }.getOrDefault(emptyList())
                    }
                }

                val catalogItems = catalogDef.await()
                // Progressive emit: publish catalog-only results the moment
                // they land instead of holding them hostage to the (usually
                // slower) YouTube branch; the final merge below replaces
                // them. Skipped when YouTube already finished (no flicker).
                if (onPartialResults != null && catalogItems.isNotEmpty() && !ytDef.isCompleted) {
                    val partialAllowMeta = !canResolveStreamsOnDemand(enabledIds)
                    val partial = com.anuj.obsidian.data.remote.unified.UnifiedSearchMerger.mergeResults(
                        query = query,
                        catalogItems = MusicApiProviderSearch.sanitizeSearchResults(
                            catalogItems, allowMetadataOnly = partialAllowMeta
                        ),
                        ytTracks = emptyList(),
                        enabledIds = enabledIds
                    )
                    if (partial.isNotEmpty()) {
                        try {
                            onPartialResults.invoke(partial)
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            Log.d(TAG, "searchUnifiedTracks partial emit note: ${err.message}")
                        }
                    }
                }
                catalogItems to ytDef.await()
            }

            val allowMeta = !canResolveStreamsOnDemand(enabledIds)
            val sanitizedCatalog = MusicApiProviderSearch.sanitizeSearchResults(catalogItems, allowMetadataOnly = allowMeta)
            val merged = com.anuj.obsidian.data.remote.unified.UnifiedSearchMerger.mergeResults(
                query = query,
                catalogItems = sanitizedCatalog,
                ytTracks = ytTracks,
                enabledIds = enabledIds
            )
            if (useCache && merged.isNotEmpty()) {
                synchronized(unifiedSearchCacheLock) {
                    unifiedSearchCache[cacheKey] = CachedUnifiedSearchEntry(merged, System.currentTimeMillis())
                }
            }
            ownDeferred?.complete(merged)
            merged
        } catch (t: Throwable) {
            ownDeferred?.completeExceptionally(t)
            throw t
        } finally {
            if (ownDeferred != null) {
                inFlightUnifiedSearches.remove(cacheKey, ownDeferred)
            }
        }
    }

    fun rankSearchResultsByPopularity(
        query: String,
        items: List<SearchResultItem>
    ): List<SearchResultItem> = MusicApiProviderSearch.rankSearchResultsByPopularity(query, items)

    suspend fun fetchDeezerTracks(enc: String, providerLabel: String = "Deezer"): List<SearchResultItem> =
        MusicApiProviderSearch.fetchDeezerTracks(enc, providerLabel)

    suspend fun fetchItunesSearchTracks(enc: String, providerLabel: String = "Deezer"): List<SearchResultItem> =
        MusicApiProviderSearch.fetchItunesSearchTracks(enc, providerLabel)

    suspend fun fetchSaavnTracks(enc: String): List<SearchResultItem> =
        MusicApiProviderSearch.fetchSaavnTracks(enc)

    internal suspend fun fetchJamendoTracks(enc: String): List<SearchResultItem> =
        MusicApiProviderSearch.fetchJamendoTracks(enc)

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        isrc: String = "",
        forceRefresh: Boolean = false
    ): String = MusicApiLyricsModule.fetchLyrics(title, artist, album, durationSeconds, isrc, forceRefresh)

    suspend fun discoverLyrics(
        input: com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput,
        forceRefresh: Boolean = false
    ): com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryResult =
        MusicApiLyricsModule.discoverLyrics(input, forceRefresh)

    fun lyricsPickerProviderIds(input: com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput): List<String> =
        MusicApiLyricsModule.pickerProviderIds(input)

    suspend fun discoverLyricsFromProvider(
        input: com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput,
        providerId: String
    ): com.anuj.obsidian.data.remote.lyrics.LyricsLanguageOption? =
        MusicApiLyricsModule.discoverFromProvider(input, providerId)

    suspend fun downloadAudioStream(
        title: String,
        artist: String,
        album: String,
        streamUrl: String,
        durationSeconds: Int,
        sampleRate: Int = 44100,
        bitDepth: Int = 16,
        destinationFile: File,
        estimatedTotalBytes: Long = 35 * 1024 * 1024L,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        try {
            destinationFile.parentFile?.mkdirs()
            FlacStreamBufferManager.streamAndRecoverFullAudio(
                client = client,
                streamUrl = streamUrl,
                destinationFile = destinationFile,
                trackTitle = title,
                trackArtist = artist,
                trackAlbum = album,
                durationSeconds = durationSeconds,
                sampleRate = sampleRate,
                bitDepth = bitDepth,
                channels = 2,
                onProgress = onProgress
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Audio download error: ${e.message}", e)
            null
        }
    }

    internal fun splitArtistsList(artist: String): List<String> =
        MusicApiMatchScoring.splitArtistsList(artist)

    fun generateSingerFingerprint(artist: String): String =
        MusicApiMatchScoring.generateSingerFingerprint(artist)

    fun calculateTrackTitleMatchScore(reqTitle: String, candTitle: String): Double =
        MusicApiMatchScoring.calculateTrackTitleMatchScore(reqTitle, candTitle)

    fun matchArtistsWithSingerId(
        reqArtist: String,
        reqArtistId: String,
        candArtist: String,
        candArtistId: String
    ): Double = MusicApiMatchScoring.matchArtistsWithSingerId(reqArtist, reqArtistId, candArtist, candArtistId)
}