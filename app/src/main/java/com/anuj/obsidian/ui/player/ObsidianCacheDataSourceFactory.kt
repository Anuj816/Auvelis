package com.anuj.obsidian.ui.player

import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.PriorityTaskManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.PriorityDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.nas.PrivateLanHttpDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Custom Media3 [DataSource.Factory] backed by a shared [SimpleCache] instance tuned specifically
 * for high-bitrate FLAC / Hi-Res audio streaming and disk-based pre-caching.
 *
 * Key properties:
 * 1. **Single Unified Disk Cache (512 MB LRU)**: Playback and background pre-caching share the
 *    exact same [SimpleCache] and deterministic [CacheKeyFactory], eliminating duplicate downloads
 *    of the currently playing track and allowing instant disk-backed seeks & gapless transitions.
 * 2. **Atomic Consumer Lease Ownership**: Every player, [CacheDataSource], [CacheWriter], and
 *    cache metadata query acquires a [CacheConsumerLease] under [cacheLifecycleLock] before
 *    observing or retaining a [SimpleCache] reference so concurrent cache resets can never release
 *    or delete `exo_media_cache` underneath an active consumer.
 * 3. **4 MB Contiguous FLAC Fragments + 256 KB Sink Buffer**: Minimizes flash storage write
 *    amplification and file-descriptor churn when caching 30–80 MB lossless FLAC tracks.
 * 4. **Playback-First Priority Arbitration**: Uses Media3's [PriorityTaskManager] so live
 *    playback ([C.PRIORITY_PLAYBACK]) always preempts background pre-caching ([C.PRIORITY_DOWNLOAD]).
 * 5. **Zero-Stutter Fallback**: Uses [CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR] and gracefully
 *    falls back to upstream streaming if disk cache initialization fails.
 */
@OptIn(UnstableApi::class)
class ObsidianCacheDataSourceFactory(
    private val context: Context,
    private val simpleCache: SimpleCache? = null,
    private val upstreamFactory: DataSource.Factory = buildDefaultUpstreamFactory(context),
    private val cachePriority: Int = C.PRIORITY_PLAYBACK,
    private val readOnly: Boolean = false
) : DataSource.Factory {

    override fun createDataSource(): DataSource {
        // Playback itself always has top priority (ExoPlayer registers C.PRIORITY_PLAYBACK on
        // priorityTaskManager to preempt background C.PRIORITY_DOWNLOAD pre-caching). Do not wrap
        // playback upstream in PriorityDataSource so paused prepare / secondary-deck cueing can
        // never fail with PriorityTooLowException when no priority task is currently registered.
        val resolvedUpstream: DataSource.Factory = if (cachePriority == C.PRIORITY_PLAYBACK) {
            upstreamFactory
        } else {
            PriorityDataSource.Factory(
                upstreamFactory,
                priorityTaskManager,
                cachePriority
            )
        }

        return try {
            val directUpstream = upstreamFactory.createDataSource()
            RoutingCacheBypassDataSource(
                context = context.applicationContext ?: context,
                explicitCache = simpleCache,
                directUpstream = directUpstream,
                resolvedUpstreamFactory = resolvedUpstream,
                readOnly = readOnly
            )
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.createDataSource")
            Log.e(TAG, "Falling back to upstream DataSource due to cache init error: ${e.message}")
            upstreamFactory.createDataSource()
        }
    }

    /**
     * Routes local (`file://`, `content://`, `asset://`, `android.resource://`) and local-network
     * HTTP URIs directly to [directUpstream] so local/SAF/NAS playback never locks or evicts
     * the 512 MB [SimpleCache] reserved for remote internet streams.
     *
     * For cacheable remote streams, atomically acquires a [CacheConsumerKind.DATA_SOURCE] lease
     * alongside [SimpleCache] under [cacheLifecycleLock] before opening [CacheDataSource], and
     * releases that lease in [close] or on any [open] failure.
     */
    private class RoutingCacheBypassDataSource(
        private val context: Context,
        private val explicitCache: SimpleCache?,
        private val directUpstream: DataSource,
        private val resolvedUpstreamFactory: DataSource.Factory,
        private val readOnly: Boolean
    ) : DataSource {
        private val transferListeners = ArrayList<androidx.media3.datasource.TransferListener>()
        private var activeSource: DataSource? = null
        private var activeLease: CacheConsumerLease? = null

        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            transferListeners.add(transferListener)
            directUpstream.addTransferListener(transferListener)
            activeSource?.takeIf { it !== directUpstream }?.addTransferListener(transferListener)
        }

        private fun createCacheDataSourceFor(cache: SimpleCache): CacheDataSource {
            val sinkFactory: CacheDataSink.Factory? = if (readOnly) {
                null
            } else {
                CacheDataSink.Factory()
                    .setCache(cache)
                    .setFragmentSize(FLAC_CACHE_FRAGMENT_SIZE_BYTES)
                    .setBufferSize(FLAC_CACHE_SINK_BUFFER_BYTES)
            }
            val source = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(resolvedUpstreamFactory)
                .setCacheReadDataSourceFactory(FILE_READ_DATA_SOURCE_FACTORY)
                .setCacheWriteDataSinkFactory(sinkFactory)
                .setCacheKeyFactory(OBSIDIAN_CACHE_KEY_FACTORY)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
            for (listener in transferListeners) {
                source.addTransferListener(listener)
            }
            return source
        }

        override fun open(dataSpec: DataSpec): Long {
            val useCache = shouldUseDiskCacheForUri(dataSpec.uri)
            if (!useCache) {
                activeSource = directUpstream
                return try {
                    directUpstream.open(dataSpec)
                } catch (t: Throwable) {
                    activeSource = null
                    throw t
                }
            }

            // Atomically obtain a DATA_SOURCE lease and SimpleCache reference under cacheLifecycleLock
            // so a concurrent cache reset cannot release SimpleCache while this DataSource is open.
            val acquiredLease: CacheConsumerLease
            val cache: SimpleCache
            if (explicitCache != null) {
                acquiredLease = acquireConsumerLease(CacheConsumerKind.DATA_SOURCE)
                cache = explicitCache
            } else {
                val acquired = acquireCacheWithLease(context, CacheConsumerKind.DATA_SOURCE)
                if (acquired == null) {
                    activeSource = directUpstream
                    return try {
                        directUpstream.open(dataSpec)
                    } catch (t: Throwable) {
                        activeSource = null
                        throw t
                    }
                }
                acquiredLease = acquired.lease
                cache = acquired.cache
            }

            val cachedSource = try {
                createCacheDataSourceFor(cache)
            } catch (e: Exception) {
                acquiredLease.close()
                ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.open.createCacheSource")
                activeSource = directUpstream
                return try {
                    directUpstream.open(dataSpec)
                } catch (t: Throwable) {
                    activeSource = null
                    throw t
                }
            }

            activeLease = acquiredLease
            activeSource = cachedSource
            return try {
                cachedSource.open(dataSpec)
            } catch (t: Throwable) {
                activeSource = null
                activeLease = null
                runCatching { cachedSource.close() }
                acquiredLease.close()
                throw t
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val source = activeSource ?: throw IOException("DataSource is not open")
            return source.read(buffer, offset, length)
        }

        override fun getUri(): Uri? = activeSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> {
            return activeSource?.responseHeaders ?: emptyMap()
        }

        override fun close() {
            val sourceToClose = activeSource
            val leaseToClose = activeLease
            activeSource = null
            activeLease = null
            try {
                sourceToClose?.close()
            } finally {
                leaseToClose?.close()
            }
        }
    }

    /**
     * Creates a dedicated [CacheDataSource] configured for low-priority background [CacheWriter]
     * disk pre-caching of current + upcoming FLAC tracks.
     * Callers MUST hold an active [CacheConsumerLease] when passing or retaining [simpleCache].
     */
    fun createPrefetchCacheDataSource(leasedCache: SimpleCache? = null): CacheDataSource? {
        val cache = leasedCache ?: simpleCache ?: getOrCreateSimpleCache(context) ?: return null
        val prioritizedUpstream = PriorityDataSource.Factory(
            upstreamFactory,
            priorityTaskManager,
            C.PRIORITY_DOWNLOAD
        )
        val sinkFactory = CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(FLAC_CACHE_FRAGMENT_SIZE_BYTES)
            .setBufferSize(FLAC_CACHE_SINK_BUFFER_BYTES)

        return try {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(prioritizedUpstream)
                .setCacheReadDataSourceFactory(FILE_READ_DATA_SOURCE_FACTORY)
                .setCacheWriteDataSinkFactory(sinkFactory)
                .setCacheKeyFactory(OBSIDIAN_CACHE_KEY_FACTORY)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSourceForDownloading()
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.createPrefetchCacheDataSource")
            null
        }
    }

    enum class CacheConsumerKind {
        PLAYER,
        DATA_SOURCE,
        CACHE_WRITER,
        QUERY
    }

    /**
     * Idempotent ownership lease registered atomically under [cacheLifecycleLock].
     * While any [CacheConsumerLease] is active, [releaseSharedCacheIfIdle] and
     * [resetSharedCacheSafelyBlocking] refuse to release or delete [SimpleCache].
     */
    class CacheConsumerLease internal constructor(
        val kind: CacheConsumerKind,
        private val onRelease: (CacheConsumerLease) -> Unit
    ) : Closeable {
        private val released = AtomicBoolean(false)

        val isActive: Boolean
            get() = !released.get()

        override fun close() {
            if (released.compareAndSet(false, true)) {
                onRelease(this)
            }
        }
    }

    /**
     * Pairs an initialized shared [SimpleCache] with the [CacheConsumerLease] acquired atomically
     * under [cacheLifecycleLock] before exposing [cache] to the caller.
     */
    data class AcquiredCache(
        val cache: SimpleCache,
        val lease: CacheConsumerLease
    ) : Closeable {
        override fun close() = lease.close()
    }

    data class CacheResetResult(
        val performed: Boolean,
        val freedBytes: Long,
        val recreated: Boolean,
        val skippedReason: String? = null
    )

    companion object {
        private const val TAG = "ObsidianCacheDSFactory"
        const val CACHE_DIR_NAME = "exo_media_cache"
        const val MAX_SIMPLE_CACHE_BYTES = 512L * 1024L * 1024L // 512 MB LRU disk cache for Hi-Res FLAC
        const val FLAC_CACHE_FRAGMENT_SIZE_BYTES = 4L * 1024L * 1024L // 4 MB contiguous fragments
        const val FLAC_CACHE_SINK_BUFFER_BYTES = 256 * 1024 // 256 KB write buffer
        private const val PRECACHE_COPY_BUFFER_BYTES = 64 * 1024 // 64 KB CacheWriter copy buffer
        private const val MIN_COMPLETE_FALLBACK_BYTES = 64 * 1024L
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
        private val FILE_READ_DATA_SOURCE_FACTORY = FileDataSource.Factory()

        @JvmStatic
        internal fun shouldUseDiskCacheForUri(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host ?: return false
            return !com.anuj.obsidian.data.model.TrackSourceResolver.isLiteralPrivateOrLocalHost(host)
        }

        /**
         * Shared Media3 [PriorityTaskManager] coordinating live playback ([C.PRIORITY_PLAYBACK])
         * against background [CacheWriter] pre-caching ([C.PRIORITY_DOWNLOAD]).
         */
        val priorityTaskManager: PriorityTaskManager = PriorityTaskManager()

        /**
         * Deterministic [CacheKeyFactory] honoring explicit `DataSpec.key` (set by
         * [ObsidianMediaItemFactory] for remote tracks) so rotating stream CDN query tokens
         * still hit the exact same cached FLAC bytes on disk.
         */
        val OBSIDIAN_CACHE_KEY_FACTORY: CacheKeyFactory = CacheKeyFactory { dataSpec: DataSpec ->
            val explicitKey = dataSpec.key
            if (!explicitKey.isNullOrBlank()) {
                explicitKey
            } else {
                dataSpec.uri.toString()
            }
        }

        private val cacheLifecycleLock = Any()

        // Guarded exclusively by cacheLifecycleLock for atomic lease & reset coordination.
        private val activeConsumerLeases = HashSet<CacheConsumerLease>()
        private val boundPlayerLeases = IdentityHashMap<Any, CacheConsumerLease>()
        private val activeCacheWriters = CopyOnWriteArrayList<CacheWriter>()

        @Volatile
        private var simpleCacheInstance: SimpleCache? = null

        @Volatile
        private var databaseProviderInstance: StandaloneDatabaseProvider? = null

        @VisibleForTesting
        internal var releaseCacheHookForTesting: ((SimpleCache) -> Unit)? = null

        @VisibleForTesting
        internal var deleteFileHookForTesting: ((File) -> Boolean?)? = null

        /**
         * Atomically registers a consumer lease under [cacheLifecycleLock] before the caller
         * constructs an ExoPlayer, builds a MediaSourceFactory, or interacts with [SimpleCache].
         */
        fun acquireConsumerLease(kind: CacheConsumerKind): CacheConsumerLease = synchronized(cacheLifecycleLock) {
            createAndRegisterLeaseLocked(kind)
        }

        /**
         * Atomically acquires a [CacheConsumerLease] and initializes/returns the shared [SimpleCache]
         * under [cacheLifecycleLock] in a single critical section so no concurrent cache reset can
         * observe an idle state between cache acquisition and consumer registration.
         */
        fun acquireCacheWithLease(
            context: Context,
            kind: CacheConsumerKind
        ): AcquiredCache? = synchronized(cacheLifecycleLock) {
            val cache = getOrCreateSimpleCacheLocked(context) ?: return null
            val lease = createAndRegisterLeaseLocked(kind)
            AcquiredCache(cache = cache, lease = lease)
        }

        /**
         * Associates a pre-acquired [CacheConsumerKind.PLAYER] lease with [playerToken] atomically
         * under [cacheLifecycleLock] so [unregisterActivePlayer] releases that exact lease later.
         * If [playerToken] was already bound to a previous lease, the previous lease is closed.
         */
        fun bindPlayerLease(playerToken: Any, lease: CacheConsumerLease) = synchronized(cacheLifecycleLock) {
            if (!lease.isActive) {
                val fresh = createAndRegisterLeaseLocked(CacheConsumerKind.PLAYER)
                val previous = boundPlayerLeases.put(playerToken, fresh)
                if (previous != null && previous !== fresh) {
                    activeConsumerLeases.remove(previous)
                }
                return
            }
            val previous = boundPlayerLeases.put(playerToken, lease)
            if (previous != null && previous !== lease) {
                activeConsumerLeases.remove(previous)
            }
        }

        fun registerActivePlayer(playerToken: Any) = synchronized(cacheLifecycleLock) {
            if (!boundPlayerLeases.containsKey(playerToken)) {
                val lease = createAndRegisterLeaseLocked(CacheConsumerKind.PLAYER)
                boundPlayerLeases[playerToken] = lease
            }
        }

        fun unregisterActivePlayer(playerToken: Any) {
            val lease = synchronized(cacheLifecycleLock) {
                boundPlayerLeases.remove(playerToken)
            }
            lease?.close()
        }

        private fun createAndRegisterLeaseLocked(kind: CacheConsumerKind): CacheConsumerLease {
            val lease = CacheConsumerLease(kind) { finishedLease ->
                synchronized(cacheLifecycleLock) {
                    activeConsumerLeases.remove(finishedLease)
                }
            }
            activeConsumerLeases.add(lease)
            return lease
        }

        private fun hasActivePlaybackConsumersLocked(): Boolean {
            if (boundPlayerLeases.isNotEmpty()) return true
            for (lease in activeConsumerLeases) {
                if (lease.kind == CacheConsumerKind.PLAYER || lease.kind == CacheConsumerKind.DATA_SOURCE) {
                    return true
                }
            }
            return false
        }

        private fun activeWriterLeaseCountLocked(): Int {
            var count = 0
            for (lease in activeConsumerLeases) {
                if (lease.kind == CacheConsumerKind.CACHE_WRITER) count++
            }
            return count
        }

        private fun hasActiveCacheConsumersLocked(): Boolean {
            return boundPlayerLeases.isNotEmpty() || activeConsumerLeases.isNotEmpty()
        }

        fun isSimpleCacheOpen(): Boolean = synchronized(cacheLifecycleLock) { simpleCacheInstance != null }

        fun hasActivePlaybackConsumers(): Boolean = synchronized(cacheLifecycleLock) {
            hasActivePlaybackConsumersLocked()
        }

        fun hasActiveCacheConsumers(): Boolean = synchronized(cacheLifecycleLock) {
            hasActiveCacheConsumersLocked()
        }

        @VisibleForTesting
        internal fun activeConsumerCount(kind: CacheConsumerKind? = null): Int = synchronized(cacheLifecycleLock) {
            if (kind == null) activeConsumerLeases.size else activeConsumerLeases.count { it.kind == kind }
        }

        @VisibleForTesting
        internal fun activeCacheWriterRegistryCount(): Int = activeCacheWriters.size

        internal fun canonicalPathOf(file: File): String =
            runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

        /**
         * Returns true when [dir] is Media3's managed `exo_media_cache` directory (or any subdirectory
         * inside it), so generic recursive cache cleanups skip it cleanly.
         */
        fun isManagedCacheDirectory(context: Context, dir: File): Boolean {
            val appCtx = context.applicationContext ?: context
            val targetCanonical = canonicalPathOf(dir)
            val internalCacheCanonical = canonicalPathOf(File(appCtx.cacheDir, CACHE_DIR_NAME))
            if (targetCanonical == internalCacheCanonical ||
                targetCanonical.startsWith("$internalCacheCanonical${File.separator}")
            ) {
                return true
            }
            val extCacheDir = appCtx.externalCacheDir
            if (extCacheDir != null) {
                val extCanonical = canonicalPathOf(File(extCacheDir, CACHE_DIR_NAME))
                if (targetCanonical == extCanonical ||
                    targetCanonical.startsWith("$extCanonical${File.separator}")
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Returns true when [file] belongs to Media3's `SimpleCache` directory (`cacheDir/exo_media_cache`)
         * or its `StandaloneDatabaseProvider` SQLite database files (`exoplayer_internal.db*`).
         */
        fun isManagedCacheFile(context: Context, file: File): Boolean {
            if (isManagedCacheDirectory(context, file)) return true
            val name = file.name
            if (name.startsWith(StandaloneDatabaseProvider.DATABASE_NAME)) return true
            return false
        }

        fun getOrCreateSimpleCache(context: Context): SimpleCache? = synchronized(cacheLifecycleLock) {
            getOrCreateSimpleCacheLocked(context)
        }

        private fun getOrCreateSimpleCacheLocked(context: Context): SimpleCache? {
            simpleCacheInstance?.let { return it }
            val appCtx = context.applicationContext ?: context
            val cacheDir = File(appCtx.cacheDir, CACHE_DIR_NAME)
            val simpleCacheMaxBytes = when (DevicePerformanceManager.getDeviceTier(appCtx)) {
                DevicePerformanceTier.POTATO -> 128L * 1024L * 1024L
                DevicePerformanceTier.LOW -> 256L * 1024L * 1024L
                else -> MAX_SIMPLE_CACHE_BYTES
            }
            val evictor = LeastRecentlyUsedCacheEvictor(simpleCacheMaxBytes)
            try {
                val databaseProvider = StandaloneDatabaseProvider(appCtx)
                databaseProviderInstance = databaseProvider
                simpleCacheInstance = SimpleCache(cacheDir, evictor, databaseProvider)
            } catch (e: Exception) {
                Log.e(TAG, "Initial SimpleCache creation failed; resetting cache dir and retrying...", e)
                runCatching { databaseProviderInstance?.close() }
                databaseProviderInstance = null
                try {
                    if (cacheDir.exists()) {
                        cacheDir.deleteRecursively()
                    }
                    val databaseProvider = StandaloneDatabaseProvider(appCtx)
                    databaseProviderInstance = databaseProvider
                    simpleCacheInstance = SimpleCache(cacheDir, evictor, databaseProvider)
                } catch (e2: Exception) {
                    runCatching { databaseProviderInstance?.close() }
                    databaseProviderInstance = null
                    ObsidianCrashLogger.logException(e2, "ObsidianCacheDataSourceFactory.getOrCreateSimpleCache")
                    Log.e(TAG, "Retry SimpleCache creation failed; streaming without disk cache.", e2)
                    return null
                }
            }
            return simpleCacheInstance
        }

        /**
         * Attempts to cleanly release [simpleCacheInstance] and close [databaseProviderInstance].
         * If `SimpleCache.release()` throws, [simpleCacheInstance] is preserved and failure is
         * returned so callers do NOT delete `exo_media_cache` underneath an unreleased instance.
         */
        private fun releaseSharedCacheLocked(): Result<Unit> {
            val cacheToRelease = simpleCacheInstance
            if (cacheToRelease != null) {
                try {
                    val hook = releaseCacheHookForTesting
                    if (hook != null) {
                        hook.invoke(cacheToRelease)
                    } else {
                        cacheToRelease.release()
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                    Log.e(TAG, "Error releasing SimpleCache: ${e.message}", e)
                    ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.releaseSharedCacheLocked")
                    return Result.failure(e)
                }
            }
            simpleCacheInstance = null
            val dbProvider = databaseProviderInstance
            databaseProviderInstance = null
            if (dbProvider != null) {
                try {
                    dbProvider.close()
                } catch (e: Throwable) {
                    if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                    Log.e(TAG, "Error closing StandaloneDatabaseProvider: ${e.message}", e)
                    ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.closeDatabaseProvider")
                    return Result.failure(e)
                }
            }
            return Result.success(Unit)
        }

        /**
         * Safely releases the shared [SimpleCache] ONLY when no active player, open [CacheDataSource],
         * active [CacheWriter], or outstanding [CacheConsumerLease] holds a reference to it.
         */
        fun releaseSharedCacheIfIdle(): Boolean = synchronized(cacheLifecycleLock) {
            if (hasActiveCacheConsumersLocked()) {
                Log.d(
                    TAG,
                    "Skipping SimpleCache release while consumers are active " +
                        "(players=${boundPlayerLeases.size}, leases=${activeConsumerLeases.size})"
                )
                return false
            }
            return releaseSharedCacheLocked().isSuccess
        }

        fun releaseSharedCache() {
            releaseSharedCacheIfIdle()
        }

        /**
         * Test-only hard reset: drops all leases/players/writers and releases any open cache or
         * database handle so Robolectric SDK sandboxes cannot leak static cache state across tests.
         */
        @VisibleForTesting
        internal fun resetSharedCacheStateForTest() {
            synchronized(cacheLifecycleLock) {
                for (lease in activeConsumerLeases.toList()) {
                    runCatching { lease.close() }
                }
                activeConsumerLeases.clear()
                boundPlayerLeases.clear()
                for (writer in activeCacheWriters) {
                    runCatching { writer.cancel() }
                }
                activeCacheWriters.clear()
                releaseCacheHookForTesting = null
                deleteFileHookForTesting = null
                val cacheToRelease = simpleCacheInstance
                simpleCacheInstance = null
                if (cacheToRelease != null) {
                    runCatching { cacheToRelease.release() }
                }
                val dbProvider = databaseProviderInstance
                databaseProviderInstance = null
                if (dbProvider != null) {
                    runCatching { dbProvider.close() }
                }
            }
        }

        /**
         * Coordinates active playback and prefetch operations before releasing and resetting the
         * shared Media3 [SimpleCache].
         *
         * - Propagates [CancellationException] rather than continuing a destructive reset.
         * - Never releases or deletes `exo_media_cache` underneath an active player, open
         *   [CacheDataSource], [CacheWriter], or outstanding [CacheConsumerLease].
         * - Cancels in-flight [CacheWriter] prefetches and waits for their leases to unwind before release.
         * - Verifies release, recursive file deletion, and SQLite DB deletion before reporting `performed = true`.
         */
        suspend fun resetSharedCacheSafely(
            context: Context,
            cancelPrefetch: (suspend () -> Unit)? = null,
            recreateAfterReset: Boolean = true,
            waitForWritersTimeoutMs: Long = 1_500L
        ): CacheResetResult = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (hasActivePlaybackConsumers()) {
                return@withContext CacheResetResult(
                    performed = false,
                    freedBytes = 0L,
                    recreated = false,
                    skippedReason = "Active playback holds SimpleCache"
                )
            }

            // Coordinate and cancel any in-flight CacheWriter prefetch jobs before releasing SimpleCache.
            // Rethrow CancellationException immediately instead of continuing a destructive reset.
            if (cancelPrefetch != null) {
                try {
                    cancelPrefetch.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (e is VirtualMachineError || e is LinkageError) throw e
                    ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.cancelPrefetch")
                    Log.w(TAG, "cancelPrefetch failed before cache reset: ${e.message}")
                }
            }
            currentCoroutineContext().ensureActive()

            for (writer in activeCacheWriters) {
                try {
                    writer.cancel()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (e is VirtualMachineError || e is LinkageError) throw e
                }
            }

            val deadlineMs = System.currentTimeMillis() + waitForWritersTimeoutMs.coerceAtLeast(0L)
            while (synchronized(cacheLifecycleLock) { activeWriterLeaseCountLocked() > 0 } &&
                System.currentTimeMillis() < deadlineMs
            ) {
                currentCoroutineContext().ensureActive()
                if (hasActivePlaybackConsumers()) {
                    return@withContext CacheResetResult(
                        performed = false,
                        freedBytes = 0L,
                        recreated = false,
                        skippedReason = "Playback became active while awaiting CacheWriter shutdown"
                    )
                }
                delay(25L)
            }

            currentCoroutineContext().ensureActive()
            if (hasActiveCacheConsumers()) {
                return@withContext CacheResetResult(
                    performed = false,
                    freedBytes = 0L,
                    recreated = false,
                    skippedReason = "Active CacheWriter or player did not release SimpleCache in time"
                )
            }

            resetSharedCacheSafelyBlocking(context, recreateAfterReset = recreateAfterReset)
        }

        private fun deleteFileVerified(file: File): Boolean {
            val hook = deleteFileHookForTesting
            if (hook != null) {
                hook.invoke(file)?.let { return it }
            }
            return file.delete()
        }

        /**
         * Non-suspend synchronous reset used by crash-recovery paths when playback is not active.
         * Strictly refuses to release or delete `exo_media_cache` while any player, open
         * [CacheDataSource], [CacheWriter], or outstanding [CacheConsumerLease] is active.
         *
         * Returns `performed = true` ONLY when `SimpleCache.release()`, directory traversal &
         * deletion, and Media3 SQLite database deletion all succeeded cleanly.
         */
        fun resetSharedCacheSafelyBlocking(
            context: Context,
            recreateAfterReset: Boolean = true
        ): CacheResetResult = synchronized(cacheLifecycleLock) {
            if (hasActiveCacheConsumersLocked()) {
                return CacheResetResult(
                    performed = false,
                    freedBytes = 0L,
                    recreated = false,
                    skippedReason = "Active media consumers hold SimpleCache"
                )
            }
            val appCtx = context.applicationContext ?: context
            val cacheDir = File(appCtx.cacheDir, CACHE_DIR_NAME)
            var freedBytes = 0L
            return try {
                val releaseResult = releaseSharedCacheLocked()
                if (releaseResult.isFailure) {
                    val causeMsg = releaseResult.exceptionOrNull()?.message ?: "SimpleCache release failed"
                    return CacheResetResult(
                        performed = false,
                        freedBytes = 0L,
                        recreated = simpleCacheInstance != null,
                        skippedReason = "Aborted cache reset: $causeMsg"
                    )
                }

                var traversalFailed = false
                var allFilesDeleted = true
                if (cacheDir.exists()) {
                    cacheDir.walkBottomUp()
                        .onFail { failedFile, ioEx ->
                            traversalFailed = true
                            Log.w(TAG, "Cache traversal failed at ${failedFile.path}: ${ioEx.message}")
                        }
                        .forEach { entry ->
                            if (entry.isFile) {
                                val fileLen = runCatching { entry.length() }.getOrDefault(0L)
                                val deleted = try {
                                    deleteFileVerified(entry)
                                } catch (e: Throwable) {
                                    if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                                    false
                                }
                                if (deleted) {
                                    freedBytes += fileLen
                                } else if (entry.exists()) {
                                    allFilesDeleted = false
                                }
                            } else if (entry.isDirectory) {
                                val deleted = try {
                                    deleteFileVerified(entry)
                                } catch (e: Throwable) {
                                    if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                                    false
                                }
                                if (!deleted && entry.exists()) {
                                    allFilesDeleted = false
                                }
                            }
                        }
                    if (cacheDir.exists()) {
                        allFilesDeleted = false
                    }
                }

                var dbDeleteOk = true
                val dbFile = appCtx.getDatabasePath(StandaloneDatabaseProvider.DATABASE_NAME)
                val dbWalFile = File("${dbFile.path}-wal")
                val dbShmFile = File("${dbFile.path}-shm")
                val dbJournalFile = File("${dbFile.path}-journal")
                val dbExisted = dbFile.exists() || dbWalFile.exists() || dbShmFile.exists() || dbJournalFile.exists()
                if (dbExisted) {
                    val dbLen = listOf(dbFile, dbWalFile, dbShmFile, dbJournalFile)
                        .filter { it.isFile }
                        .sumOf { runCatching { it.length() }.getOrDefault(0L) }
                    val deletedDb = try {
                        appCtx.deleteDatabase(StandaloneDatabaseProvider.DATABASE_NAME)
                    } catch (e: Throwable) {
                        if (e is CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                        false
                    }
                    val stillExists = dbFile.exists() || dbWalFile.exists() || dbShmFile.exists() || dbJournalFile.exists()
                    if (deletedDb && !stillExists) {
                        freedBytes += dbLen
                    } else if (stillExists) {
                        dbDeleteOk = false
                    }
                }

                val recreated = if (recreateAfterReset) {
                    getOrCreateSimpleCacheLocked(appCtx) != null
                } else {
                    false
                }

                val fullySucceeded = !traversalFailed && allFilesDeleted && dbDeleteOk
                val failureDetail = when {
                    traversalFailed -> "Cache directory traversal failed"
                    !allFilesDeleted -> "Failed to delete one or more cache files in $CACHE_DIR_NAME"
                    !dbDeleteOk -> "Failed to delete Media3 cache database"
                    else -> null
                }
                CacheResetResult(
                    performed = fullySucceeded,
                    freedBytes = freedBytes,
                    recreated = recreated,
                    skippedReason = failureDetail
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking")
                CacheResetResult(
                    performed = false,
                    freedBytes = freedBytes,
                    recreated = simpleCacheInstance != null,
                    skippedReason = e.message ?: "Cache reset failed"
                )
            }
        }

        /**
         * Media3 HTTP Content-Type predicate ensuring HTML/JSON/XML/text error pages (e.g. CDN
         * reload or consent pages returning HTTP 200) are rejected immediately before entering
         * [SimpleCache] or the audio decoder.
         */
        fun isValidAudioContentType(contentType: String?): Boolean {
            val trimmed = contentType?.trim().orEmpty()
            if (trimmed.isBlank()) return true
            return !com.anuj.obsidian.data.remote.FlacStreamBufferManager.isDisallowedNonAudioContentType(trimmed)
        }

        fun buildDefaultUpstreamFactory(context: Context): DataSource.Factory {
            val defaultHttpFactory = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(20_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
                .setKeepPostFor302Redirects(true)
                .setContentTypePredicate { contentType -> isValidAudioContentType(contentType) }
                .setUserAgent("ObsidianMusic/1.0 (Android; Media3)")
            val policyAwareHttpFactory = PrivateLanHttpDataSource.RoutingHttpFactory(
                httpsAndPlatformHttpFactory = defaultHttpFactory,
                connectTimeoutMs = 20_000,
                readTimeoutMs = 30_000,
                userAgent = "ObsidianMusic/1.0 (Android; Media3)"
            )
            return DefaultDataSource.Factory(context.applicationContext, policyAwareHttpFactory)
        }

        /**
         * Canonical deterministic Media3 cache key for a [DownloadedTrack].
         * Shared by [ObsidianMediaItemFactory] (playback) and [QueuePrefetchCacheManager] (pre-caching)
         * so ExoPlayer and [CacheWriter] operate on the exact same cached spans.
         */
        fun buildTrackCacheKey(track: DownloadedTrack): String {
            val cleanTitle = track.title.trim().lowercase().replace(NON_ALNUM_REGEX, "")
            val cleanArtist = track.artist.trim().lowercase().replace(NON_ALNUM_REGEX, "")
            val metaHash = abs("${cleanTitle}_${cleanArtist}".hashCode())
            return if (track.id != 0L) {
                "obsidian_track_${abs(track.id)}_$metaHash"
            } else {
                // Duration separates live/alternate cuts that share the same title and artist.
                "obsidian_meta_${abs("${cleanTitle}_${cleanArtist}_${track.durationSeconds}".hashCode())}"
            }
        }

        /**
         * Returns the total bytes currently persisted in [SimpleCache] for [cacheKey].
         */
        fun getCachedBytes(context: Context, cacheKey: String): Long {
            val acquired = acquireCacheWithLease(context, CacheConsumerKind.QUERY) ?: return 0L
            return acquired.use { leased ->
                runCatching {
                    val contentLength = ContentMetadata.getContentLength(leased.cache.getContentMetadata(cacheKey))
                    val queryLen = if (contentLength > 0L) contentLength else Long.MAX_VALUE
                    leased.cache.getCachedBytes(cacheKey, 0L, queryLen)
                }.getOrDefault(0L)
            }
        }

        /**
         * Returns true when [SimpleCache] holds the complete track for [cacheKey] (all bytes from
         * offset 0 through its known `Content-Length`).
         */
        fun isTrackFullyCachedInSimpleCache(context: Context, cacheKey: String): Boolean {
            val acquired = acquireCacheWithLease(context, CacheConsumerKind.QUERY) ?: return false
            return acquired.use { leased ->
                isTrackFullyCachedLocked(leased.cache, cacheKey)
            }
        }

        private fun isTrackFullyCachedLocked(cache: SimpleCache, cacheKey: String): Boolean {
            return runCatching {
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                if (contentLength < MIN_COMPLETE_FALLBACK_BYTES) {
                    false
                } else {
                    cache.getCachedBytes(cacheKey, 0L, contentLength) >= contentLength
                }
            }.getOrDefault(false)
        }

        /**
         * Returns true when [SimpleCache] already holds a meaningful cached prefix or complete
         * copy of [track].
         */
        fun isTrackCachedInSimpleCache(context: Context, track: DownloadedTrack): Boolean {
            return isTrackFullyCachedInSimpleCache(context, buildTrackCacheKey(track))
        }

        /**
         * Executes a single [CacheWriter] pass while guaranteeing [activeCacheWriters] cleanup
         * independently of whether [PriorityTaskManager.add] or [PriorityTaskManager.remove]
         * throws or the calling coroutine is cancelled.
         */
        @VisibleForTesting
        internal fun runCacheWriterPassWithPriority(
            writer: CacheWriter,
            taskManager: PriorityTaskManager = priorityTaskManager,
            addPriority: () -> Unit = { taskManager.add(C.PRIORITY_DOWNLOAD) },
            removePriority: () -> Unit = { taskManager.remove(C.PRIORITY_DOWNLOAD) },
            executeWrite: () -> Unit = { writer.cache() }
        ) {
            activeCacheWriters.add(writer)
            var priorityAdded = false
            try {
                addPriority()
                priorityAdded = true
                executeWrite()
            } finally {
                if (priorityAdded) {
                    try {
                        removePriority()
                    } catch (e: Throwable) {
                        if (e is VirtualMachineError || e is LinkageError) throw e
                        Log.w(TAG, "PriorityTaskManager.remove failed: ${e.message}")
                    }
                }
                activeCacheWriters.remove(writer)
            }
        }

        /**
         * Efficiently pre-caches a remote high-bitrate FLAC/audio [uri] directly into Media3's
         * shared [SimpleCache] using [CacheWriter].
         *
         * - Acquires a [CacheConsumerKind.CACHE_WRITER] lease atomically under [cacheLifecycleLock]
         *   BEFORE creating [CacheDataSource] or [CacheWriter], and releases it reliably on all
         *   completion, error, and cancellation paths.
         * - Skips already-cached byte spans (so pre-caching the currently playing track never
         *   re-downloads bytes already buffered by ExoPlayer).
         * - Runs at [Process.THREAD_PRIORITY_BACKGROUND] and cooperates with [shouldPauseForPlaybackOrUi]
         *   and [PriorityTaskManager] so live audio playback never stutters or cracks.
         */
        suspend fun precacheToSimpleCache(
            context: Context,
            uri: Uri,
            cacheKey: String,
            shouldContinue: () -> Boolean = { true },
            shouldPauseForPlaybackOrUi: () -> Boolean = { false },
            onProgress: (progress: Float, cachedBytes: Long, contentLength: Long) -> Unit = { _, _, _ -> }
        ): Boolean = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val acquired = acquireCacheWithLease(context, CacheConsumerKind.CACHE_WRITER)
                ?: return@withContext false

            acquired.use { leased ->
                val cache = leased.cache
                if (isTrackFullyCachedLocked(cache, cacheKey)) {
                    val total = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                    onProgress(1f, total, total)
                    return@withContext true
                }

                val factory = ObsidianCacheDataSourceFactory(
                    context = context,
                    simpleCache = cache,
                    cachePriority = C.PRIORITY_DOWNLOAD
                )
                val cacheDataSource = factory.createPrefetchCacheDataSource(leasedCache = cache)
                    ?: return@withContext false
                val dataSpec = DataSpec.Builder()
                    .setUri(uri)
                    .setKey(cacheKey)
                    .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                    .build()

                val tempBuffer = ByteArray(PRECACHE_COPY_BUFFER_BYTES)
                val previousPriority = runCatching {
                    val cur = Process.getThreadPriority(Process.myTid())
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    cur
                }.getOrNull()

                var attempts = 0
                val maxResumablePasses = 24
                try {
                    while (attempts < maxResumablePasses) {
                        currentCoroutineContext().ensureActive()
                        if (!shouldContinue()) return@withContext false

                        // Wait cleanly while ExoPlayer is actively buffering or user is scrolling
                        var pauseWaits = 0
                        while (shouldPauseForPlaybackOrUi() && pauseWaits < 50) {
                            currentCoroutineContext().ensureActive()
                            if (!shouldContinue()) return@withContext false
                            delay(150L)
                            pauseWaits++
                        }

                        if (isTrackFullyCachedLocked(cache, cacheKey)) {
                            val total = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                            onProgress(1f, total, total)
                            return@withContext true
                        }

                        attempts++
                        var pausedMidPass = false
                        var writerRef: CacheWriter? = null
                        var lastReportBytes = 0L

                        val writer = CacheWriter(
                            cacheDataSource,
                            dataSpec,
                            tempBuffer
                        ) { requestLength, bytesCached, _ ->
                            if (!shouldContinue()) {
                                writerRef?.cancel()
                                return@CacheWriter
                            }
                            if (shouldPauseForPlaybackOrUi()) {
                                pausedMidPass = true
                                writerRef?.cancel()
                                return@CacheWriter
                            }
                            if (bytesCached - lastReportBytes >= 262_144L ||
                                (requestLength > 0L && bytesCached >= requestLength)
                            ) {
                                lastReportBytes = bytesCached
                                val progress = if (requestLength > 0L) {
                                    (bytesCached.toFloat() / requestLength.toFloat()).coerceIn(0.05f, 0.99f)
                                } else {
                                    0.5f
                                }
                                onProgress(progress, bytesCached, requestLength)
                            }
                        }
                        writerRef = writer

                        val cancelHandle = currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                            if (cause != null) {
                                runCatching { writer.cancel() }
                            }
                        }

                        val completed = try {
                            runCacheWriterPassWithPriority(writer)
                            true
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: PriorityTaskManager.PriorityTooLowException) {
                            // Active playback preempted background cache writer -> pause and resume seamlessly
                            pausedMidPass = true
                            false
                        } catch (e: IOException) {
                            if (pausedMidPass || !shouldContinue()) {
                                false
                            } else {
                                Log.w(TAG, "SimpleCache CacheWriter I/O error for key=$cacheKey: ${e.message}")
                                return@withContext false
                            }
                        } finally {
                            cancelHandle?.dispose()
                        }

                        if (completed) {
                            val finalBytes = runCatching {
                                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                                val queryLen = if (contentLength > 0L) contentLength else Long.MAX_VALUE
                                cache.getCachedBytes(cacheKey, 0L, queryLen)
                            }.getOrDefault(0L)
                            val valid = finalBytes >= MIN_COMPLETE_FALLBACK_BYTES
                            if (valid) {
                                onProgress(1f, finalBytes, finalBytes)
                            }
                            return@withContext valid
                        }

                        if (!shouldContinue()) return@withContext false
                        if (pausedMidPass) {
                            delay(200L)
                            continue
                        }
                        return@withContext false
                    }
                    isTrackFullyCachedLocked(cache, cacheKey)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (e is VirtualMachineError || e is LinkageError) throw e
                    Log.w(TAG, "precacheToSimpleCache note for key=$cacheKey: ${e.message}")
                    false
                } finally {
                    if (previousPriority != null) {
                        runCatching { Process.setThreadPriority(previousPriority) }
                    }
                }
            }
        }
    }
}
