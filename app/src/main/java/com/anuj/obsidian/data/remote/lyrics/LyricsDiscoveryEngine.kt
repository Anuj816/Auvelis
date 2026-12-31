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

        val verifiedPool = ArrayList<VerifiedLyricsCandidate>(12)
        val activeProviders = providers.filter { provider ->
            provider.isConfigured() &&
                provider.supportsInput(meta) &&
                !rateLimitTracker.isProviderCoolingDown(provider.providerId)
        }

        // Tier 1: Primary synced & high-coverage catalogs. Collect with a grace
        // window after the first HIGH synced winner so alternate providers still
        // land in the pool (powers the lyrics-source switcher) instead of being
        // cancelled the moment the fastest provider answers.
        val tier1 = rateLimitTracker.sortByHealth(activeProviders.filter { it.tier <= 1 })
        val tier1Winner = runProviderBatch(
            batch = tier1,
            meta = meta,
            queries = queries,
            verifiedOut = verifiedPool,
            stopOnHighSynced = true,
            graceAfterWinnerMs = 3_000L,
            batchDeadlineMs = 9_000L
        )

        val bestAfterTier1 = verifiedPool.minWithOrNull(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
        // Tier 2: Extended synced regional/community catalogs.
        // If Tier 1 already secured HIGH plain lyrics, only check Tier 2 providers that can upgrade to synced LRC.
        // When Tier 1 already won synced, Tier 2 still runs briefly as alternates
        // enrichment (more provider/language choices); its winner does not replace Tier 1's.
        val tier2Raw = if (bestAfterTier1?.confidence == LyricsConfidence.HIGH) {
            activeProviders.filter { it.tier == 2 && it.supportsSynced }
        } else {
            activeProviders.filter { it.tier == 2 }
        }
        val tier2 = rateLimitTracker.sortByHealth(tier2Raw)
        var tier2Winner: VerifiedLyricsCandidate? = null
        if (tier2.isNotEmpty()) {
            tier2Winner = runProviderBatch(
                batch = tier2,
                meta = meta,
                queries = queries,
                verifiedOut = verifiedPool,
                stopOnHighSynced = true,
                graceAfterWinnerMs = 1_500L,
                batchDeadlineMs = 6_000L
            )
        }
        val tierWinner = tier1Winner ?: tier2Winner
        if (tierWinner != null && tier1Winner != null) {
            return@withContext commitWinner(meta, tierWinner, verifiedPool)
        }
        if (tierWinner != null && bestAfterTier1?.isSynced == true) {
            return@withContext commitWinner(meta, tierWinner, verifiedPool)
        }

        // Tier 3: Plain-text fallbacks (ONLY if neither Tier 1 nor Tier 2 reached HIGH confidence!)
        val bestAfterTier2 = verifiedPool.minWithOrNull(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
        if (bestAfterTier2 == null || bestAfterTier2.confidence != LyricsConfidence.HIGH) {
            var expandedQueries = queries
            if (bestAfterTier2 == null && geniusMetadataHelper?.isConfigured() == true) {
                val hint = geniusMetadataHelper.discoverCanonicalMetadata(meta)
                if (hint != null && (!hint.title.equals(meta.cleanTitle, true) || !hint.artist.equals(meta.primaryArtist, true))) {
                    expandedQueries = (queries + LyricsSearchQuery(
                        title = hint.title,
                        artist = hint.artist,
                        label = "genius_metadata_hint",
                        priority = 8
                    )).distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }
                }
            }

            val tier3 = rateLimitTracker.sortByHealth(activeProviders.filter { it.tier >= 3 })
            if (tier3.isNotEmpty()) {
                runProviderBatch(
                    batch = tier3,
                    meta = meta,
                    queries = expandedQueries,
                    verifiedOut = verifiedPool,
                    stopOnHighSynced = true
                )
            }
        }

        val winner = verifiedPool.minWithOrNull(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
        if (winner != null) {
            return@withContext commitWinner(meta, winner, verifiedPool)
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
        pool: List<VerifiedLyricsCandidate>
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
            alternates = buildLanguageOptions(winner, pool)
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
    private fun buildLanguageOptions(
        winner: VerifiedLyricsCandidate,
        pool: List<VerifiedLyricsCandidate>
    ): List<LyricsLanguageOption> {
        fun VerifiedLyricsCandidate.toOption(): LyricsLanguageOption {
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
        val rest = pool
            .filter { it !== winner }
            .sortedWith(LyricsMatchVerifier.CANDIDATE_RANK_COMPARATOR)
            .distinctBy { it.candidate.providerId to it.cleanedLyrics.hashCode() }
        val options = ArrayList<LyricsLanguageOption>(minOf(pool.size, 12))
        options.add(winner.toOption())
        for (candidate in rest) {
            if (options.size >= 12) break
            options.add(candidate.toOption())
        }
        return options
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
                        if (verified != null) {
                            verifiedOut.add(verified)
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
