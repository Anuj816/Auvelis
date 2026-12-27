package com.anuj.obsidian.data.remote.unified

import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiMatchScoring
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.MusicApiStreamResolver
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Single shared resolver that finds the SAME song on another enabled provider when an item's
 * native provider cannot produce a playable stream. Used both by playlist browsing (to revive
 * dead rows on demand) and by [UnifiedExtractionCoordinator] playback/queueing (last-resort
 * fallback), so no surface re-implements the fallback.
 *
 * Guarantees: per-entry resolution (never a whole playlist), at most
 * [MAX_CONCURRENT_RESOLUTIONS] concurrent provider searches, single-flight per song key,
 * positive + short negative caching, cancellation propagation, offline awareness, and a
 * bounded number of candidate stream attempts.
 */
internal object CrossProviderTrackFallback {

    private const val TAG = "CrossProviderFallback"
    private const val MAX_CONCURRENT_RESOLUTIONS = 3
    private const val MAX_CANDIDATES_TO_RESOLVE = 3
    private const val POSITIVE_TTL_MS = 10L * 60L * 1000L
    private const val NEGATIVE_TTL_MS = 2L * 60L * 1000L
    private const val MAX_CACHE_ENTRIES = 160

    data class AlternateSource(
        val item: SearchResultItem,
        val providerLabel: String,
        val score: Double
    )

    private data class CacheEntry(val source: AlternateSource?, val savedAtMs: Long)

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val resolutionGate = Semaphore(MAX_CONCURRENT_RESOLUTIONS)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<AlternateSource?>>()

    /** Stable key for one logical song, shared by every row/provider that points at it. */
    fun songKey(item: SearchResultItem): String {
        val meta = UnifiedTrackNormalizer.normalizeItem(item)
        val durationBucket = if (item.durationSeconds > 0) item.durationSeconds / 10 else 0
        return "${meta.canonicalBucketKey}|$durationBucket"
    }

    private fun providerFamily(provider: String, id: String): String {
        val p = provider.lowercase()
        val i = id.lowercase()
        return when {
            p.contains("youtube") || p.contains("yt-dlp") || p.contains("ytmusic") ||
                i.startsWith("yt_") || i.startsWith("ytm_") -> "youtube"
            p.contains("jiosaavn") || p.contains("saavn") || i.startsWith("saavn_") -> "jiosaavn"
            p.contains("soundcloud") || i.startsWith("sc_") -> "soundcloud"
            p.contains("jamendo") || i.startsWith("jamendo_") -> "soundcloud"
            p.contains("deezer") || i.startsWith("deezer_") -> "deezer"
            p.contains("spotify") || i.startsWith("spotify_") -> "spotify"
            p.contains("tidal") -> "tidal"
            p.contains("qobuz") -> "qobuz"
            p.contains("amazon") -> "amazon"
            p.contains("apple") -> "apple"
            else -> p.substringBefore(' ').ifBlank { "unknown" }
        }
    }

    internal fun clearCacheForTesting() {
        synchronized(cacheLock) { cache.clear() }
        inFlight.clear()
    }

    // Titles YouTube itself uses for dead rows carry no song identity; searching for them would
    // only match unrelated uploads with the same literal title.
    private val DEAD_TITLE_REGEX = Regex(
        """^(?:\[\s*(?:private|deleted|unavailable|removed)(?:\s+video)?\s*\]|(?:private|deleted|unavailable|removed)\s+video)$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Returns a playable alternate-provider version of [item] (metadata preserved, provider and
     * stream honestly substituted) or null when no other enabled provider has the song.
     */
    suspend fun findAlternateSource(
        item: SearchResultItem,
        enabledIds: Set<String>? = null,
        isOffline: Boolean = ObsidianHttpClient.isAppOfflineMode,
        verifyReachable: Boolean = false,
        excludedProviderIds: Set<String> = emptySet(),
        searchOverride: (suspend (String, Set<String>) -> List<SearchResultItem>)? = null,
        streamResolveOverride: (suspend (SearchResultItem) -> String)? = null,
        probeOverride: (suspend (String) -> Boolean)? = null
    ): AlternateSource? = withContext(Dispatchers.IO) {
        // Offline mode must never reach out to another provider; no negative entry is written so
        // the lookup can succeed once the user is back online.
        if (isOffline) return@withContext null

        val key = songKey(item)
        val nowMs = System.currentTimeMillis()
        var cachedHit: AlternateSource? = null
        synchronized(cacheLock) {
            val cached = cache[key]
            if (cached != null) {
                val source = cached.source
                if (source == null) {
                    if (nowMs - cached.savedAtMs < NEGATIVE_TTL_MS) {
                        return@withContext null
                    }
                    cache.remove(key)
                } else if (nowMs - cached.savedAtMs < POSITIVE_TTL_MS &&
                    UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(source.item.streamUrl)
                ) {
                    cachedHit = source
                } else {
                    cache.remove(key)
                }
            }
        }
        val hit = cachedHit
        if (hit != null) {
            // A cached URL is re-probed when the caller needs a verified playback stream; a stale
            // entry is dropped so the next call resolves fresh instead of trusting it.
            if (!verifyReachable || probeAlternateStream(hit.item.streamUrl, probeOverride)) {
                return@withContext hit
            }
            synchronized(cacheLock) { cache.remove(key) }
        }

        var isOwner = false
        val shared = inFlight.computeIfAbsent(key) {
            isOwner = true
            CompletableDeferred()
        }
        if (!isOwner) {
            // Waiters only inherit a result; a cancelled/failed owner yields null and the next
            // call retries independently (nothing was cached).
            return@withContext shared.await()
        }

        try {
            val result = resolutionGate.withPermit {
                resolveAlternateUncached(
                    item = item,
                    enabledIdsOverride = enabledIds,
                    isOffline = isOffline,
                    verifyReachable = verifyReachable,
                    excludedProviderIds = excludedProviderIds,
                    searchOverride = searchOverride,
                    streamResolveOverride = streamResolveOverride,
                    probeOverride = probeOverride
                )
            }
            synchronized(cacheLock) {
                cache[key] = CacheEntry(result, System.currentTimeMillis())
            }
            shared.complete(result)
            result
        } catch (ce: CancellationException) {
            shared.complete(null)
            throw ce
        } catch (t: Throwable) {
            shared.complete(null)
            Log.w(TAG, "Alternate provider resolution failed for '${item.title}': ${t.message}")
            null
        } finally {
            inFlight.remove(key, shared)
        }
    }

    private suspend fun resolveAlternateUncached(
        item: SearchResultItem,
        enabledIdsOverride: Set<String>?,
        isOffline: Boolean,
        verifyReachable: Boolean,
        excludedProviderIds: Set<String>,
        searchOverride: (suspend (String, Set<String>) -> List<SearchResultItem>)?,
        streamResolveOverride: (suspend (SearchResultItem) -> String)?,
        probeOverride: (suspend (String) -> Boolean)?
    ): AlternateSource? {
        if (isOffline) return null
        val enabledIds = enabledIdsOverride ?: MusicApiService.getEnabledExtensionIds()
        if (enabledIds.isEmpty()) return null
        val nativeFamily = providerFamily(item.provider, item.id)
        // Nothing to fall back to when every enabled provider is the one that just failed.
        if (enabledIds.none { providerFamily(it, "") != nativeFamily }) return null

        val meta = UnifiedTrackNormalizer.normalizeItem(item)
        val displayTitle = meta.displayTitle.trim()
        if (displayTitle.isBlank() || DEAD_TITLE_REGEX.matches(displayTitle)) return null
        val artistForQuery = meta.displayArtist
            .takeUnless { MusicApiMatchScoring.isPlaceholderArtist(it) }
            .orEmpty()
        // Bounded query ladder: decorated titles ("(Official Video)") and
        // artist-format mismatches ("A & B" vs "A, B") can poison the single
        // artist+title query, leaving the song "not found" even when another
        // provider has it. ISRC is the most precise hit; core-title forms
        // strip the decorations search engines choke on; title-only is safe
        // because scoring still requires artist agreement. Stops at the
        // first query yielding a ranked candidate.
        val queries = buildList {
            meta.realIsrc.takeIf { it.isNotBlank() }?.let { add(it) }
            val artistTitle = "$artistForQuery $displayTitle".trim()
            if (artistTitle.isNotBlank()) add(artistTitle)
            val coreQuery = meta.coreTitle.trim()
            if (coreQuery.isNotBlank()) {
                val artistCore = "$artistForQuery $coreQuery".trim()
                if (artistCore.isNotBlank() && artistCore != artistTitle) add(artistCore)
                add(coreQuery)
            }
        }.distinct()
        if (queries.isEmpty()) return null

        var ranked: List<CrossProviderMatchScoring.ScoredCandidate> = emptyList()
        for (query in queries) {
            currentCoroutineContext().ensureActive()
            val searched = try {
                (searchOverride ?: { q, ids ->
                    MusicApiService.searchUnifiedTracks(q, enabledIdsOverride = ids)
                }).invoke(query, enabledIds)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Provider search failed for '$query': ${t.message}")
                continue
            }
            currentCoroutineContext().ensureActive()
            val candidates = searched.filter { candidate ->
                candidate.id != item.id &&
                    providerFamily(candidate.provider, candidate.id) != nativeFamily &&
                    ProviderPerformanceTracker.inferProviderId(candidate.provider) !in excludedProviderIds
            }
            ranked = CrossProviderMatchScoring.rankCandidates(item, candidates)
            if (ranked.isNotEmpty()) break
        }
        if (ranked.isEmpty()) return null

        for (scored in ranked.take(MAX_CANDIDATES_TO_RESOLVE)) {
            currentCoroutineContext().ensureActive()
            val candidate = scored.item
            val streamUrl = resolveCandidateStream(candidate, streamResolveOverride) ?: continue
            if (verifyReachable && !probeAlternateStream(streamUrl, probeOverride)) {
                MusicApiStreamResolver.invalidateCachedStreamUrl(streamUrl)
                UnifiedTrackCandidateStore.invalidateStreamUrl(streamUrl)
                continue
            }
            val honestProvider = ProviderNetworkDiagnostics.identifyProviderFromUrl(streamUrl)
                .takeUnless { it == "GenericProvider" }
                ?: candidate.provider.ifBlank { "Alternate Provider" }
            // A candidate may resolve through the very provider that failed natively; that is not
            // an alternate source, so keep looking (bounded list) instead of looping.
            if (providerFamily(honestProvider, streamUrl) == nativeFamily) continue
            return AlternateSource(
                // Original title/artist/album are preserved; only id/provider/stream change.
                item = item.copy(
                    id = candidate.id,
                    provider = honestProvider,
                    streamUrl = streamUrl,
                    isMetadataOnly = false,
                    coverUrl = item.coverUrl.ifBlank { candidate.coverUrl },
                    durationSeconds = if (item.durationSeconds > 0) {
                        item.durationSeconds
                    } else {
                        candidate.durationSeconds
                    }
                ),
                providerLabel = honestProvider,
                score = scored.score
            )
        }
        return null
    }

    private suspend fun resolveCandidateStream(
        candidate: SearchResultItem,
        streamResolveOverride: (suspend (SearchResultItem) -> String)?
    ): String? {
        candidate.streamUrl.split(",")
            .map { it.trim() }
            .firstOrNull {
                it.isNotBlank() &&
                    MusicApiService.isSafeFullLengthUrl(it) &&
                    !UnifiedExtractionCoordinator.isStreamUrlExpired(it)
            }
            ?.let { return it }

        val raw: String = try {
            if (streamResolveOverride != null) {
                streamResolveOverride(candidate)
            } else {
                MusicApiStreamResolver.resolveFullLengthStreamUrl(
                    title = candidate.title,
                    artist = candidate.artist,
                    album = candidate.album,
                    durationSeconds = candidate.durationSeconds,
                    artistId = candidate.artistId,
                    trackId = candidate.id,
                    isrc = candidate.isrc,
                    providerSource = candidate.provider
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Stream resolve failed for '${candidate.title}': ${t.message}")
            return null
        }
        return raw.split(",")
            .map { it.trim() }
            .firstOrNull {
                it.isNotBlank() &&
                    MusicApiService.isSafeFullLengthUrl(it) &&
                    !UnifiedExtractionCoordinator.isStreamUrlExpired(it)
            }
    }

    private suspend fun probeAlternateStream(
        url: String,
        probeOverride: (suspend (String) -> Boolean)?
    ): Boolean {
        if (probeOverride != null) return probeOverride(url)
        return try {
            MusicApiStreamResolver.probeStreamUrlReachable(url).reachable
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            false
        }
    }
}
