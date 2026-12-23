package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import coil.Coil
import coil.request.ImageRequest
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class PrefetchStatus {
    QUEUED,
    PREFETCHING,
    READY_CACHED,
    READY_LOCAL,
    FAILED
}

@androidx.compose.runtime.Immutable
data class PrefetchTrackState(
    val trackId: Long,
    val queueOrder: Int, // 0 = currently playing song, 1..3 = next 3 songs
    val status: PrefetchStatus,
    val progress: Float = 0f,
    val cachedFilePath: String = ""
)

/**
 * Background caching engine that automatically pre-caches the currently playing song (slot 0)
 * AND the next 3 upcoming songs in the queue (slots 1..3) with playback-first cooperative pacing
 * so downloads never starve active ExoPlayer audio buffers or UI scrolling.
 */
class QueuePrefetchCacheManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "QueuePrefetchCache"
        const val PREFETCH_LOOKAHEAD_COUNT = 3
        const val METERED_PREFETCH_LOOKAHEAD_COUNT = 1 // Cap mobile cellular lookahead to immediate next track only
        const val TOTAL_PRECACHE_WINDOW_COUNT = 4 // Current song (0) + Next 3 songs (1..3)
        private const val MAX_CACHE_BYTES = 400L * 1024L * 1024L // 400 MB cap for current + next 3 Hi-Res/FLAC tracks
        private const val MIN_VALID_AUDIO_BYTES = 32_768L
        private const val LRU_TOUCH_THROTTLE_MS = 10L * 60L * 1000L
        private const val MAX_PREFETCH_FAIL_RETRIES = 2
        private const val BASE_PREFETCH_RETRY_COOLDOWN_MS = 15_000L
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
        private val KNOWN_AUDIO_EXTENSIONS = arrayOf("flac", "m4a", "mp3", "ogg", "opus", "aac", "wav")
    }

    private data class PrefetchFailureRecord(
        val failCount: Int,
        val retryAfterMs: Long
    )

    private val cacheDir: File by lazy {
        File(context.cacheDir, "PrefetchAudioCache").apply { mkdirs() }
    }

    private val _prefetchStatusFlow = MutableStateFlow<Map<Long, PrefetchTrackState>>(emptyMap())
    val prefetchStatusFlow: StateFlow<Map<Long, PrefetchTrackState>> = _prefetchStatusFlow.asStateFlow()

    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val cachedFilesByTrackKey = ConcurrentHashMap<String, File>()
    private val lastAccessTouchMsByKey = ConcurrentHashMap<String, Long>()
    private val knownMissingKeys = ConcurrentHashMap.newKeySet<String>()
    private val failureBackoffByTrackId = ConcurrentHashMap<Long, PrefetchFailureRecord>()
    private val cacheMutex = Mutex()
    private var coordinatorJob: Job? = null
    var protectedPathsSupplier: (() -> Set<String>)? = null

    @VisibleForTesting
    internal var settleDelayMs: Long = 900L

    @VisibleForTesting
    internal var meteredNetworkOverrideForTesting: Boolean? = null

    @VisibleForTesting
    internal var dataSaverOverrideForTesting: Boolean? = null

    @VisibleForTesting
    internal var deviceTierOverrideForTesting: com.anuj.obsidian.ui.visualizer.DevicePerformanceTier? = null

    @VisibleForTesting
    internal var nowMsProvider: () -> Long = { System.currentTimeMillis() }

    private fun getTrackKey(track: DownloadedTrack): String {
        val cleanTitle = track.title.trim().lowercase().replace(NON_ALNUM_REGEX, "")
        val cleanArtist = track.artist.trim().lowercase().replace(NON_ALNUM_REGEX, "")
        return if (track.id != 0L) {
            val stableHash = abs("${cleanTitle}_${cleanArtist}".hashCode())
            "${abs(track.id)}_$stableHash"
        } else {
            // Duration separates live/alternate cuts that share the same title and artist.
            "meta_${abs("${cleanTitle}_${cleanArtist}_${track.durationSeconds}".hashCode())}"
        }
    }

    private fun touchCachedFileIfStale(key: String, file: File) {
        val now = System.currentTimeMillis()
        val prevTouch = lastAccessTouchMsByKey[key]
        if (prevTouch == null || now - prevTouch >= LRU_TOUCH_THROTTLE_MS) {
            if (lastAccessTouchMsByKey.size > 512) {
                val it = lastAccessTouchMsByKey.entries.iterator()
                var removed = 0
                while (it.hasNext() && removed < 128) {
                    val entry = it.next()
                    if (now - entry.value >= LRU_TOUCH_THROTTLE_MS || lastAccessTouchMsByKey.size - removed > 512) {
                        it.remove()
                        removed++
                    }
                }
            }
            lastAccessTouchMsByKey[key] = now
            file.setLastModified(now)
        }
    }

    /**
     * Returns the pre-fetched local audio file if this track has already been cached on disk.
     */
    fun getCachedFileForTrack(track: DownloadedTrack, touchLru: Boolean = true): File? {
        val key = getTrackKey(track)
        cachedFilesByTrackKey[key]?.let { file ->
            if (file.exists() && file.length() >= MIN_VALID_AUDIO_BYTES && !file.name.endsWith(".downloading")) {
                if (touchLru) {
                    touchCachedFileIfStale(key, file)
                }
                return file
            } else {
                cachedFilesByTrackKey.remove(key)
                lastAccessTouchMsByKey.remove(key)
            }
        }

        if (knownMissingKeys.contains(key)) {
            findReusableTempMusicFile(track)?.let { tempMusicFile ->
                cachedFilesByTrackKey[key] = tempMusicFile
                knownMissingKeys.remove(key)
                return tempMusicFile
            }
            return null
        }

        // Fast direct stat probe for known audio extensions before falling back to directory listing
        val prefix = "prefetch_${key}."
        for (ext in KNOWN_AUDIO_EXTENSIONS) {
            val candidate = File(cacheDir, "$prefix$ext")
            if (candidate.isFile && candidate.length() >= MIN_VALID_AUDIO_BYTES) {
                if (touchLru) {
                    touchCachedFileIfStale(key, candidate)
                }
                cachedFilesByTrackKey[key] = candidate
                knownMissingKeys.remove(key)
                return candidate
            }
        }

        // Fallback scan for uncommon container extensions after app restart
        val existing = cacheDir.listFiles()?.firstOrNull { f ->
            f.isFile && f.name.startsWith(prefix) && !f.name.endsWith(".downloading") && f.length() >= MIN_VALID_AUDIO_BYTES
        }
        if (existing != null) {
            if (touchLru) {
                touchCachedFileIfStale(key, existing)
            }
            cachedFilesByTrackKey[key] = existing
            knownMissingKeys.remove(key)
            return existing
        }

        // Also reuse validated temporary audio already cached by UnifiedExtractionCoordinator (TempMusic)
        findReusableTempMusicFile(track)?.let { tempMusicFile ->
            cachedFilesByTrackKey[key] = tempMusicFile
            knownMissingKeys.remove(key)
            return tempMusicFile
        }

        if (knownMissingKeys.size > 512) {
            val it = knownMissingKeys.iterator()
            var removed = 0
            while (it.hasNext() && removed < 128) {
                it.next()
                it.remove()
                removed++
            }
        }
        knownMissingKeys.add(key)
        return null
    }

    private fun findReusableTempMusicFile(track: DownloadedTrack): File? {
        val ytVid = UnifiedTrackNormalizer.extractYouTubeVideoId(track.localFilePath)
            .ifBlank { UnifiedTrackNormalizer.extractYouTubeVideoId(track.id.toString()) }
        val primaryKey = TempAudioCacheManager.buildCacheKey(
            videoId = ytVid,
            title = track.title,
            artist = track.artist
        )
        TempAudioCacheManager.findReusableCachedFile(context, primaryKey, track.durationSeconds)?.let { return it }
        if (ytVid.isNotBlank()) {
            val titleKey = TempAudioCacheManager.buildCacheKey(
                videoId = "",
                title = track.title,
                artist = track.artist,
                durationSeconds = track.durationSeconds
            )
            TempAudioCacheManager.findReusableCachedFile(context, titleKey, track.durationSeconds)?.let { return it }
        }
        return null
    }

    fun isTrackCached(track: DownloadedTrack): Boolean {
        return getCachedFileForTrack(track, touchLru = false) != null ||
            ObsidianCacheDataSourceFactory.isTrackCachedInSimpleCache(context, track)
    }

    fun invalidateTrackCache(track: DownloadedTrack) {
        val key = getTrackKey(track)
        val removed = cachedFilesByTrackKey.remove(key)
        lastAccessTouchMsByKey.remove(key)
        knownMissingKeys.add(key)
        failureBackoffByTrackId.remove(track.id)
        if (removed != null && removed.exists()) {
            val cacheCanonical = runCatching { cacheDir.canonicalPath }.getOrNull()
            val fileCanonical = runCatching { removed.canonicalPath }.getOrNull()
            if (cacheCanonical != null && fileCanonical != null &&
                fileCanonical.startsWith(cacheCanonical + File.separator)
            ) {
                runCatching { removed.delete() }
            }
        }
        val prefix = "prefetch_${key}."
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith(prefix)) {
                runCatching { f.delete() }
            }
        }
    }

    private fun isDataSaverRestricted(): Boolean {
        dataSaverOverrideForTesting?.let { return it }
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && cm != null) {
                cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private fun isMeteredNetwork(): Boolean {
        meteredNetworkOverrideForTesting?.let { return it }
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.isActiveNetworkMetered == true
        }.getOrDefault(false)
    }

    private fun shouldSkipDueToFailureCooldown(trackId: Long, nowMs: Long = nowMsProvider()): Boolean {
        val rec = failureBackoffByTrackId[trackId] ?: return false
        return rec.failCount > MAX_PREFETCH_FAIL_RETRIES || nowMs < rec.retryAfterMs
    }

    private fun recordPrefetchFailure(trackId: Long, nowMs: Long = nowMsProvider()) {
        val prev = failureBackoffByTrackId[trackId]
        val nextCount = (prev?.failCount ?: 0) + 1
        val cooldownMs = BASE_PREFETCH_RETRY_COOLDOWN_MS * (1L shl (nextCount - 1).coerceAtMost(3))
        if (failureBackoffByTrackId.size > 256) {
            val it = failureBackoffByTrackId.entries.iterator()
            var removed = 0
            while (it.hasNext() && removed < 64) {
                val entry = it.next().value
                if ((entry.failCount <= MAX_PREFETCH_FAIL_RETRIES && nowMs >= entry.retryAfterMs) ||
                    failureBackoffByTrackId.size - removed > 256
                ) {
                    it.remove()
                    removed++
                }
            }
        }
        failureBackoffByTrackId[trackId] = PrefetchFailureRecord(
            failCount = nextCount,
            retryAfterMs = nowMs + cooldownMs
        )
    }

    private fun clearPrefetchFailure(trackId: Long) {
        failureBackoffByTrackId.remove(trackId)
    }

    /**
     * Builds the ordered precache target list: [currentEntry (order 0)] + up to [maxLookahead] upcoming
     * entries (order 1..3), deduplicated by track id so repeating queues never schedule duplicate downloads.
     *
     * Prioritizes the immediate next track (order 1) BEFORE current track (order 0) when [prioritizeImmediateNext]
     * is true so skipping to Next starts instantaneously without waiting behind an already-streaming current song.
     */
    fun buildPrecacheTargets(
        currentEntry: QueueEntry?,
        upcomingEntries: List<QueueEntry>,
        maxLookahead: Int = PREFETCH_LOOKAHEAD_COUNT,
        prioritizeImmediateNext: Boolean = false
    ): List<Pair<Int, QueueEntry>> {
        val cappedLookahead = maxLookahead.coerceIn(0, PREFETCH_LOOKAHEAD_COUNT)
        val targets = ArrayList<Pair<Int, QueueEntry>>(cappedLookahead + 1)
        val seenIds = HashSet<Long>(cappedLookahead + 2)
        val currentPair = if (currentEntry != null && seenIds.add(currentEntry.track.id)) {
            0 to currentEntry
        } else {
            null
        }
        val upcomingPairs = ArrayList<Pair<Int, QueueEntry>>(cappedLookahead)
        var nextOrder = 1
        for (entry in upcomingEntries) {
            if (nextOrder > cappedLookahead) break
            if (seenIds.add(entry.track.id)) {
                upcomingPairs.add(nextOrder to entry)
                nextOrder++
            }
        }
        if (prioritizeImmediateNext && upcomingPairs.isNotEmpty()) {
            // Immediate next track (slot 1) takes top priority, followed by current (slot 0), then slots 2 & 3.
            targets.add(upcomingPairs[0])
            if (currentPair != null) targets.add(currentPair)
            for (i in 1 until upcomingPairs.size) {
                targets.add(upcomingPairs[i])
            }
        } else {
            if (currentPair != null) targets.add(currentPair)
            targets.addAll(upcomingPairs)
        }
        return targets
    }

    /**
     * Immediately cancels any in-flight lookahead pre-caching when the user switches songs mid-way,
     * while optionally preserving an active download if it happens to be the newly clicked song.
     */
    fun cancelPendingPrefetches(keepTrackId: Long? = null) {
        coordinatorJob?.cancel()
        coordinatorJob = null

        val iterator = activeJobs.entries.iterator()
        while (iterator.hasNext()) {
            val (trackId, job) = iterator.next()
            if (keepTrackId == null || trackId != keepTrackId) {
                job.cancel()
                iterator.remove()
            }
        }

        _prefetchStatusFlow.update { currentMap ->
            if (currentMap.isEmpty()) return@update currentMap
            val updated = LinkedHashMap<Long, PrefetchTrackState>(currentMap.size)
            for ((trackId, state) in currentMap) {
                val keep = (keepTrackId != null && trackId == keepTrackId) ||
                    state.status == PrefetchStatus.READY_LOCAL ||
                    state.status == PrefetchStatus.READY_CACHED
                if (keep) {
                    updated[trackId] = state
                }
            }
            updated
        }
    }

    /**
     * Schedules background pre-caching of the currently playing song (slot 0) AND the next
     * [PREFETCH_LOOKAHEAD_COUNT] (3) upcoming songs in the queue.
     */
    fun scheduleCurrentAndNextThreePrefetch(
        currentEntry: QueueEntry?,
        upcomingEntries: List<QueueEntry>,
        isOfflineMode: Boolean,
        getRegisteredStreamUrl: (DownloadedTrack) -> String?,
        onTrackPrefetched: (QueueEntry, File) -> Unit,
        shouldContinue: () -> Boolean = { true },
        shouldPauseForPlaybackOrUi: () -> Boolean = { false }
    ) {
        scheduleNextThreePrefetch(
            upcomingEntries = upcomingEntries,
            isOfflineMode = isOfflineMode,
            getRegisteredStreamUrl = getRegisteredStreamUrl,
            onTrackPrefetched = onTrackPrefetched,
            shouldContinue = shouldContinue,
            currentEntry = currentEntry,
            shouldPauseForPlaybackOrUi = shouldPauseForPlaybackOrUi
        )
    }

    private fun resolveAdaptiveMaxCacheBytes(): Long {
        val tier = deviceTierOverrideForTesting ?: runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(context)
        }.getOrDefault(com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED)
        return when (tier) {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO -> 100L * 1024L * 1024L
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> 200L * 1024L * 1024L
            else -> MAX_CACHE_BYTES
        }
    }

    private fun resolveEffectiveLookaheadCount(): Int {
        if (isDataSaverRestricted()) return 0
        val networkCap = if (isMeteredNetwork()) METERED_PREFETCH_LOOKAHEAD_COUNT else PREFETCH_LOOKAHEAD_COUNT
        val tier = deviceTierOverrideForTesting ?: runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(context)
        }.getOrDefault(com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED)
        val deviceCap = when (tier) {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO -> 1
            com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> 2
            else -> PREFETCH_LOOKAHEAD_COUNT
        }
        return minOf(networkCap, deviceCap)
    }

    /**
     * Automatically schedules background pre-caching of the current song (if provided, order 0)
     * plus up to [PREFETCH_LOOKAHEAD_COUNT] (3) upcoming tracks in the queue while playback stays smooth.
     */
    fun scheduleNextThreePrefetch(
        upcomingEntries: List<QueueEntry>,
        isOfflineMode: Boolean,
        getRegisteredStreamUrl: (DownloadedTrack) -> String?,
        onTrackPrefetched: (QueueEntry, File) -> Unit,
        shouldContinue: () -> Boolean = { true },
        currentEntry: QueueEntry? = null,
        shouldPauseForPlaybackOrUi: () -> Boolean = { false }
    ) {
        val dataSaverActive = isDataSaverRestricted()
        val effectiveLookahead = resolveEffectiveLookaheadCount()
        // Always prioritize immediate next track (slot 1) first so track transitions start instantaneously
        // while still preserving current-song (slot 0) and next-3 (slots 1..3) coverage.
        val orderedTargets = buildPrecacheTargets(
            currentEntry = currentEntry,
            upcomingEntries = upcomingEntries,
            maxLookahead = effectiveLookahead,
            prioritizeImmediateNext = true
        )
        val targetTrackIds = HashSet<Long>(orderedTargets.size).apply {
            for (target in orderedTargets) {
                add(target.second.track.id)
            }
        }

        // Cancel any in-flight downloads for tracks no longer in the active prefetch window
        val iterator = activeJobs.entries.iterator()
        while (iterator.hasNext()) {
            val (trackId, job) = iterator.next()
            if (trackId !in targetTrackIds) {
                job.cancel()
                iterator.remove()
            }
        }

        // Prune status map to only the active window without blocking the calling thread on disk I/O
        _prefetchStatusFlow.update { currentMap ->
            val updated = LinkedHashMap<Long, PrefetchTrackState>(orderedTargets.size)
            for ((order, entry) in orderedTargets) {
                val t = entry.track
                val existing = currentMap[t.id]
                val memCachedFile = cachedFilesByTrackKey[getTrackKey(t)]
                updated[t.id] = when {
                    existing != null && (existing.status == PrefetchStatus.READY_LOCAL || existing.status == PrefetchStatus.READY_CACHED || existing.status == PrefetchStatus.PREFETCHING) ->
                        existing.copy(queueOrder = order)
                    memCachedFile != null -> PrefetchTrackState(
                        trackId = t.id,
                        queueOrder = order,
                        status = PrefetchStatus.READY_CACHED,
                        progress = 1f,
                        cachedFilePath = memCachedFile.absolutePath
                    )
                    else -> PrefetchTrackState(
                        trackId = t.id,
                        queueOrder = order,
                        status = PrefetchStatus.QUEUED,
                        progress = 0f
                    )
                }
            }
            updated
        }

        if (orderedTargets.isEmpty() || !shouldContinue()) return

        coordinatorJob?.cancel()
        coordinatorJob = scope.launch(Dispatchers.IO) {
            // Brief settle window so track startup, initial ExoPlayer HTTP burst, and UI transitions stay 100% glitch-free
            val initialDelay = settleDelayMs.coerceAtLeast(0L)
            if (initialDelay > 0L) {
                kotlinx.coroutines.delay(initialDelay)
            }
            ensureActive()
            if (!shouldContinue()) return@launch

            // Pre-warm only the single immediate next track's artwork when UI is idle and device has headroom
            val perfBudget = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
            val firstUpcoming = orderedTargets.firstOrNull { it.first == 1 }?.second?.track
            if (firstUpcoming != null &&
                !isOfflineMode &&
                !dataSaverActive &&
                !perfBudget.isReducedMotion &&
                perfBudget.tier != com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW &&
                !com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isListScrollingActive &&
                isDirectLocalDiskTrack(firstUpcoming) == null
            ) {
                prewarmArtwork(firstUpcoming)
            }

            // Sequentially pre-cache in priority order (immediate next #1 first, then current #0, then #2, #3)
            for ((order, entry) in orderedTargets) {
                ensureActive()
                if (!shouldContinue()) return@launch
                val track = entry.track

                // 1. Check if already a local file on device storage
                val localDiskFile = isDirectLocalDiskTrack(track)
                if (localDiskFile != null) {
                    clearPrefetchFailure(track.id)
                    updateTrackState(
                        trackId = track.id,
                        queueOrder = order,
                        status = PrefetchStatus.READY_LOCAL,
                        progress = 1f,
                        cachedFilePath = localDiskFile.absolutePath
                    )
                    continue
                }

                // 2. Check if already in PrefetchAudioCache, TempMusic, or Media3 SimpleCache
                val alreadyCached = getCachedFileForTrack(track)
                if (alreadyCached != null) {
                    clearPrefetchFailure(track.id)
                    updateTrackState(
                        trackId = track.id,
                        queueOrder = order,
                        status = PrefetchStatus.READY_CACHED,
                        progress = 1f,
                        cachedFilePath = alreadyCached.absolutePath
                    )
                    if (shouldContinue()) {
                        onTrackPrefetched(entry, alreadyCached)
                    }
                    continue
                }
                val media3CacheKey = ObsidianCacheDataSourceFactory.buildTrackCacheKey(track)
                if (ObsidianCacheDataSourceFactory.isTrackFullyCachedInSimpleCache(context, media3CacheKey)) {
                    clearPrefetchFailure(track.id)
                    updateTrackState(
                        trackId = track.id,
                        queueOrder = order,
                        status = PrefetchStatus.READY_CACHED,
                        progress = 1f,
                        cachedFilePath = "simplecache://$media3CacheKey"
                    )
                    continue
                }

                if (isOfflineMode || dataSaverActive) continue

                // Skip tracks still inside exponential failure cooldown so failed prefetches recover cleanly without hammering
                if (shouldSkipDueToFailureCooldown(track.id)) {
                    updateTrackState(
                        trackId = track.id,
                        queueOrder = order,
                        status = PrefetchStatus.FAILED,
                        progress = 0f
                    )
                    continue
                }

                // Wait cleanly if ExoPlayer is currently buffering or UI is scrolling/animating so playback never cracks
                var waitTicks = 0
                while (shouldPauseForPlaybackOrUi() && waitTicks < 45) {
                    ensureActive()
                    if (!shouldContinue()) return@launch
                    kotlinx.coroutines.delay(200L)
                    waitTicks++
                }

                // 3. If a job is already actively downloading this track, wait for it before starting the next one
                val existingJob = activeJobs[track.id]
                if (existingJob != null && existingJob.isActive) {
                    try {
                        existingJob.join()
                    } catch (e: CancellationException) {
                        if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive != true) throw e
                        if (com.anuj.obsidian.BuildConfig.DEBUG) {
                            Log.d(TAG, "Existing prefetch job join cancelled: ${e.message}")
                        }
                    }
                    continue
                }

                // 4. Launch cooperative background download job for this track with atomic activeJobs registration
                var jobRef: Job? = null
                val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        ensureActive()
                        if (!shouldContinue()) return@launch
                        updateTrackState(
                            trackId = track.id,
                            queueOrder = order,
                            status = PrefetchStatus.PREFETCHING,
                            progress = 0.04f
                        )

                        val key = getTrackKey(track)
                        val tempFile = File(cacheDir, "prefetch_${key}.downloading")

                        val registeredUrl = getRegisteredStreamUrl(track).orEmpty()
                        val initialStreamCandidates = when {
                            registeredUrl.startsWith("http") -> registeredUrl
                            track.localFilePath.startsWith("http") -> track.localFilePath
                            else -> com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager
                                .resolveStreamUrl(track.localFilePath).orEmpty()
                        }

                        val searchItem = SearchResultItem(
                            id = track.id.toString(),
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            durationSeconds = track.durationSeconds.coerceAtLeast(180),
                            coverUrl = track.albumArtUrl,
                            bitDepth = track.bitDepth.ifBlank { "16-bit" },
                            sampleRate = track.sampleRate.ifBlank { "44.1 kHz" },
                            provider = track.providerSource.ifBlank { "Lossless" },
                            isrc = track.isrc,
                            streamUrl = initialStreamCandidates
                        )

                        var lastReportedProgress = 0.04f

                        // Fast path: pre-cache direct HTTPS FLAC/audio streams directly into Media3's shared SimpleCache
                        // via ObsidianCacheDataSourceFactory + CacheWriter. Reuses bytes already buffered by ExoPlayer
                        // for the currently playing song (order=0) with zero duplicate download.
                        val directSimpleCacheUrl = initialStreamCandidates
                            .split(",")
                            .map { it.trim() }
                            .firstOrNull { url ->
                                url.startsWith("https://", ignoreCase = true) &&
                                    MusicApiService.isSafeFullLengthUrl(url) &&
                                    !url.contains(".m3u8", ignoreCase = true) &&
                                    !url.contains(".mpd", ignoreCase = true)
                            }
                        if (directSimpleCacheUrl != null) {
                            val cachedInSimpleCache = ObsidianCacheDataSourceFactory.precacheToSimpleCache(
                                context = context,
                                uri = Uri.parse(directSimpleCacheUrl),
                                cacheKey = media3CacheKey,
                                shouldContinue = shouldContinue,
                                shouldPauseForPlaybackOrUi = shouldPauseForPlaybackOrUi,
                                onProgress = { progress, _, _ ->
                                    if (!shouldContinue()) return@precacheToSimpleCache
                                    val clamped = progress.coerceIn(0.05f, 0.99f)
                                    if (clamped - lastReportedProgress >= 0.08f || clamped >= 0.99f) {
                                        lastReportedProgress = clamped
                                        updateTrackState(
                                            trackId = track.id,
                                            queueOrder = order,
                                            status = PrefetchStatus.PREFETCHING,
                                            progress = clamped
                                        )
                                    }
                                }
                            )
                            ensureActive()
                            if (!shouldContinue()) return@launch
                            if (cachedInSimpleCache) {
                                clearPrefetchFailure(track.id)
                                updateTrackState(
                                    trackId = track.id,
                                    queueOrder = order,
                                    status = PrefetchStatus.READY_CACHED,
                                    progress = 1f,
                                    cachedFilePath = "simplecache://$media3CacheKey"
                                )
                                if (com.anuj.obsidian.BuildConfig.DEBUG) {
                                    val slotLabel = if (order == 0) "current song" else "upcoming song #$order"
                                    val cachedKb = ObsidianCacheDataSourceFactory.getCachedBytes(context, media3CacheKey) / 1024L
                                    Log.d(TAG, "SimpleCache pre-cached $slotLabel '${track.title}' ($cachedKb KB, key=$media3CacheKey)")
                                }
                                return@launch
                            }
                        }

                        val downloadedOk = FlacStreamBufferManager.streamAndRecoverFullAudio(
                            item = searchItem,
                            outputFile = tempFile,
                            onProgress = { progress, _, _, _ ->
                                if (!shouldContinue()) return@streamAndRecoverFullAudio
                                val clamped = progress.coerceIn(0.05f, 0.98f)
                                if (clamped - lastReportedProgress >= 0.08f || clamped >= 0.98f) {
                                    lastReportedProgress = clamped
                                    updateTrackState(
                                        trackId = track.id,
                                        queueOrder = order,
                                        status = PrefetchStatus.PREFETCHING,
                                        progress = clamped
                                    )
                                }
                            },
                            isBackgroundPrefetch = true,
                            shouldPauseDownload = {
                                !shouldContinue() || shouldPauseForPlaybackOrUi()
                            }
                        )

                        ensureActive()
                        if (!shouldContinue()) {
                            if (tempFile.exists()) tempFile.delete()
                            return@launch
                        }

                        if (downloadedOk && tempFile.exists() && tempFile.length() >= MIN_VALID_AUDIO_BYTES) {
                            val container = FlacStreamBufferManager.detectAudioContainer(tempFile)
                            val finalFile = File(cacheDir, "prefetch_${key}.${container.extension}")
                            if (finalFile.exists()) {
                                finalFile.delete()
                            }
                            val renamed = tempFile.renameTo(finalFile)
                            val readyFile = if (renamed && finalFile.exists()) finalFile else tempFile

                            val touchNow = System.currentTimeMillis()
                            readyFile.setLastModified(touchNow)
                            lastAccessTouchMsByKey[key] = touchNow
                            cachedFilesByTrackKey[key] = readyFile
                            knownMissingKeys.remove(key)
                            clearPrefetchFailure(track.id)

                            updateTrackState(
                                trackId = track.id,
                                queueOrder = order,
                                status = PrefetchStatus.READY_CACHED,
                                progress = 1f,
                                cachedFilePath = readyFile.absolutePath
                            )

                            if (com.anuj.obsidian.BuildConfig.DEBUG) {
                                val slotLabel = if (order == 0) "current song" else "upcoming song #$order"
                                Log.d(TAG, "Pre-cached $slotLabel '${track.title}' -> ${readyFile.name} (${readyFile.length() / 1024} KB)")
                            }
                            if (shouldContinue()) {
                                onTrackPrefetched(entry, readyFile)
                            }
                            trimCacheIfNeeded()
                        } else {
                            if (tempFile.exists()) tempFile.delete()
                            ensureActive()
                            if (!shouldContinue()) return@launch
                            // Fallback: even if full file pre-cache failed, pre-resolve and warm stream URL
                            val fallbackUrl = MusicApiService.selectFirstWorkingStreamUrl(searchItem)
                                .split(",")
                                .map { it.trim() }
                                .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                                .orEmpty()
                            ensureActive()
                            if (!shouldContinue()) return@launch
                            if (fallbackUrl.isNotBlank()) {
                                clearPrefetchFailure(track.id)
                                updateTrackState(
                                    trackId = track.id,
                                    queueOrder = order,
                                    status = PrefetchStatus.READY_CACHED,
                                    progress = 1f,
                                    cachedFilePath = fallbackUrl
                                )
                            } else {
                                recordPrefetchFailure(track.id)
                                updateTrackState(
                                    trackId = track.id,
                                    queueOrder = order,
                                    status = PrefetchStatus.FAILED,
                                    progress = 0f
                                )
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "Pre-cache failed for '${track.title}': ${e.message}")
                        recordPrefetchFailure(track.id)
                        if (shouldContinue()) {
                            updateTrackState(
                                trackId = track.id,
                                queueOrder = order,
                                status = PrefetchStatus.FAILED,
                                progress = 0f
                            )
                        }
                    } finally {
                        jobRef?.let { activeJobs.remove(track.id, it) } ?: activeJobs.remove(track.id)
                    }
                }

                jobRef = job
                activeJobs[track.id] = job
                job.start()
                try {
                    job.join()
                } catch (e: CancellationException) {
                    job.cancel()
                    throw e
                }
            }
        }
    }

    private fun isDirectLocalDiskTrack(track: DownloadedTrack): File? {
        val path = track.localFilePath.trim()
        if (path.startsWith("/") && !path.endsWith(".downloading")) {
            val f = File(path)
            if (f.exists() && f.length() >= MIN_VALID_AUDIO_BYTES) {
                return f
            }
        }
        return null
    }

    private fun prewarmArtwork(track: DownloadedTrack) {
        try {
            if (track.albumArtUrl.isBlank() && track.localFilePath.isBlank()) return
            val request = ImageRequest.Builder(context)
                .data(track)
                .memoryCacheKey("peek_art_${track.id}_${track.albumArtUrl}")
                .size(320)
                .precision(coil.size.Precision.INEXACT)
                .allowRgb565(true)
                .build()
            Coil.imageLoader(context).enqueue(request)
        } catch (e: Exception) {
            if (com.anuj.obsidian.BuildConfig.DEBUG) {
                Log.d(TAG, "prewarmArtwork notice: ${e.message}")
            }
        }
    }

    private fun updateTrackState(
        trackId: Long,
        queueOrder: Int,
        status: PrefetchStatus,
        progress: Float,
        cachedFilePath: String = ""
    ) {
        val nextState = PrefetchTrackState(
            trackId = trackId,
            queueOrder = queueOrder,
            status = status,
            progress = progress,
            cachedFilePath = cachedFilePath
        )
        _prefetchStatusFlow.update { current ->
            if (current[trackId] == nextState) {
                current
            } else {
                val mut = LinkedHashMap(current)
                mut[trackId] = nextState
                mut
            }
        }
    }

    private data class CachedFileMeta(
        val file: File,
        val lastModified: Long,
        val length: Long
    )

    private suspend fun trimCacheIfNeeded() {
        cacheMutex.withLock {
            try {
                val rawFiles = cacheDir.listFiles() ?: return
                val candidates = ArrayList<CachedFileMeta>(rawFiles.size)
                for (f in rawFiles) {
                    if (f.isFile && !f.name.endsWith(".downloading")) {
                        candidates.add(CachedFileMeta(f, f.lastModified(), f.length()))
                    }
                }
                if (candidates.isEmpty()) return
                candidates.sortWith(compareByDescending { it.lastModified })

                var totalBytes = 0L
                val statusMap = _prefetchStatusFlow.value
                val extraProtected = protectedPathsSupplier?.invoke() ?: emptySet()
                val allProtected = HashSet<String>(statusMap.size + extraProtected.size).apply {
                    for (st in statusMap.values) {
                        if (st.cachedFilePath.isNotEmpty()) add(st.cachedFilePath)
                    }
                    addAll(extraProtected)
                }

                val maxCacheBytes = resolveAdaptiveMaxCacheBytes()
                for (meta in candidates) {
                    totalBytes += meta.length
                    if (totalBytes > maxCacheBytes) {
                        val absPath = meta.file.absolutePath
                        if (absPath !in allProtected && meta.file.delete()) {
                            totalBytes -= meta.length
                            cachedFilesByTrackKey.entries.removeIf { it.value.absolutePath == absPath }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cache trim note: ${e.message}")
            }
        }
    }

    fun release() {
        coordinatorJob?.cancel()
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
