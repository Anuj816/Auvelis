package com.anuj.obsidian.data.repository.discovery

import android.content.SharedPreferences
import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.repository.TasteProfile
import com.anuj.obsidian.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded-concurrency, TTL-cached, offline-safe online candidate pool manager for Auvelis discovery.
 *
 * Uses existing [MusicApiService] search and chart feeds to expand discovery beyond the local library
 * around the user's top seed artists, featured collaborators, genres, and recent searches.
 * Respects offline mode, rate-limit cooldowns, generation-guarded cancellation against stale async
 * results, and local-only caching for instant progressive rendering on startup.
 */
class DiscoveryCandidatePoolManager(
    private val prefsProvider: () -> SharedPreferences?,
    private val searchFetcher: suspend (String) -> List<SearchResultItem> = { query ->
        MusicApiService.searchTracks(query)
    },
    private val onCandidatesResolved: (List<SearchResultItem>) -> Unit = {}
) {
    private val refreshGeneration = AtomicLong(0L)
    private val concurrencySemaphore = Semaphore(MAX_CONCURRENT_REQUESTS)

    @Volatile
    private var lastFetchAtMs: Long = 0L

    @Volatile
    private var lastSeedSignature: String = ""

    private val _candidates = MutableStateFlow<List<DownloadedTrack>>(emptyList())
    val candidates: StateFlow<List<DownloadedTrack>> = _candidates.asStateFlow()

    fun hydrateFromCache() {
        val prefs = prefsProvider() ?: return
        runCatching {
            val raw = prefs.getString(KEY_CACHED_CANDIDATES, null)
            val savedAt = prefs.getLong(KEY_CACHED_AT_MS, 0L)
            val savedSig = prefs.getString(KEY_CACHED_SEED_SIG, "").orEmpty()
            if (!raw.isNullOrBlank()) {
                val parsed = decodeTracks(raw)
                if (parsed.isNotEmpty()) {
                    _candidates.value = parsed
                    lastFetchAtMs = savedAt
                    lastSeedSignature = savedSig
                }
            }
        }
    }

    fun clearCache() {
        refreshGeneration.incrementAndGet()
        lastFetchAtMs = 0L
        lastSeedSignature = ""
        _candidates.value = emptyList()
        clearPersistedCache()
    }

    private fun clearPersistedCache() {
        runCatching {
            prefsProvider()?.edit()
                ?.remove(KEY_CACHED_CANDIDATES)
                ?.remove(KEY_CACHED_AT_MS)
                ?.remove(KEY_CACHED_SEED_SIG)
                ?.apply()
        }
    }

    /**
     * Refreshes the candidate pool in the background with bounded concurrency (max 2 requests),
     * strict offline guard, per-query timeout, and generation check so stale responses never overwrite
     * newer taste seeds or a reset state.
     */
    suspend fun refreshCandidatePool(
        profile: TasteProfile,
        libraryTracks: List<DownloadedTrack>,
        chartFallbackTracks: List<DownloadedTrack>,
        offlineMode: Boolean,
        forceRefresh: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): List<DownloadedTrack> = withContext(Dispatchers.IO) {
        if (offlineMode) {
            return@withContext emptyList()
        }

        val queries = buildTargetedSeedQueries(profile, libraryTracks)
        val seedSignature = buildSeedSignature(queries, profile)
        val isCacheFresh = !forceRefresh &&
            _candidates.value.isNotEmpty() &&
            seedSignature == lastSeedSignature &&
            (nowMs - lastFetchAtMs) in 0L until CACHE_TTL_MS
        if (isCacheFresh) {
            return@withContext filterNotInterested(_candidates.value, profile)
        }

        val generation = refreshGeneration.incrementAndGet()
        if (queries.isEmpty()) {
            val fallback = filterNotInterested(deduplicateTracks(chartFallbackTracks), profile)
                .take(MAX_POOL_SIZE)
            if (refreshGeneration.get() == generation) {
                _candidates.value = fallback
                lastFetchAtMs = nowMs
                lastSeedSignature = seedSignature
                if (fallback.isNotEmpty()) {
                    persistCache(fallback, nowMs, seedSignature)
                } else {
                    clearPersistedCache()
                }
            }
            return@withContext _candidates.value
        }

        val queryOutcomes = coroutineScope {
            queries.map { query ->
                async {
                    concurrencySemaphore.withPermit {
                        withTimeoutOrNull(PER_QUERY_TIMEOUT_MS) {
                            runCatchingCancellable { searchFetcher(query) }
                        }
                    }
                }
            }.awaitAll()
        }

        if (refreshGeneration.get() != generation) {
            return@withContext _candidates.value
        }

        // A timeout yields null and a thrown provider error yields Result.failure; only a real
        // response (even an empty one) counts as a successful query.
        val anyQuerySucceeded = queryOutcomes.any { it?.isSuccess == true }
        val fetchedItems = queryOutcomes.mapNotNull { it?.getOrNull() }.flatten()

        val playableItems = fetchedItems.filter { it.title.isNotBlank() && it.hasPlayableStream() }
        if (playableItems.isNotEmpty()) {
            runCatching { onCandidatesResolved(playableItems) }
        }

        val convertedOnline = playableItems.map { item -> item.toDiscoveryDownloadedTrack() }
        // Chart (latest/trending) tracks lead the pool: appended at the tail
        // they were routinely cut by take(MAX_POOL_SIZE) behind seed results.
        val combined = filterNotInterested(
            deduplicateTracks(chartFallbackTracks.take(24) + convertedOnline + chartFallbackTracks.drop(24)),
            profile
        ).take(MAX_POOL_SIZE)

        if (refreshGeneration.get() == generation) {
            if (anyQuerySucceeded && combined.isNotEmpty()) {
                _candidates.value = combined
                lastFetchAtMs = nowMs
                lastSeedSignature = seedSignature
                persistCache(combined, nowMs, seedSignature)
            } else if (!anyQuerySucceeded) {
                // Every provider query failed or timed out: keep any useful cached candidates and
                // never record the failed refresh as fresh/successful. Negative feedback still wins
                // over cached entries, and chart fallback fills in only when nothing usable remains.
                val prunedExisting = filterNotInterested(_candidates.value, profile)
                _candidates.value = when {
                    prunedExisting.isNotEmpty() -> prunedExisting
                    combined.isNotEmpty() -> combined
                    else -> _candidates.value
                }
            } else if (combined.isEmpty() && _candidates.value.isEmpty() && chartFallbackTracks.isNotEmpty()) {
                _candidates.value = filterNotInterested(deduplicateTracks(chartFallbackTracks), profile)
                    .take(MAX_POOL_SIZE)
            }
        }
        _candidates.value
    }

    internal fun buildTargetedSeedQueries(
        profile: TasteProfile,
        libraryTracks: List<DownloadedTrack>
    ): List<String> {
        val queries = LinkedHashSet<String>(MAX_SEED_QUERIES)

        // 1. Top 2 seed artists (discography & adjacent collaborations)
        for (artist in profile.topSeedArtists.take(2)) {
            if (artist.isNotBlank()) queries.add(artist.trim())
        }

        // 2. Discover a featured / collaborating artist from the user's library
        if (profile.topSeedArtists.isNotEmpty() && queries.size < MAX_SEED_QUERIES) {
            val primarySeedNorm = MusicSimilarityScorer.normalizeToken(profile.topSeedArtists.first())
            val collaborator = libraryTracks.asSequence()
                .map { com.anuj.obsidian.data.repository.RecommendationEngine.splitArtists(it.artist) }
                .filter { list ->
                    list.size >= 2 && list.any { MusicSimilarityScorer.normalizeToken(it) == primarySeedNorm }
                }
                .flatMap { it.asSequence() }
                .firstOrNull { cand ->
                    val norm = MusicSimilarityScorer.normalizeToken(cand)
                    MusicSimilarityScorer.isMeaningfulArtist(norm) &&
                        norm != primarySeedNorm &&
                        norm !in profile.notInterestedArtists
                }
            if (!collaborator.isNullOrBlank()) {
                queries.add(collaborator.trim())
            }
        }

        // 3. Top genre exploration query
        val topGenre = profile.topSeedGenres.firstOrNull()
        if (!topGenre.isNullOrBlank() && queries.size < MAX_SEED_QUERIES) {
            queries.add("$topGenre top songs")
        }

        // 4. Fallback to top search query hint when history is sparse
        if (queries.size < 2 && profile.searchArtistHints.isNotEmpty()) {
            val topSearch = profile.searchArtistHints.entries.maxByOrNull { it.value }?.key
            if (!topSearch.isNullOrBlank()) queries.add(topSearch)
        }

        // 5. Fresh chart queries — recommendations must regularly surface
        // latest/trending internet material, not only evergreen taste seeds.
        // Guarded by existing taste queries: with zero signals the pool
        // contract is "no queries -> drop stale candidates" (chart feeds
        // still cover cold start via the fallback merge upstream).
        if (queries.isNotEmpty() && queries.size < MAX_SEED_QUERIES) queries.add("latest trending songs")
        if (queries.isNotEmpty() && queries.size < MAX_SEED_QUERIES) queries.add("new release songs")

        return queries.take(MAX_SEED_QUERIES)
    }

    private fun deduplicateTracks(tracks: List<DownloadedTrack>): List<DownloadedTrack> {
        val map = LinkedHashMap<String, DownloadedTrack>(tracks.size)
        for (track in tracks) {
            if (track.title.isBlank()) continue
            val canonical = MusicSimilarityScorer.canonicalTrackIdentity(track.title, track.artist, track.album)
            map.putIfAbsent(canonical, track)
        }
        return ArrayList(map.values)
    }

    private fun filterNotInterested(
        tracks: List<DownloadedTrack>,
        profile: TasteProfile
    ): List<DownloadedTrack> {
        if (profile.notInterestedArtists.isEmpty() && profile.notInterestedSongKeys.isEmpty()) return tracks
        return tracks.filterNot { track ->
            val primary = MusicSimilarityScorer.extractPrimaryArtistNorm(track.artist)
            val blockedArtist = primary.isNotBlank() && primary in profile.notInterestedArtists
            val songKey = com.anuj.obsidian.data.model.PlayedSongHistory.buildSongKey(track.title, track.artist)
            blockedArtist || songKey in profile.notInterestedSongKeys
        }
    }

    private fun buildSeedSignature(queries: List<String>, profile: TasteProfile): String =
        queries.joinToString("|") +
            "\u0000notA:" +
            profile.notInterestedArtists.sorted().joinToString(",") +
            "\u0000notS:" +
            profile.notInterestedSongKeys.sorted().joinToString(",")

    private fun persistCache(tracks: List<DownloadedTrack>, nowMs: Long, signature: String) {
        val prefs = prefsProvider() ?: return
        runCatching {
            val encoded = encodeTracks(tracks)
            prefs.edit()
                .putString(KEY_CACHED_CANDIDATES, encoded)
                .putLong(KEY_CACHED_AT_MS, nowMs)
                .putString(KEY_CACHED_SEED_SIG, signature)
                .apply()
        }.onFailure { err ->
            Log.w(TAG, "Failed to persist discovery candidate cache: ${err.message}")
        }
    }

    private fun encodeTracks(tracks: List<DownloadedTrack>): String {
        val arr = JSONArray()
        for (t in tracks.take(MAX_POOL_SIZE)) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("t", t.title)
                    put("a", t.artist)
                    put("al", t.album)
                    put("g", t.genre)
                    put("d", t.durationSeconds)
                    put("art", t.albumArtUrl)
                    put("p", t.localFilePath)
                    put("rd", t.releaseDate)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeTracks(rawJson: String): List<DownloadedTrack> {
        val arr = JSONArray(rawJson)
        val list = ArrayList<DownloadedTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("t", "").trim()
            val path = obj.optString("p", "").trim()
            if (title.isBlank() || path.isBlank()) continue
            list.add(
                DownloadedTrack(
                    id = obj.optLong("id", -((i + 1).toLong())),
                    title = title,
                    artist = obj.optString("a", "Unknown Artist"),
                    album = obj.optString("al", "Discovery"),
                    genre = obj.optString("g", ""),
                    durationSeconds = obj.optInt("d", 0),
                    albumArtUrl = obj.optString("art", ""),
                    localFilePath = path,
                    releaseDate = obj.optString("rd", ""),
                    format = "STREAM"
                )
            )
        }
        return list
    }

    private fun SearchResultItem.toDiscoveryDownloadedTrack(): DownloadedTrack {
        val resolvedStream = streamUrl
            .split(",")
            .asSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        val syntheticId = -((title.lowercase() + "|" + artist.lowercase()).hashCode().toLong().let {
            if (it == Long.MIN_VALUE) 1L else kotlin.math.abs(it)
        } + 10_000L)
        return DownloadedTrack(
            id = syntheticId,
            title = title.trim(),
            artist = artist.trim().ifBlank { "Unknown Artist" },
            album = album.trim().ifBlank { "Discovery" },
            genre = "",
            durationSeconds = durationSeconds.coerceAtLeast(0),
            albumArtUrl = coverUrl.trim(),
            localFilePath = resolvedStream,
            releaseDate = releaseYear.trim(),
            isrc = isrc.trim(),
            format = "STREAM"
        )
    }

    companion object {
        private const val TAG = "DiscoveryPoolMgr"
        private const val MAX_CONCURRENT_REQUESTS = 2
        private const val MAX_SEED_QUERIES = 6
        private const val MAX_POOL_SIZE = 72
        private const val PER_QUERY_TIMEOUT_MS = 6_000L
        private const val CACHE_TTL_MS = 12L * 60L * 1000L
        private const val KEY_CACHED_CANDIDATES = "discovery_pool_tracks_json_v1"
        private const val KEY_CACHED_AT_MS = "discovery_pool_fetched_ms_v1"
        private const val KEY_CACHED_SEED_SIG = "discovery_pool_seed_sig_v1"
    }
}
