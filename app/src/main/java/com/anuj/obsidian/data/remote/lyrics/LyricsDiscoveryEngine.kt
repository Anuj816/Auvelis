package com.anuj.obsidian.data.remote.lyrics

import com.anuj.obsidian.data.remote.lyrics.providers.BetterLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.ChartLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.GaanaLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.GeniusLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.GeniusMetadataHelper
import com.anuj.obsidian.data.remote.lyrics.providers.JioSaavnLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.KaralyrLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.KugouLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.KuwoLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LoloLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LrclibLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyristLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LrcRedProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyricsHubProvider
import com.anuj.obsidian.data.remote.lyrics.providers.AmllTtmlProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LrcMuxProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyricsPlusProvider
import com.anuj.obsidian.data.remote.lyrics.providers.LyricsOvhProvider
import com.anuj.obsidian.data.remote.lyrics.providers.MiguLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.MusixmatchLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.NeteaseLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.PaxsenixLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.QqMusicLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.SimpMusicLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.TextylLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.UnisonLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.YouTubeMusicLyricsProvider
import com.anuj.obsidian.data.remote.lyrics.providers.YoutubeTimedTextLyricsProvider
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Orchestrates 3-tier, bounded-concurrency, multi-query lyrics discovery across 20+ free
 * & official providers with strict candidate verification, synced LRC prioritization,
 * single-flight deduplication, adaptive provider health ranking & circuit-breaking,
 * hot in-memory LRU caching, short-TTL negative caching, and cancellation on song switches.
 */
internal class LyricsDiscoveryEngine(
    private val providers: List<LyricsProviderClient> = createDefaultProviders(),
    private val geniusMetadataHelper: GeniusMetadataHelper? = null,
    private val rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker(),
    private val isOfflineProvider: () -> Boolean = { false },
    private val maxConcurrencyProvider: () -> Int = { resolveDeviceConcurrencyLimit() }
) {
    private class ActiveFlight(
        val forceRefresh: Boolean,
        val deferred: CompletableDeferred<LyricsDiscoveryResult> = CompletableDeferred(),
        val waiters: AtomicInteger = AtomicInteger(0)
    ) {
        @Volatile
        var job: Job? = null
    }

    private val inFlight = ConcurrentHashMap<String, ActiveFlight>()
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Bounded in-memory positive hot LRU cache for instant 0ms hits when skipping back/forth
    private val hotPositiveCache: MutableMap<String, LyricsDiscoveryResult> = Collections.synchronizedMap(
        object : LinkedHashMap<String, LyricsDiscoveryResult>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsDiscoveryResult>?): Boolean {
                return size > 128
            }
        }
    )

    companion object {
        private const val TAG = "ObsidianLyricsEngine"

        private fun resolveDeviceConcurrencyLimit(): Int {
            return when (runCatching { DevicePerformanceManager.currentBudget.tier }.getOrNull()) {
                DevicePerformanceTier.POTATO, DevicePerformanceTier.LOW -> 3
                else -> 5
            }
        }

        /**
         * Returns the full default lineup of 20 free lyrics providers + optional official Musixmatch:
         * - Tier 1 (Primary Synced & Direct Video-ID / Global): LRCLIB, SimpMusic, Karalyr, BetterLyrics,
         *   YouTube Music, Unison, NetEase, JioSaavn
         * - Tier 2 (Extended Synced Catalogs & Timed Captions): KuGou, QQ Music, Paxsenix, Textyl,
         *   Kuwo, Migu, YouTube Captions, LyricsPlus, lrc.red, LyricsHub
         * - Tier 3 (Plain-Text & Regional Fallbacks): Lyrics.ovh, Lyrist, LoloLyrics, Gaana, ChartLyrics,
         *   Genius, Musixmatch (configured keys only)
         */
        fun createDefaultProviders(
            rateLimitTracker: ProviderRateLimitTracker = ProviderRateLimitTracker()
        ): List<LyricsProviderClient> = listOf(
            // Tier 1 (8 free)
            LrclibLyricsProvider(rateLimitTracker = rateLimitTracker),
            SimpMusicLyricsProvider(rateLimitTracker = rateLimitTracker),
            KaralyrLyricsProvider(rateLimitTracker = rateLimitTracker),
            BetterLyricsProvider(rateLimitTracker = rateLimitTracker),
            YouTubeMusicLyricsProvider(rateLimitTracker = rateLimitTracker),
            UnisonLyricsProvider(rateLimitTracker = rateLimitTracker),
            NeteaseLyricsProvider(rateLimitTracker = rateLimitTracker),
            JioSaavnLyricsProvider(rateLimitTracker = rateLimitTracker),
            // Tier 2 (10 free)
            KugouLyricsProvider(rateLimitTracker = rateLimitTracker),
            QqMusicLyricsProvider(rateLimitTracker = rateLimitTracker),
            PaxsenixLyricsProvider(rateLimitTracker = rateLimitTracker),
            TextylLyricsProvider(rateLimitTracker = rateLimitTracker),
            KuwoLyricsProvider(rateLimitTracker = rateLimitTracker),
            MiguLyricsProvider(rateLimitTracker = rateLimitTracker),
            YoutubeTimedTextLyricsProvider(rateLimitTracker = rateLimitTracker),
            LyricsPlusProvider(rateLimitTracker = rateLimitTracker),
            LrcRedProvider(rateLimitTracker = rateLimitTracker),
            LyricsHubProvider(rateLimitTracker = rateLimitTracker),
            LrcMuxProvider(rateLimitTracker = rateLimitTracker),
            AmllTtmlProvider(rateLimitTracker = rateLimitTracker),
            // Tier 3 (5 free + optional licensed Musixmatch)
            LyricsOvhProvider(rateLimitTracker = rateLimitTracker),
            LyristLyricsProvider(rateLimitTracker = rateLimitTracker),
            LoloLyricsProvider(rateLimitTracker = rateLimitTracker),
            GaanaLyricsProvider(rateLimitTracker = rateLimitTracker),
            ChartLyricsProvider(rateLimitTracker = rateLimitTracker),
            GeniusLyricsProvider(rateLimitTracker = rateLimitTracker),
            MusixmatchLyricsProvider(rateLimitTracker = rateLimitTracker)
        )
    }

    fun clearNegativeCacheFor(input: LyricsTrackInput) {
        val meta = LyricsMetadataNormalizer.normalize(input)
        rateLimitTracker.clearNegative(meta.canonicalCacheKey)
        hotPositiveCache.remove(meta.canonicalCacheKey)
    }

    fun clearAllCaches() {
        rateLimitTracker.clearAll()
        hotPositiveCache.clear()
    }

    fun trimMemoryCache(evictAll: Boolean = false) {
        if (evictAll) {
            clearAllCaches()
            return
        }
        synchronized(hotPositiveCache) {
            val targetSize = 16
            if (hotPositiveCache.size > targetSize) {
                val it = hotPositiveCache.entries.iterator()
                while (it.hasNext() && hotPositiveCache.size > targetSize) {
                    it.next()
                    it.remove()
                }
            }
        }
        rateLimitTracker.pruneExpired()
    }

    suspend fun discover(
        input: LyricsTrackInput,
        forceRefresh: Boolean = false
    ): LyricsDiscoveryResult {
        currentCoroutineContext().ensureActive()
        if (input.title.isBlank()) {
            return LyricsDiscoveryResult(
                status = LyricsDiscoveryStatus.NOT_FOUND,
                failureSummary = "Track title is blank"
            )
        }
        if (isOfflineProvider()) {
            return LyricsDiscoveryResult(
                status = LyricsDiscoveryStatus.OFFLINE,
                failureSummary = "Offline mode active or network unavailable"
            )
        }

        val normalized = LyricsMetadataNormalizer.normalize(input)
        if (forceRefresh) {
            rateLimitTracker.clearNegative(normalized.canonicalCacheKey)
            hotPositiveCache.remove(normalized.canonicalCacheKey)
        } else {
            hotPositiveCache[normalized.canonicalCacheKey]?.let { cached ->
                return cached
            }
            if (rateLimitTracker.isNegativelyCached(normalized.canonicalCacheKey)) {
                LyricsLogger.d(TAG, "Negative cache hit for key=${normalized.canonicalCacheKey}")
                return LyricsDiscoveryResult(
                    status = LyricsDiscoveryStatus.NOT_FOUND,
                    failureSummary = "No verified lyrics found recently"
                )
            }
        }

        val flightKey = normalized.canonicalCacheKey.ifBlank {
            "${normalized.cleanTitle.lowercase()}|${normalized.primaryArtist.lowercase()}"
        }
        val flight = acquireOrJoinFlight(flightKey, normalized, forceRefresh)
        return try {
            flight.deferred.await()
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (flight.waiters.decrementAndGet() <= 0) {
                inFlight.remove(flightKey, flight)
                flight.job?.cancel()
            }
        }
    }

    private fun acquireOrJoinFlight(
        flightKey: String,
        meta: NormalizedLyricsMetadata,
        forceRefresh: Boolean
    ): ActiveFlight {
        synchronized(inFlight) {
            val existing = inFlight[flightKey]
            if (existing != null && !existing.deferred.isCompleted && (existing.forceRefresh || !forceRefresh)) {
                existing.waiters.incrementAndGet()
                return existing
            }
            val created = ActiveFlight(forceRefresh = forceRefresh)
            created.waiters.incrementAndGet()
            inFlight[flightKey] = created
            created.job = flightScope.launch {
                try {
                    val result = executeDiscovery(meta)
                    created.deferred.complete(result)
                } catch (ce: CancellationException) {
                    created.deferred.cancel(ce)
                    throw ce
                } catch (t: Throwable) {
                    created.deferred.complete(
                        LyricsDiscoveryResult(
                            status = LyricsDiscoveryStatus.NOT_FOUND,
                            failureSummary = t.message ?: "Lookup error"
                        )
                    )
                } finally {
                    inFlight.remove(flightKey, created)
                }
            }
            return created
        }
    }

    private suspend fun executeDiscovery(meta: NormalizedLyricsMetadata): LyricsDiscoveryResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val queries = LyricsQueryPlanner.buildPlan(meta)
        if (queries.isEmpty() && meta.youtubeVideoId.isBlank()) {
            return@withContext LyricsDiscoveryResult(
                status = LyricsDiscoveryStatus.NOT_FOUND,
                failureSummary = "Insufficient searchable metadata"
            )
        }

        LyricsLogger.d(
            TAG,
            "Discover start title='${meta.cleanTitle}' artist='${meta.primaryArtist}' " +
                "ytId='${meta.youtubeVideoId}' versions=${meta.versionQualifiers} dur=${meta.durationSeconds}s"
        )

        val verifiedPool = ArrayList<VerifiedLyricsCandidate>(16)
        // Usable lyrics text that failed verification (wrong version/language):
        // still surfaced in the source picker (tagged Unverified) so every
        // provider that answered shows a preview the user can choose from.
        val unverifiedPool = ArrayList<LyricsCandidate>(16)
        val activeProviders = providers.filter { provider ->
            provider.isConfigured() &&
                provider.supportsInput(meta) &&
                !rateLimitTracker.isProviderCoolingDown(provider.providerId)
        }

        // Every tier always runs (bounded deadlines) so every answering provider
        // contributes a selectable result. The default winner remains the fastest
        // HIGH-synced verified result (Tier 1 first, then Tier 2, then pool rank);
        // later tiers only enrich the alternates list when a winner already exists.
        val tier1 = rateLimitTracker.sortByHealth(activeProviders.filter { it.tier <= 1 })
        val tier2 = rateLimitTracker.sortByHealth(activeProviders.filter { it.tier == 2 })
        val tier3 = rateLimitTracker.sortByHealth(activeProviders.filter { it.tier >= 3 })

        // All tiers run concurrently (each batch keeps its own deadline/grace
        // semantics): total discovery time is the slowest tier, not the sum
        // (~30s worst case sequentially). Winner priority is unchanged
        // (tier1 > tier2 > pool rank); pools are synchronized (see batch adds).
        var tier1Winner: VerifiedLyricsCandidate? = null
        var tier2Winner: VerifiedLyricsCandidate? = null
        coroutineScope {
            val tier1Deferred = async {
                runProviderBatch(
                    batch = tier1,
                    meta = meta,
                    queries = queries,
                    verifiedOut = verifiedPool,
                    unverifiedOut = unverifiedPool,
                    stopOnHighSynced = true,
                    graceAfterWinnerMs = 2_000L,
                    batchDeadlineMs = 12_000L
                )
            }
            val tier2Deferred = async {
                if (tier2.isEmpty()) {
                    null
                } else {
                    runProviderBatch(
                        batch = tier2,
                        meta = meta,
                        queries = queries,
                        verifiedOut = verifiedPool,
                        unverifiedOut = unverifiedPool,
                        stopOnHighSynced = true,
                        graceAfterWinnerMs = 1_500L,
                        batchDeadlineMs = 10_000L
                    )
                }
            }
            val tier3Deferred = async {
                if (tier3.isEmpty()) {
                    null
                } else {
                    runProviderBatch(
                        batch = tier3,
                        meta = meta,
                        queries = queries,
                        verifiedOut = verifiedPool,
                        unverifiedOut = unverifiedPool,
                        stopOnHighSynced = true,
                        graceAfterWinnerMs = 1_000L,
                        batchDeadlineMs = 8_000L
                    )
                }
            }
            tier1Winner = tier1Deferred.await()
            tier2Winner = tier2Deferred.await()

            // Genius hint expansion only matters when nothing usable arrived:
            // supersede the base-query tier-3 batch with hint-expanded queries.
            val poolsEmpty = synchronized(verifiedPool) { verifiedPool.isEmpty() } &&
                synchronized(unverifiedPool) { unverifiedPool.isEmpty() }
            var hintExpanded = false
            if (poolsEmpty && tier3.isNotEmpty() && geniusMetadataHelper?.isConfigured() == true) {
                val hint = geniusMetadataHelper.discoverCanonicalMetadata(meta)
                if (hint != null && (!hint.title.equals(meta.cleanTitle, true) || !hint.artist.equals(meta.primaryArtist, true))) {
                    val expandedQueries = (queries + LyricsSearchQuery(
                        title = hint.title,
                        artist = hint.artist,
                        label = "genius_metadata_hint",
                        priority = 8
                    )).distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }
                    tier3Deferred.cancel()
                    runProviderBatch(
                        batch = tier3,
                        meta = meta,
                        queries = expandedQueries,
                        verifiedOut = verifiedPool,
                        unverifiedOut = unverifiedPool,
                        stopOnHighSynced = true,
                        graceAfterWinnerMs = 1_000L,
                        batchDeadlineMs = 8_000L
                    )
                    hintExpanded = true
                }
            }
            if (!hintExpanded) {
                val hasWinner = tier1Winner != null || tier2Winner != null ||
                    synchronized(verifiedPool) { verifiedPool.isNotEmpty() }
                if (hasWinner) {
                    // Lyrics can show now; the source picker backfills any
                    // missing providers on demand (Mornye-style), so don't
                    // hold the winner hostage to slow tier-3 fallbacks.
                    val tier3Done = withTimeoutOrNull(1_500L) { tier3Deferred.await() }
                    if (tier3Done == null && !tier3Deferred.isCompleted) {
                        tier3Deferred.cancel()
                    }
                } else {
                    tier3Deferred.await()
                }
            }
        }

        val winner = tier1Winner ?: tier2Winner
            ?: verifiedPool.minWithOrNull(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
        if (winner != null) {
            return@withContext commitWinner(meta, winner, verifiedPool, unverifiedPool)
        }

        rateLimitTracker.markNegative(meta.canonicalCacheKey)
        LyricsLogger.d(
            TAG,
            "Discover NOT_FOUND key=${meta.canonicalCacheKey} checked=${activeProviders.joinToString(",") { it.providerId }}"
        )
        LyricsDiscoveryResult(
            status = LyricsDiscoveryStatus.NOT_FOUND,
            failureSummary = "No verified lyrics found across ${activeProviders.size} providers"
        )
    }

    private fun commitWinner(
        meta: NormalizedLyricsMetadata,
        winner: VerifiedLyricsCandidate,
        pool: List<VerifiedLyricsCandidate>,
        unverifiedPool: List<LyricsCandidate> = emptyList()
    ): LyricsDiscoveryResult {
        rateLimitTracker.clearNegative(meta.canonicalCacheKey)
        val finalResult = LyricsDiscoveryResult(
            lyrics = winner.cleanedLyrics,
            isSynced = winner.isSynced,
            providerId = winner.candidate.providerId,
            confidence = winner.confidence,
            score = winner.score,
            status = if (winner.isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN,
            matchedTitle = winner.candidate.matchedTitle,
            matchedArtist = winner.candidate.matchedArtist,
            alternates = buildLanguageOptions(winner, pool, unverifiedPool)
        )
        if (meta.canonicalCacheKey.isNotBlank()) {
            hotPositiveCache[meta.canonicalCacheKey] = finalResult
        }
        LyricsLogger.d(
            TAG,
            "Discover WINNER provider=${winner.candidate.providerId} synced=${winner.isSynced} " +
                "conf=${winner.confidence} score=${winner.score} match='${winner.candidate.matchedTitle}' - '${winner.candidate.matchedArtist}'"
        )
        return finalResult
    }

    /**
     * Winner-first selectable options from the verified pool (bounded, deduped by
     * provider + lyrics content). Language is detected from the lyrics text itself.
     */
    private fun VerifiedLyricsCandidate.toLanguageOption(): LyricsLanguageOption {
        val (code, label) = LyricsMetadataNormalizer.detectLyricsLanguage(cleanedLyrics)
        return LyricsLanguageOption(
            providerId = candidate.providerId,
            languageCode = code,
            languageLabel = label,
            lyrics = cleanedLyrics,
            isSynced = isSynced,
            confidence = confidence,
            score = score,
            matchedTitle = candidate.matchedTitle,
            matchedArtist = candidate.matchedArtist
        )
    }

    private fun buildLanguageOptions(
        winner: VerifiedLyricsCandidate,
        pool: List<VerifiedLyricsCandidate>,
        unverifiedPool: List<LyricsCandidate> = emptyList()
    ): List<LyricsLanguageOption> {
        fun VerifiedLyricsCandidate.toOption(): LyricsLanguageOption = toLanguageOption()
        val options = ArrayList<LyricsLanguageOption>(40)
        val addedKeys = HashSet<Pair<String, Int>>()
        fun addOption(option: LyricsLanguageOption): Boolean {
            if (options.size >= 40) return false
            if (!addedKeys.add(option.providerId to option.lyrics.hashCode())) return false
            options.add(option)
            return true
        }
        addOption(winner.toOption())
        val ranked = pool
            .filter { it !== winner }
            .sortedWith(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
            .distinctBy { it.candidate.providerId to it.cleanedLyrics.hashCode() }
        // Pass 1: best result per provider, so every answering provider appears.
        val seenProviders = HashSet<String>().apply { add(winner.candidate.providerId) }
        for (candidate in ranked) {
            if (candidate.candidate.providerId in seenProviders) continue
            seenProviders.add(candidate.candidate.providerId)
            addOption(candidate.toOption())
        }
        // Pass 2: remaining distinct verified results (e.g. other languages
        // from the same provider).
        for (candidate in ranked) {
            addOption(candidate.toOption())
        }
        // Unverified usable results last, tagged via confidence=NONE in the UI.
        val unverifiedRanked = unverifiedPool
            .sortedBy { it.providerId }
            .distinctBy { it.providerId to it.rawLyrics.hashCode() }
        for (candidate in unverifiedRanked) {
            val (code, label) = LyricsMetadataNormalizer.detectLyricsLanguage(candidate.rawLyrics)
            addOption(
                LyricsLanguageOption(
                    providerId = candidate.providerId,
                    languageCode = code,
                    languageLabel = label,
                    lyrics = candidate.rawLyrics,
                    isSynced = candidate.isSynced,
                    confidence = LyricsConfidence.NONE,
                    score = 0,
                    matchedTitle = candidate.matchedTitle,
                    matchedArtist = candidate.matchedArtist
                )
            )
        }
        return options
    }

    /**
     * Provider ids the Mornye-style picker lists for [input]: every configured
     * provider that supports this track, in lineup order. Rows are allocated
     * up front so the sheet never has to insert/reorder rows as results land.
     */
    fun pickerProviderIds(input: LyricsTrackInput): List<String> {
        if (input.title.isBlank() || isOfflineProvider()) return emptyList()
        val meta = LyricsMetadataNormalizer.normalize(input)
        return providers
            .filter { it.isConfigured() && it.supportsInput(meta) }
            .map { it.providerId }
    }

    /**
     * On-demand single-provider lookup for the picker (Mornye-style): asks one
     * provider fresh and returns its best verified option, or its best usable
     * unverified payload (confidence NONE), or null when it has nothing.
     */
    suspend fun discoverFromProvider(input: LyricsTrackInput, providerId: String): LyricsLanguageOption? =
        withContext(Dispatchers.IO) {
            if (input.title.isBlank() || isOfflineProvider()) return@withContext null
            val meta = LyricsMetadataNormalizer.normalize(input)
            val queries = LyricsQueryPlanner.buildPlan(meta)
            if (queries.isEmpty() && meta.youtubeVideoId.isBlank()) return@withContext null
            val provider = providers.firstOrNull { it.providerId == providerId } ?: return@withContext null
            if (!provider.isConfigured() || !provider.supportsInput(meta)) return@withContext null
            val result = try {
                provider.search(meta, queries)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LyricsProviderResult(error = t.message.orEmpty())
            }
            var bestVerified: VerifiedLyricsCandidate? = null
            var bestUnverified: LyricsCandidate? = null
            for (cand in result.candidates) {
                val verified = LyricsMatchVerifier.verifyAndScore(meta, cand)
                if (verified != null) {
                    val current = bestVerified
                    if (current == null ||
                        LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR.compare(verified, current) < 0
                    ) {
                        bestVerified = verified
                    }
                } else if (bestUnverified == null) {
                    val payload = if (cand.isSynced) {
                        LyricsMatchVerifier.validateAndCleanSyncedLrc(cand.rawLyrics)
                            ?: LyricsMatchVerifier.validateAndCleanPlainLyrics(cand.rawLyrics)
                    } else {
                        LyricsMatchVerifier.validateAndCleanPlainLyrics(cand.rawLyrics)
                    }
                    if (payload != null) {
                        bestUnverified = cand.copy(rawLyrics = payload.text, isSynced = payload.isSynced)
                    }
                }
            }
            val verified = bestVerified
            if (verified != null) return@withContext verified.toLanguageOption()
            val unverified = bestUnverified ?: return@withContext null
            val (code, label) = LyricsMetadataNormalizer.detectLyricsLanguage(unverified.rawLyrics)
            LyricsLanguageOption(
                providerId = unverified.providerId,
                languageCode = code,
                languageLabel = label,
                lyrics = unverified.rawLyrics,
                isSynced = unverified.isSynced,
                confidence = LyricsConfidence.NONE,
                score = 0,
                matchedTitle = unverified.matchedTitle,
                matchedArtist = unverified.matchedArtist
            )
        }

    private data class BatchItemOutcome(
        val provider: LyricsProviderClient,
        val result: LyricsProviderResult,
        val elapsedMs: Long
    )

    private suspend fun runProviderBatch(
        batch: List<LyricsProviderClient>,
        meta: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>,
        verifiedOut: MutableList<VerifiedLyricsCandidate>,
        unverifiedOut: MutableList<LyricsCandidate>? = null,
        stopOnHighSynced: Boolean,
        graceAfterWinnerMs: Long = 0L,
        batchDeadlineMs: Long = Long.MAX_VALUE
    ): VerifiedLyricsCandidate? {
        if (batch.isEmpty()) return null
        val concurrencyLimit = maxConcurrencyProvider().coerceIn(1, 8)
        val semaphore = Semaphore(concurrencyLimit)

        return supervisorScope {
            val resultsChannel = Channel<BatchItemOutcome>(batch.size)
            val jobs = batch.map { provider ->
                launch {
                    val outcome = semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val t0 = System.currentTimeMillis()
                        val res = try {
                            provider.search(meta, queries)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            LyricsProviderResult(error = t.message.orEmpty())
                        }
                        BatchItemOutcome(provider, res, (System.currentTimeMillis() - t0).coerceAtLeast(1L))
                    }
                    resultsChannel.send(outcome)
                }
            }

            var earlyBest: VerifiedLyricsCandidate? = null
            var remaining = jobs.size
            val batchStartMs = System.currentTimeMillis()
            var graceDeadlineMs = Long.MAX_VALUE
            try {
                while (remaining > 0) {
                    if (earlyBest != null && graceAfterWinnerMs <= 0L) break
                    val nowMs = System.currentTimeMillis()
                    val deadlineMs = when {
                        earlyBest != null && graceAfterWinnerMs > 0L -> graceDeadlineMs
                        batchDeadlineMs != Long.MAX_VALUE -> batchStartMs + batchDeadlineMs
                        else -> Long.MAX_VALUE
                    }
                    val outcome = if (deadlineMs == Long.MAX_VALUE) {
                        resultsChannel.receive()
                    } else {
                        val waitMs = deadlineMs - nowMs
                        if (waitMs <= 0L) break
                        withTimeoutOrNull(waitMs) { resultsChannel.receive() } ?: break
                    }
                    val (provider, result, elapsedMs) = outcome
                    remaining--

                    if (result.retryAfterMs > 0L) {
                        rateLimitTracker.recordRateLimit(provider.providerId, result.retryAfterMs)
                        LyricsLogger.w(
                            TAG,
                            "Rate-limited provider=${provider.providerId} http=${result.httpStatus} retryAfterMs=${result.retryAfterMs}"
                        )
                    } else {
                        rateLimitTracker.recordOutcome(
                            providerId = provider.providerId,
                            hasCandidates = result.candidates.isNotEmpty(),
                            latencyMs = elapsedMs,
                            httpStatus = result.httpStatus,
                            hadError = result.error.isNotBlank()
                        )
                    }

                    for (cand in result.candidates) {
                        val verified = LyricsMatchVerifier.verifyAndScore(meta, cand)
                        if (verified == null && unverifiedOut != null) {
                            val payload = if (cand.isSynced) {
                                LyricsMatchVerifier.validateAndCleanSyncedLrc(cand.rawLyrics)
                                    ?: LyricsMatchVerifier.validateAndCleanPlainLyrics(cand.rawLyrics)
                            } else {
                                LyricsMatchVerifier.validateAndCleanPlainLyrics(cand.rawLyrics)
                            }
                            if (payload != null) {
                                synchronized(unverifiedOut) {
                                    unverifiedOut.add(
                                        cand.copy(rawLyrics = payload.text, isSynced = payload.isSynced)
                                    )
                                }
                            }
                        }
                        if (verified != null) {
                            synchronized(verifiedOut) { verifiedOut.add(verified) }
                            if (earlyBest == null && stopOnHighSynced &&
                                verified.confidence == LyricsConfidence.HIGH &&
                                verified.isSynced
                            ) {
                                earlyBest = verified
                                if (graceAfterWinnerMs > 0L) {
                                    graceDeadlineMs = System.currentTimeMillis() + graceAfterWinnerMs
                                }
                                break
                            }
                        }
                    }
                }
            } finally {
                jobs.forEach { if (it.isActive) it.cancel() }
                resultsChannel.close()
            }
            earlyBest
        }
    }
}
