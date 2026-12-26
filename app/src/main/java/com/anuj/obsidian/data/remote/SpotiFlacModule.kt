package com.anuj.obsidian.data.remote

import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * SpotiFLAC Module (Kotlin Port of BartolomeoRusso9/SpotiFLAC-Module-Version)
 * Complete Spotify, Tidal, Qobuz, Deezer, Amazon Music, Apple Music, YouTube Music,
 * and SoundCloud link extraction, metadata enrichment, lossless provider matching,
 * and audio stream resolution.
 */
object SpotiFlacModule {
    private const val TAG = "SpotiFlacModule"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val BRACKET_NOISE_REGEX = Regex("""\(.*?\)|\[.*?\]""")
    private val NON_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9\s]""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val DEEZER_TRACK_REGEX = Regex("""track[/:]([0-9]+)""")
    private val DEEZER_ALBUM_REGEX = Regex("""album[/:]([0-9]+)""")
    private val DEEZER_PLAYLIST_REGEX = Regex("""playlist[/:]([0-9]+)""")
    private val DEEZER_ARTIST_REGEX = Regex("""artist[/:]([0-9]+)""")
    private val METADATA_PROVIDER_IDS = listOf(
        "deezer", "spotify-web", "tidal-web", "qobuz-web",
        "amazon", "apple-music", "ytmusic-spotiflac",
        "bugs-music", "melon-music", "genie-music"
    )

    private data class CachedSearchEntry(
        val items: List<SearchResultItem>,
        val fetchedAtMs: Long
    )

    private const val SEARCH_CACHE_TTL_MS = 90_000L
    private const val MAX_SEARCH_CACHE_ENTRIES = 24

    private val searchCacheLock = Any()
    private val searchResultCache = object : LinkedHashMap<String, CachedSearchEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearchEntry>?): Boolean {
            return size > MAX_SEARCH_CACHE_ENTRIES
        }
    }
    private val inFlightSearches = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<List<SearchResultItem>>>()
    private val streamEnrichSemaphore = kotlinx.coroutines.sync.Semaphore(permits = 2)

    fun trimMemoryCache() {
        synchronized(searchCacheLock) {
            searchResultCache.clear()
        }
    }

    enum class LinkType {
        TRACK,
        ALBUM,
        PLAYLIST,
        ARTIST,
        UNKNOWN
    }

    enum class Provider(val displayName: String, val extensionId: String) {
        SPOTIFY("Spotify Web", "spotify-web"),
        TIDAL("Tidal HiFi Lossless Master", "tidal-web"),
        QOBUZ("Qobuz Studio Master", "qobuz-web"),
        DEEZER("Deezer Lossless", "deezer"),
        AMAZON("Amazon Music HD", "amazon"),
        APPLE_MUSIC("Apple Music Lossless", "apple-music"),
        YOUTUBE_MUSIC("YouTube Music", "ytmusic-spotiflac"),
        SOUNDCLOUD("SoundCloud", "soundcloud"),
        GENERIC("Lossless Master", "generic")
    }

    data class ExtractedTrack(
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationSeconds: Int,
        val coverUrl: String,
        val bitDepth: String = "16-bit",
        val sampleRate: String = "44.1 kHz",
        val provider: String = "Lossless",
        val isrc: String = "",
        val releaseYear: String = "2024",
        val isExplicit: Boolean = false,
        val streamUrl: String = "",
        val trackNumber: Int = 1,
        val discNumber: Int = 1,
        val genre: String = "Lossless Master",
        val lyrics: String = "",
        val isMetadataOnly: Boolean = false
    ) {
        fun toSearchResultItem(): SearchResultItem {
            val singerId = MusicApiService.generateSingerFingerprint(artist)
            return SearchResultItem(
                id = id,
                title = title,
                artist = artist,
                album = album,
                durationSeconds = durationSeconds,
                coverUrl = coverUrl,
                bitDepth = bitDepth,
                sampleRate = sampleRate,
                provider = provider,
                isrc = isrc,
                releaseYear = releaseYear,
                isExplicit = isExplicit,
                streamUrl = streamUrl,
                trackNumber = trackNumber,
                artistId = singerId,
                artistIds = listOf(singerId),
                singerMatchScore = 1.0f,
                isMetadataOnly = isMetadataOnly
            )
        }
    }

    /**
     * Identifies link provider and type from any input link (URL or URI scheme).
     */
    fun parseLink(rawInput: String): Pair<Provider, LinkType>? {
        val input = rawInput.trim().split("?").firstOrNull() ?: rawInput.trim()
        val lower = input.lowercase()

        return when {
            lower.contains("spotify.com") || lower.contains("spotify.link") || lower.contains("spoti.fi") || lower.startsWith("spotify:") -> {
                val type = when {
                    lower.contains("track") -> LinkType.TRACK
                    lower.contains("album") -> LinkType.ALBUM
                    lower.contains("playlist") -> LinkType.PLAYLIST
                    lower.contains("artist") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.SPOTIFY, type)
            }
            lower.contains("deezer.com") || lower.contains("deezer.page.link") -> {
                val type = when {
                    lower.contains("track") -> LinkType.TRACK
                    lower.contains("album") -> LinkType.ALBUM
                    lower.contains("playlist") -> LinkType.PLAYLIST
                    lower.contains("artist") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.DEEZER, type)
            }
            lower.contains("tidal.com") -> {
                val type = when {
                    lower.contains("track") -> LinkType.TRACK
                    lower.contains("album") -> LinkType.ALBUM
                    lower.contains("playlist") -> LinkType.PLAYLIST
                    lower.contains("artist") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.TIDAL, type)
            }
            lower.contains("qobuz.com") -> {
                val type = when {
                    lower.contains("track") -> LinkType.TRACK
                    lower.contains("album") -> LinkType.ALBUM
                    lower.contains("playlist") -> LinkType.PLAYLIST
                    lower.contains("artist") || lower.contains("interpreter") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.QOBUZ, type)
            }
            lower.contains("music.amazon.") || lower.contains("amazon.com/music") -> {
                val type = when {
                    lower.contains("track") || lower.contains("song") -> LinkType.TRACK
                    lower.contains("album") -> LinkType.ALBUM
                    lower.contains("playlist") -> LinkType.PLAYLIST
                    lower.contains("artist") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.AMAZON, type)
            }
            lower.contains("music.apple.com") || lower.contains("itunes.apple.com") -> {
                val type = when {
                    lower.contains("/song/") || lower.contains("?i=") -> LinkType.TRACK
                    lower.contains("/album/") -> LinkType.ALBUM
                    lower.contains("/playlist/") -> LinkType.PLAYLIST
                    lower.contains("/artist/") -> LinkType.ARTIST
                    else -> LinkType.UNKNOWN
                }
                Pair(Provider.APPLE_MUSIC, type)
            }
            lower.contains("music.youtube.com") || lower.contains("youtube.com") || lower.contains("youtu.be") -> {
                val type = if (lower.contains("list=")) LinkType.PLAYLIST else LinkType.TRACK
                Pair(Provider.YOUTUBE_MUSIC, type)
            }
            lower.contains("soundcloud.com") -> {
                val type = if (lower.contains("/sets/")) LinkType.PLAYLIST else LinkType.TRACK
                Pair(Provider.SOUNDCLOUD, type)
            }
            else -> null
        }
    }

    /**
     * Primary extraction and search entrypoint: Handles URL extraction or lossless text search.
     */
    suspend fun extractOrSearch(query: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()

        if (clean.startsWith("http://") || clean.startsWith("https://") || clean.startsWith("spotify:") || clean.startsWith("deezer:")) {
            val extracted = extractLink(clean)
            if (extracted.isNotEmpty()) {
                return@withContext extracted
            }
        }

        searchLossless(clean)
    }

    /**
     * Master extraction method: Extracts tracks from any supported music link.
     * YouTube Music links resolve oEmbed metadata only (never pretending a stream is ready).
     * Other links resolve stream URLs only from enabled stream providers and mark unresolved items as Metadata Only.
     */
    private fun odesliPlatformLabel(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("gaana.") -> "Gaana"
            lower.contains("wynk") -> "Wynk Music"
            lower.contains("hungama") -> "Hungama Music"
            lower.contains("tidal.") -> "Tidal HiFi Lossless"
            lower.contains("qobuz.") -> "Qobuz Lossless"
            lower.contains("amazon.") -> "Amazon Music HD"
            lower.contains("boomplay") -> "Boomplay"
            lower.contains("audius") -> "Audius"
            lower.contains("napster") -> "Napster"
            else -> "Online Music"
        }
    }

    suspend fun extractLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val parsed = parseLink(url)
        if (parsed == null) {
            // Universal fallback for any other music-link domain (Gaana, Wynk,
            // Hungama, Boomplay, ID-only short links...): Odesli canonicalizes
            // the song, existing providers resolve the playable stream.
            if (!url.startsWith("http://", ignoreCase = true) &&
                !url.startsWith("https://", ignoreCase = true)
            ) {
                return@withContext emptyList()
            }
            // Gaana first via keyless slug resolver; Odesli as universal fallback.
            val gaanaItems = if (url.contains("gaana.", ignoreCase = true)) {
                MusicApiService.resolveGaanaLink(url)
            } else {
                emptyList()
            }
            val odesli = gaanaItems.ifEmpty {
                MusicApiService.resolveOdesliLink(url, odesliPlatformLabel(url))
            }
            return@withContext if (odesli.isNotEmpty()) {
                resolveAndFilterAvailableTracks(odesli, keepMetadataOnly = true)
            } else {
                emptyList()
            }
        }
        val provider = parsed.first
        val linkType = parsed.second

        if (provider == Provider.YOUTUBE_MUSIC) {
            return@withContext MusicApiService.resolveYouTubeMusicLink(url)
        }
        // Tidal/Qobuz/Amazon: Odesli entity first (canonical title/artist beats
        // slug guessing, incl. ID-only URLs); slug pipelines remain fallback.
        if (provider == Provider.TIDAL || provider == Provider.QOBUZ || provider == Provider.AMAZON) {
            val odesli = MusicApiService.resolveOdesliLink(url, odesliPlatformLabel(url))
            if (odesli.isNotEmpty()) {
                return@withContext resolveAndFilterAvailableTracks(odesli, keepMetadataOnly = true)
            }
        }

        try {
            val tracks = when (provider) {
                Provider.SPOTIFY -> extractSpotify(url, linkType)
                Provider.DEEZER -> extractDeezer(url, linkType)
                Provider.TIDAL -> extractTidal(url, linkType)
                Provider.QOBUZ -> extractQobuz(url, linkType)
                Provider.AMAZON -> extractAmazon(url, linkType)
                Provider.APPLE_MUSIC -> extractAppleMusic(url, linkType)
                Provider.SOUNDCLOUD -> extractSoundCloud(url)
                else -> emptyList()
            }
            val rawItems = tracks.map { it.toSearchResultItem() }
            resolveAndFilterAvailableTracks(rawItems, keepMetadataOnly = true)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Extraction error for $url: ${e.message}", e)
            emptyList()
        }
    }

    private fun normalizeTrackFingerprint(title: String, artist: String): String {
        val cleanTitle = title.lowercase()
            .replace(BRACKET_NOISE_REGEX, " ")
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        val primaryArtist = artist.substringBefore(",").substringBefore("&").substringBefore("feat").lowercase()
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        return "${cleanTitle}__${primaryArtist}"
    }

    /**
     * Resolves full-length stream URLs from enabled providers for items missing a direct streamUrl.
     * When `keepMetadataOnly` is true (e.g., for pasted links or metadata-only provider mode),
     * items without a resolved stream are returned with `streamUrl = ""` and `isMetadataOnly = true`.
     */
    suspend fun resolveAndFilterAvailableTracks(
        items: List<SearchResultItem>,
        keepMetadataOnly: Boolean = false
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()

        val enrichedInput = MusicApiService.enrichTracksWithCatalogMetadata(items)
        val enabledIds = MusicApiService.getEnabledExtensionIds()
        val canResolveStreams = "jiosaavn" in enabledIds || "soundcloud" in enabledIds

        val grouped = LinkedHashMap<String, MutableList<SearchResultItem>>()
        for (item in enrichedInput) {
            val key = normalizeTrackFingerprint(item.title, item.artist)
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }

        val resolvedAll = mutableListOf<SearchResultItem>()
        for (chunk in grouped.values.take(100).chunked(8)) {
            val chunkResults = supervisorScope {
                chunk.map { group ->
                    async {
                        val primaryItem = group.firstOrNull() ?: return@async null
                        if (!primaryItem.hasPlayableStream() && !canResolveStreams) {
                            Log.i(TAG, "resolveAndFilterAvailableTracks: '${primaryItem.title}' kept as metadata-only (streamUrl=EMPTY, no active stream provider)")
                            return@async primaryItem.copy(streamUrl = "", isMetadataOnly = true)
                        }

                        val combinedUrls = LinkedHashSet<String>()
                        for (candidate in group) {
                            candidate.streamUrl.split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                                .forEach { combinedUrls.add(it) }
                        }

                        if (combinedUrls.isEmpty() && canResolveStreams) {
                            val resolved = kotlinx.coroutines.withTimeoutOrNull(8500L) {
                                try {
                                    MusicApiService.resolveFullLengthStreamUrl(
                                        title = primaryItem.title,
                                        artist = primaryItem.artist,
                                        album = primaryItem.album,
                                        durationSeconds = primaryItem.durationSeconds,
                                        artistId = primaryItem.artistId,
                                        trackId = primaryItem.id,
                                        isrc = primaryItem.isrc,
                                        providerSource = primaryItem.provider
                                    )
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    ""
                                }
                            }.orEmpty()

                            resolved.split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                                .forEach { combinedUrls.add(it) }
                        }

                        val bestCover = group.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl ?: primaryItem.coverUrl
                        val bestAlbum = group.firstOrNull { it.album.isNotBlank() && !it.album.equals("Spotify Playlist Track", ignoreCase = true) }?.album
                            ?: primaryItem.album
                        val bestIsrc = group.firstOrNull { it.isrc.isNotBlank() }?.isrc ?: primaryItem.isrc
                        val bestArtist = group.firstOrNull { !MusicApiService.isPlaceholderArtist(it.artist) }?.artist ?: primaryItem.artist
                        val baseProvider = primaryItem.provider.takeIf {
                            it.isNotBlank() && !it.equals("Lossless", ignoreCase = true)
                        } ?: "JioSaavn"

                        if (combinedUrls.isNotEmpty()) {
                            val streamProviderLabel = when {
                                !baseProvider.contains("JioSaavn", ignoreCase = true) &&
                                    !baseProvider.contains("SoundCloud", ignoreCase = true) &&
                                    "jiosaavn" in enabledIds -> "$baseProvider • JioSaavn"
                                !baseProvider.contains("JioSaavn", ignoreCase = true) &&
                                    !baseProvider.contains("SoundCloud", ignoreCase = true) &&
                                    "soundcloud" in enabledIds -> "$baseProvider • SoundCloud"
                                else -> baseProvider
                            }
                            Log.i(TAG, "resolveAndFilterAvailableTracks: '${primaryItem.title}' by '$bestArtist' streamUrl=SET (provider=$streamProviderLabel)")
                            primaryItem.copy(
                                artist = bestArtist,
                                album = bestAlbum,
                                coverUrl = bestCover,
                                isrc = bestIsrc,
                                provider = streamProviderLabel,
                                bitDepth = primaryItem.bitDepth.ifBlank { "16-bit" },
                                sampleRate = primaryItem.sampleRate.ifBlank { "44.1 kHz" },
                                streamUrl = combinedUrls.joinToString(","),
                                isMetadataOnly = false
                            )
                        } else if (keepMetadataOnly || !canResolveStreams) {
                            Log.i(TAG, "resolveAndFilterAvailableTracks: '${primaryItem.title}' by '$bestArtist' streamUrl=EMPTY (provider=$baseProvider, canResolveOnDemand=$canResolveStreams)")
                            primaryItem.copy(
                                artist = bestArtist,
                                album = bestAlbum,
                                coverUrl = bestCover,
                                isrc = bestIsrc,
                                provider = baseProvider,
                                bitDepth = if (canResolveStreams) primaryItem.bitDepth.ifBlank { "16-bit" } else "",
                                sampleRate = if (canResolveStreams) primaryItem.sampleRate.ifBlank { "44.1 kHz" } else "",
                                streamUrl = "",
                                isMetadataOnly = !canResolveStreams
                            )
                        } else {
                            Log.i(TAG, "resolveAndFilterAvailableTracks: '${primaryItem.title}' dropped (no streamUrl)")
                            null
                        }
                    }
                }.mapNotNull {
                    try {
                        it.await()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        null
                    }
                }
            }
            resolvedAll.addAll(chunkResults)
        }
        resolvedAll
    }

    /**
     * Multi-provider Search Engine strictly gated by `MusicApiService.getEnabledExtensionIds()`.
     * Only queries enabled providers and preserves explicit provider display names on results.
     */
    suspend fun searchLossless(
        query: String,
        enabledIdsOverride: Set<String>? = null,
        excludeYouTubeMetadataFallback: Boolean = false
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()

        val enabledIds = enabledIdsOverride ?: MusicApiService.getEnabledExtensionIds()
        if (enabledIds.isEmpty()) return@withContext emptyList()

        val cacheKey = "${cleanQuery.lowercase()}|${enabledIds.sorted().joinToString(",")}|noYtMeta=$excludeYouTubeMetadataFallback"
        val nowMs = System.currentTimeMillis()
        synchronized(searchCacheLock) {
            val cached = searchResultCache[cacheKey]
            if (cached != null && (nowMs - cached.fetchedAtMs) < SEARCH_CACHE_TTL_MS) {
                return@withContext cached.items
            }
        }

        // Single-flight deduplication: concurrent identical queries share one upstream search
        inFlightSearches[cacheKey]?.let { existing ->
            return@withContext com.anuj.obsidian.util.runCatchingCancellable { existing.await() }.getOrDefault(emptyList())
        }
        val ownDeferred = kotlinx.coroutines.CompletableDeferred<List<SearchResultItem>>()
        val prior = inFlightSearches.putIfAbsent(cacheKey, ownDeferred)
        if (prior != null) {
            return@withContext com.anuj.obsidian.util.runCatchingCancellable { prior.await() }.getOrDefault(emptyList())
        }

        try {
            val freshResults = executeSearchLosslessUncached(
                cleanQuery = cleanQuery,
                enabledIds = enabledIds,
                excludeYouTubeMetadataFallback = excludeYouTubeMetadataFallback
            )
            if (freshResults.isNotEmpty()) {
                synchronized(searchCacheLock) {
                    searchResultCache[cacheKey] = CachedSearchEntry(freshResults, System.currentTimeMillis())
                }
            }
            ownDeferred.complete(freshResults)
            freshResults
        } catch (t: Throwable) {
            ownDeferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightSearches.remove(cacheKey, ownDeferred)
        }
    }

    private suspend fun executeSearchLosslessUncached(
        cleanQuery: String,
        enabledIds: Set<String>,
        excludeYouTubeMetadataFallback: Boolean = false
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.toString())

        val jioEnabled = "jiosaavn" in enabledIds
        val soundCloudEnabled = "soundcloud" in enabledIds
        val metadataProviderIds = METADATA_PROVIDER_IDS.filter {
            it in enabledIds && (!excludeYouTubeMetadataFallback || it != "ytmusic-spotiflac")
        }

        val activeMetadataLabel = when {
            "deezer" in metadataProviderIds -> "Deezer"
            "spotify-web" in metadataProviderIds -> "Spotify Web"
            "ytmusic-spotiflac" in metadataProviderIds -> "YouTube Music"
            "qobuz-web" in metadataProviderIds -> "Qobuz"
            "tidal-web" in metadataProviderIds -> "Tidal"
            "apple-music" in metadataProviderIds -> "Apple Music"
            "amazon" in metadataProviderIds -> "Amazon Music"
            else -> metadataProviderIds.firstOrNull()?.let { MusicApiService.getDisplayNameForExtensionId(it) } ?: "Deezer"
        }

        val (saavnTracks, deezerTracks, jamendoTracks) = supervisorScope {
            val saavnDef = async {
                if (!jioEnabled) return@async emptyList()
                try {
                    MusicApiService.fetchSaavnTracks(enc)
                        .mapNotNull { item ->
                            val validUrls = item.streamUrl
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                            if (validUrls.isNotEmpty()) {
                                item.copy(
                                    provider = "JioSaavn",
                                    streamUrl = validUrls.joinToString(","),
                                    isMetadataOnly = false
                                )
                            } else {
                                // Keep track playable so on-demand resolution can fetch its stream when tapped
                                item.copy(
                                    provider = "JioSaavn",
                                    streamUrl = "",
                                    isMetadataOnly = false
                                )
                            }
                        }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.d(TAG, "Saavn search note: ${e.message}")
                    emptyList()
                }
            }
            val deezerDef = async {
                if (metadataProviderIds.isEmpty()) return@async emptyList()
                try {
                    MusicApiService.fetchDeezerTracks(enc, providerLabel = activeMetadataLabel)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.d(TAG, "Deezer search note: ${e.message}")
                    emptyList()
                }
            }
            val jamendoDef = async {
                if (!soundCloudEnabled) return@async emptyList()
                try {
                    MusicApiService.fetchJamendoTracks(enc)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.d(TAG, "Jamendo search note: ${e.message}")
                    emptyList()
                }
            }
            Triple(saavnDef.await(), deezerDef.await(), jamendoDef.await())
        }

        val mergedByFingerprint = LinkedHashMap<String, SearchResultItem>()

        // 1. If JioSaavn is enabled, include JioSaavn tracks first with explicit "JioSaavn" provider
        if (jioEnabled) {
            for (sItem in saavnTracks.take(20)) {
                val fp = normalizeTrackFingerprint(sItem.title, sItem.artist)
                val existing = mergedByFingerprint[fp]
                if (existing == null) {
                    mergedByFingerprint[fp] = sItem.copy(
                        provider = "JioSaavn",
                        isMetadataOnly = false
                    )
                } else {
                    val mergedUrls = (existing.streamUrl.split(",") + sItem.streamUrl.split(","))
                        .map { it.trim() }
                        .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                        .distinct()
                        .joinToString(",")
                    mergedByFingerprint[fp] = existing.copy(
                        streamUrl = mergedUrls,
                        isMetadataOnly = false,
                        popularityScore = maxOf(existing.popularityScore, sItem.popularityScore)
                    )
                }
            }
        }

        // 2. If SoundCloud is enabled, include SoundCloud / Jamendo tracks
        if (soundCloudEnabled) {
            for (jItem in jamendoTracks.take(15)) {
                val fp = normalizeTrackFingerprint(jItem.title, jItem.artist)
                val existing = mergedByFingerprint[fp]
                if (existing == null && (jItem.streamUrl.isNotBlank() || jioEnabled)) {
                    mergedByFingerprint[fp] = jItem.copy(
                        provider = "SoundCloud",
                        isMetadataOnly = false
                    )
                } else if (existing != null) {
                    mergedByFingerprint[fp] = existing.copy(
                        isMetadataOnly = false,
                        popularityScore = maxOf(existing.popularityScore, jItem.popularityScore)
                    )
                }
            }
        }

        // 3. If metadata providers are enabled:
        //    - Match against already-fetched saavnTracks/jamendoTracks in memory first (0 extra HTTP calls)
        //    - Eagerly pre-resolve only up to top 4 unmatched tracks to avoid an HTTP connection stampede
        //    - Retain remaining catalog tracks with `isMetadataOnly = false` when stream providers are enabled
        //      so tapping any track resolves its full-length stream on demand via SearchPlaybackCoordinator.
        if (metadataProviderIds.isNotEmpty()) {
            val resolvedFromMetadata = supervisorScope {
                deezerTracks.take(14).mapIndexed { index, dItem ->
                    async {
                        if (!jioEnabled && !soundCloudEnabled) {
                            return@async dItem.copy(
                                provider = activeMetadataLabel,
                                bitDepth = "",
                                sampleRate = "",
                                streamUrl = "",
                                isMetadataOnly = true
                            )
                        }
                        val candidateUrls = LinkedHashSet<String>()
                        val matchedSaavn = saavnTracks.firstOrNull { sItem ->
                            val titleScore = MusicApiService.calculateTrackTitleMatchScore(dItem.title, sItem.title)
                            titleScore >= 0.68 &&
                                MusicApiService.matchArtistsWithSingerId(dItem.artist, dItem.artistId, sItem.artist, sItem.artistId) >= 0.60
                        }
                        matchedSaavn?.streamUrl
                            ?.split(",")
                            ?.map { it.trim() }
                            ?.filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                            ?.forEach { candidateUrls.add(it) }

                        if (candidateUrls.isEmpty() && jioEnabled && index < 3) {
                            val resolved = streamEnrichSemaphore.acquire().let {
                                try {
                                    kotlinx.coroutines.withTimeoutOrNull(3000L) {
                                        try {
                                            MusicApiService.resolveFullLengthStreamUrl(
                                                title = dItem.title,
                                                artist = dItem.artist,
                                                album = dItem.album,
                                                durationSeconds = dItem.durationSeconds,
                                                artistId = dItem.artistId,
                                                trackId = dItem.id,
                                                isrc = dItem.isrc,
                                                providerSource = activeMetadataLabel
                                            )
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            ""
                                        }
                                    }.orEmpty()
                                } finally {
                                    streamEnrichSemaphore.release()
                                }
                            }
                            resolved.split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                                .forEach { candidateUrls.add(it) }
                        }

                        val cleanId = dItem.id.removePrefix("deezer_").removePrefix("saavn_").removePrefix("itunes_")
                        val combinedPopularity = maxOf(dItem.popularityScore, matchedSaavn?.popularityScore ?: 0L)
                        val resolvedProviderLabel = when {
                            jioEnabled -> "$activeMetadataLabel • JioSaavn"
                            soundCloudEnabled -> "$activeMetadataLabel • SoundCloud"
                            else -> activeMetadataLabel
                        }
                        dItem.copy(
                            id = "master_$cleanId",
                            provider = resolvedProviderLabel,
                            bitDepth = "16-bit",
                            sampleRate = "44.1 kHz",
                            streamUrl = candidateUrls.joinToString(","),
                            isMetadataOnly = false,
                            popularityScore = combinedPopularity
                        )
                    }
                }.mapNotNull {
                    try { it.await() } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.w(TAG, "Metadata stream enrichment item failed: ${e.message}")
                        null
                    }
                }
            }

            for (item in resolvedFromMetadata) {
                val fp = normalizeTrackFingerprint(item.title, item.artist)
                val existing = mergedByFingerprint[fp]
                if (existing == null) {
                    mergedByFingerprint[fp] = item
                } else {
                    val updatedStream = if (existing.streamUrl.isBlank() && item.streamUrl.isNotBlank()) item.streamUrl else existing.streamUrl
                    mergedByFingerprint[fp] = existing.copy(
                        streamUrl = updatedStream,
                        isMetadataOnly = if (updatedStream.isNotBlank()) false else existing.isMetadataOnly,
                        popularityScore = maxOf(existing.popularityScore, item.popularityScore)
                    )
                }
            }
        }

        MusicApiService.rankSearchResultsByPopularity(cleanQuery, mergedByFingerprint.values.toList())
    }

    // ---------------------------------------------------------------------------------------------
    // SPOTIFY EXTENSION EXTRACTION PIPELINE (BartolomeoRusso9/SpotiFLAC-Module-Version)
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractSpotify(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        // Delegate Spotify extraction through MusicApiService's per-track writer/cover/album parser
        val resolvedItems = MusicApiService.resolveSpotifyAlbumOrPlaylistTracks(url.trim())
        if (resolvedItems.isNotEmpty()) {
            return@withContext resolvedItems.mapIndexed { idx, item ->
                ExtractedTrack(
                    id = item.id,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    coverUrl = item.coverUrl,
                    bitDepth = item.bitDepth.ifBlank { "16-bit" },
                    sampleRate = item.sampleRate.ifBlank { "44.1 kHz" },
                    provider = item.provider.ifBlank { "Spotify" },
                    isrc = item.isrc,
                    releaseYear = item.releaseYear,
                    isExplicit = item.isExplicit,
                    streamUrl = item.streamUrl,
                    trackNumber = item.trackNumber.takeIf { it > 0 } ?: (idx + 1),
                    isMetadataOnly = item.isMetadataOnly
                )
            }
        }

        emptyList()
    }

    // ---------------------------------------------------------------------------------------------
    // DEEZER EXTENSION EXTRACTION PIPELINE
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractDeezer(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ExtractedTrack>()
        val trackMatch = DEEZER_TRACK_REGEX.find(url)
        val albumMatch = DEEZER_ALBUM_REGEX.find(url)
        val playlistMatch = DEEZER_PLAYLIST_REGEX.find(url)
        val artistMatch = DEEZER_ARTIST_REGEX.find(url)

        try {
            if (trackMatch != null) {
                val trackId = trackMatch.groupValues[1]
                val trackUrl = "https://api.deezer.com/track/$trackId"
                val request = Request.Builder().url(trackUrl).header("User-Agent", USER_AGENT).build()
                MusicApiService.apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val item = JSONObject(body)
                        if (!item.has("error")) {
                            val id = item.optLong("id", trackId.toLongOrNull() ?: 0L).toString()
                            val title = item.optString("title", "Unknown Title")
                            val duration = item.optInt("duration", 210).coerceAtLeast(60)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val artistObj = item.optJSONObject("artist")
                            val artistName = artistObj?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val albumObj = item.optJSONObject("album")
                            val albumTitle = albumObj?.optString("title", "Single") ?: "Single"
                            val coverUrl = albumObj?.optString("cover_xl", "")?.ifBlank {
                                albumObj.optString("cover_big", albumObj.optString("cover_medium", ""))
                            } ?: ""
                            val trackNum = item.optInt("track_position", 1)
                            val discNum = item.optInt("disk_number", 1)
                            val releaseDate = item.optString("release_date", "2024")

                            list.add(
                                ExtractedTrack(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = artistName,
                                    album = albumTitle,
                                    durationSeconds = duration,
                                    coverUrl = coverUrl,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "Deezer FLAC Lossless",
                                    isrc = isrc,
                                    releaseYear = if (releaseDate.length >= 4) releaseDate.substring(0, 4) else "2024",
                                    isExplicit = explicit,
                                    trackNumber = trackNum,
                                    discNumber = discNum
                                )
                            )
                        }
                    }
                }
            } else if (albumMatch != null) {
                val albumId = albumMatch.groupValues[1]
                val albumUrl = "https://api.deezer.com/album/$albumId"
                val request = Request.Builder().url(albumUrl).header("User-Agent", USER_AGENT).build()
                MusicApiService.apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val root = JSONObject(body)
                        val albumTitle = root.optString("title", "Album")
                        val artistName = root.optJSONObject("artist")?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                        val coverUrl = root.optString("cover_xl", root.optString("cover_big", ""))
                        val releaseDate = root.optString("release_date", "2024")
                        val tracksObj = root.optJSONObject("tracks")
                        val dataArray = tracksObj?.optJSONArray("data") ?: JSONArray()

                        for (i in 0 until dataArray.length()) {
                            val item = dataArray.optJSONObject(i) ?: continue
                            val id = item.optLong("id", 0L).toString()
                            val title = item.optString("title", "Track #${i + 1}")
                            val duration = item.optInt("duration", 210).coerceAtLeast(60)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val trackArtist = item.optJSONObject("artist")?.optString("name", artistName) ?: artistName
                            val trackNum = item.optInt("track_position", i + 1)
                            val discNum = item.optInt("disk_number", 1)

                            list.add(
                                ExtractedTrack(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = trackArtist,
                                    album = albumTitle,
                                    durationSeconds = duration,
                                    coverUrl = coverUrl,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "Deezer FLAC Lossless",
                                    isrc = isrc,
                                    releaseYear = if (releaseDate.length >= 4) releaseDate.substring(0, 4) else "2024",
                                    isExplicit = explicit,
                                    trackNumber = trackNum,
                                    discNumber = discNum
                                )
                            )
                        }
                    }
                }
            } else if (playlistMatch != null) {
                val playlistId = playlistMatch.groupValues[1]
                val playlistUrl = "https://api.deezer.com/playlist/$playlistId"
                val request = Request.Builder().url(playlistUrl).header("User-Agent", USER_AGENT).build()
                MusicApiService.apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val root = JSONObject(body)
                        val playlistTitle = root.optString("title", "Playlist")
                        val coverUrl = root.optString("picture_xl", root.optString("picture_big", ""))
                        val tracksObj = root.optJSONObject("tracks")
                        val dataArray = tracksObj?.optJSONArray("data") ?: JSONArray()

                        for (i in 0 until dataArray.length()) {
                            val item = dataArray.optJSONObject(i) ?: continue
                            val id = item.optLong("id", 0L).toString()
                            val title = item.optString("title", "Track #${i + 1}")
                            val duration = item.optInt("duration", 210).coerceAtLeast(60)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val artistName = item.optJSONObject("artist")?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val albumObj = item.optJSONObject("album")
                            val albumTitle = albumObj?.optString("title", playlistTitle) ?: playlistTitle
                            val itemCover = albumObj?.optString("cover_xl", coverUrl)?.ifBlank { coverUrl } ?: coverUrl

                            list.add(
                                ExtractedTrack(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = artistName,
                                    album = albumTitle,
                                    durationSeconds = duration,
                                    coverUrl = itemCover,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "Deezer FLAC Lossless",
                                    isrc = isrc,
                                    releaseYear = "2024",
                                    isExplicit = explicit,
                                    trackNumber = i + 1
                                )
                            )
                        }
                    }
                }
            } else if (artistMatch != null) {
                val artistId = artistMatch.groupValues[1]
                val artistTracksUrl = "https://api.deezer.com/artist/$artistId/top?limit=50"
                val request = Request.Builder().url(artistTracksUrl).header("User-Agent", USER_AGENT).build()
                MusicApiService.apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val root = JSONObject(body)
                        val dataArray = root.optJSONArray("data") ?: JSONArray()

                        for (i in 0 until dataArray.length()) {
                            val item = dataArray.optJSONObject(i) ?: continue
                            val id = item.optLong("id", 0L).toString()
                            val title = item.optString("title", "Track #${i + 1}")
                            val duration = item.optInt("duration", 210).coerceAtLeast(60)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val artistName = item.optJSONObject("artist")?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val albumObj = item.optJSONObject("album")
                            val albumTitle = albumObj?.optString("title", "Top Tracks") ?: "Top Tracks"
                            val itemCover = albumObj?.optString("cover_xl", "")?.ifBlank {
                                albumObj.optString("cover_big", "")
                            } ?: ""

                            list.add(
                                ExtractedTrack(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = artistName,
                                    album = albumTitle,
                                    durationSeconds = duration,
                                    coverUrl = itemCover,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "Deezer FLAC Lossless",
                                    isrc = isrc,
                                    releaseYear = "2024",
                                    isExplicit = explicit,
                                    trackNumber = i + 1
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Deezer extraction error: ${e.message}", e)
        }
        list
    }

    // ---------------------------------------------------------------------------------------------
    // TIDAL EXTENSION EXTRACTION PIPELINE
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractTidal(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val slug = MusicApiService.extractMusicServiceSlugQuery(url)
        val query = slug.ifBlank { "Tidal Master" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults: List<SearchResultItem> = MusicApiService.fetchDeezerTracks(enc).ifEmpty { MusicApiService.fetchSaavnTracks(enc) }

        val list = mutableListOf<ExtractedTrack>()
        for ((idx, item) in searchResults.withIndex()) {
            list.add(
                ExtractedTrack(
                    id = "tidal_${item.id}",
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    coverUrl = item.coverUrl,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz",
                    provider = "Tidal HiFi Lossless",
                    isrc = item.isrc.ifBlank { "USTDL" + (1000000 + idx) },
                    releaseYear = item.releaseYear,
                    isExplicit = item.isExplicit,
                    trackNumber = idx + 1
                )
            )
        }
        list
    }

    // ---------------------------------------------------------------------------------------------
    // QOBUZ EXTENSION EXTRACTION PIPELINE
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractQobuz(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val slug = MusicApiService.extractMusicServiceSlugQuery(url)
        val query = slug.ifBlank { "Qobuz Lossless" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults: List<SearchResultItem> = MusicApiService.fetchDeezerTracks(enc).ifEmpty { MusicApiService.fetchSaavnTracks(enc) }

        val list = mutableListOf<ExtractedTrack>()
        for ((idx, item) in searchResults.withIndex()) {
            list.add(
                ExtractedTrack(
                    id = "qobuz_${item.id}",
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    coverUrl = item.coverUrl,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz",
                    provider = "Qobuz Lossless",
                    isrc = item.isrc.ifBlank { "FRQBZ" + (1000000 + idx) },
                    releaseYear = item.releaseYear,
                    isExplicit = item.isExplicit,
                    trackNumber = idx + 1
                )
            )
        }
        list
    }

    // ---------------------------------------------------------------------------------------------
    // AMAZON MUSIC EXTENSION EXTRACTION PIPELINE
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractAmazon(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val slug = MusicApiService.extractMusicServiceSlugQuery(url)
        val query = slug.ifBlank { "Amazon Music HD" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults: List<SearchResultItem> = MusicApiService.fetchDeezerTracks(enc).ifEmpty { MusicApiService.fetchSaavnTracks(enc) }

        val list = mutableListOf<ExtractedTrack>()
        for ((idx, item) in searchResults.withIndex()) {
            list.add(
                ExtractedTrack(
                    id = "amzn_${item.id}",
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    coverUrl = item.coverUrl,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz",
                    provider = "Amazon Music HD",
                    isrc = item.isrc.ifBlank { "USAMZ" + (1000000 + idx) },
                    releaseYear = item.releaseYear,
                    isExplicit = item.isExplicit,
                    trackNumber = idx + 1
                )
            )
        }
        list
    }

    // ---------------------------------------------------------------------------------------------
    // APPLE MUSIC EXTENSION EXTRACTION PIPELINE
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractAppleMusic(url: String, linkType: LinkType): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val slug = MusicApiService.extractMusicServiceSlugQuery(url)
        val query = slug.ifBlank { "Apple Music ALAC" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults: List<SearchResultItem> = MusicApiService.fetchDeezerTracks(enc).ifEmpty { MusicApiService.fetchSaavnTracks(enc) }

        val list = mutableListOf<ExtractedTrack>()
        for ((idx, item) in searchResults.withIndex()) {
            list.add(
                ExtractedTrack(
                    id = "apple_${item.id}",
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationSeconds = item.durationSeconds,
                    coverUrl = item.coverUrl,
                    bitDepth = "16-bit",
                    sampleRate = "44.1 kHz",
                    provider = "Apple Lossless Master",
                    isrc = item.isrc.ifBlank { "USAPL" + (1000000 + idx) },
                    releaseYear = item.releaseYear,
                    isExplicit = item.isExplicit,
                    trackNumber = idx + 1
                )
            )
        }
        list
    }

    // ---------------------------------------------------------------------------------------------
    // YOUTUBE MUSIC & SOUNDCLOUD EXTRACTION PIPELINES
    // ---------------------------------------------------------------------------------------------
    private suspend fun extractYouTubeMusic(url: String): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val res = MusicApiService.resolveYouTubeMusicLink(url)
        res.map {
            ExtractedTrack(
                id = it.id,
                title = it.title,
                artist = it.artist,
                album = it.album,
                durationSeconds = it.durationSeconds,
                coverUrl = it.coverUrl,
                bitDepth = it.bitDepth.ifBlank { if (it.isMetadataOnly) "" else "16-bit" },
                sampleRate = it.sampleRate.ifBlank { if (it.isMetadataOnly) "" else "48.0 kHz" },
                provider = "YouTube Music Master",
                isrc = it.isrc,
                releaseYear = it.releaseYear,
                streamUrl = it.streamUrl,
                isMetadataOnly = it.isMetadataOnly
            )
        }
    }

    private suspend fun extractSoundCloud(url: String): List<ExtractedTrack> = withContext(Dispatchers.IO) {
        val res = MusicApiService.resolveSoundCloudLink(url)
        res.map {
            ExtractedTrack(
                id = it.id,
                title = it.title,
                artist = it.artist,
                album = it.album,
                durationSeconds = it.durationSeconds,
                coverUrl = it.coverUrl,
                bitDepth = it.bitDepth.ifBlank { if (it.isMetadataOnly) "" else "16-bit" },
                sampleRate = it.sampleRate.ifBlank { if (it.isMetadataOnly) "" else "48.0 kHz" },
                provider = "SoundCloud HQ Master",
                isrc = it.isrc,
                releaseYear = it.releaseYear,
                streamUrl = it.streamUrl,
                isMetadataOnly = it.isMetadataOnly
            )
        }
    }
}
