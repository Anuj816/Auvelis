package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * Custom Media3 [DataSource.Factory] backed by a shared [SimpleCache] instance tuned specifically
 * for high-bitrate FLAC / Hi-Res audio streaming and disk-based pre-caching.
 *
 * Key properties:
 * 1. **Single Unified Disk Cache (512 MB LRU)**: Playback and background pre-caching share the
 *    exact same [SimpleCache] and deterministic [CacheKeyFactory], eliminating duplicate downloads
 *    of the currently playing track and allowing instant disk-backed seeks & gapless transitions.
 * 2. **4 MB Contiguous FLAC Fragments + 256 KB Sink Buffer**: Minimizes flash storage write
 *    amplification and file-descriptor churn when caching 30–80 MB lossless FLAC tracks.
 * 3. **Playback-First Priority Arbitration**: Uses Media3's [PriorityTaskManager] so live
 *    playback ([C.PRIORITY_PLAYBACK]) always preempts background pre-caching ([C.PRIORITY_DOWNLOAD]).
 * 4. **Zero-Stutter Fallback**: Uses [CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR] and gracefully
 *    falls back to upstream streaming if disk cache initialization fails.
 */
@OptIn(UnstableApi::class)
class ObsidianCacheDataSourceFactory(
    private val context: Context,
    private val simpleCache: SimpleCache? = getOrCreateSimpleCache(context),
    private val upstreamFactory: DataSource.Factory = buildDefaultUpstreamFactory(context),
    private val cachePriority: Int = C.PRIORITY_PLAYBACK,
    private val readOnly: Boolean = false
) : DataSource.Factory {

    override fun createDataSource(): DataSource {
        val cache = simpleCache ?: return upstreamFactory.createDataSource()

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

        val sinkFactory: CacheDataSink.Factory? = if (readOnly) {
            null
        } else {
            CacheDataSink.Factory()
                .setCache(cache)
                .setFragmentSize(FLAC_CACHE_FRAGMENT_SIZE_BYTES)
                .setBufferSize(FLAC_CACHE_SINK_BUFFER_BYTES)
        }

        val builder = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(resolvedUpstream)
            .setCacheReadDataSourceFactory(FileDataSource.Factory())
            .setCacheWriteDataSinkFactory(sinkFactory)
            .setCacheKeyFactory(OBSIDIAN_CACHE_KEY_FACTORY)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        return try {
            builder.createDataSource()
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.createDataSource")
            Log.e(TAG, "Falling back to upstream DataSource due to cache init error: ${e.message}")
            upstreamFactory.createDataSource()
        }
    }

    /**
     * Creates a dedicated [CacheDataSource] configured for low-priority background [CacheWriter]
     * disk pre-caching of current + upcoming FLAC tracks.
     */
    fun createPrefetchCacheDataSource(): CacheDataSource? {
        val cache = simpleCache ?: return null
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
                .setCacheReadDataSourceFactory(FileDataSource.Factory())
                .setCacheWriteDataSinkFactory(sinkFactory)
                .setCacheKeyFactory(OBSIDIAN_CACHE_KEY_FACTORY)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSourceForDownloading()
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianCacheDataSourceFactory.createPrefetchCacheDataSource")
            null
        }
    }

    companion object {
        private const val TAG = "ObsidianCacheDSFactory"
        const val CACHE_DIR_NAME = "exo_media_cache"
        const val MAX_SIMPLE_CACHE_BYTES = 512L * 1024L * 1024L // 512 MB LRU disk cache for Hi-Res FLAC
        const val FLAC_CACHE_FRAGMENT_SIZE_BYTES = 4L * 1024L * 1024L // 4 MB contiguous fragments
        const val FLAC_CACHE_SINK_BUFFER_BYTES = 256 * 1024 // 256 KB write buffer
        private const val PRECACHE_COPY_BUFFER_BYTES = 64 * 1024 // 64 KB CacheWriter copy buffer
        private const val MIN_COMPLETE_FALLBACK_BYTES = 64 * 1024L
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")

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

        @Volatile
        private var simpleCacheInstance: SimpleCache? = null

        @Volatile
        private var databaseProviderInstance: StandaloneDatabaseProvider? = null

        @Synchronized
        fun getOrCreateSimpleCache(context: Context): SimpleCache? {
            simpleCacheInstance?.let { return it }
            val appCtx = context.applicationContext
            val cacheDir = File(appCtx.cacheDir, CACHE_DIR_NAME)
            val evictor = LeastRecentlyUsedCacheEvictor(MAX_SIMPLE_CACHE_BYTES)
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

        @Synchronized
        fun releaseSharedCache() {
            try {
                simpleCacheInstance?.release()
            } catch (e: Exception) {
                Log.e(TAG, "Error releasing SimpleCache: ${e.message}", e)
            } finally {
                simpleCacheInstance = null
                runCatching { databaseProviderInstance?.close() }
                databaseProviderInstance = null
            }
        }

        fun buildDefaultUpstreamFactory(context: Context): DataSource.Factory {
            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(20_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
                .setKeepPostFor302Redirects(true)
                .setUserAgent("ObsidianMusic/1.0 (Android; Media3)")
            return DefaultDataSource.Factory(context.applicationContext, httpDataSourceFactory)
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
                "obsidian_meta_$metaHash"
            }
        }

        /**
         * Returns the total bytes currently persisted in [SimpleCache] for [cacheKey].
         */
        fun getCachedBytes(context: Context, cacheKey: String): Long {
            val cache = getOrCreateSimpleCache(context) ?: return 0L
            return runCatching {
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                val queryLen = if (contentLength > 0L) contentLength else Long.MAX_VALUE
                cache.getCachedBytes(cacheKey, 0L, queryLen)
            }.getOrDefault(0L)
        }

        /**
         * Returns true when [SimpleCache] holds the complete track for [cacheKey] (all bytes from
         * offset 0 through its known `Content-Length`).
         */
        fun isTrackFullyCachedInSimpleCache(context: Context, cacheKey: String): Boolean {
            val cache = getOrCreateSimpleCache(context) ?: return false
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
         * Efficiently pre-caches a remote high-bitrate FLAC/audio [uri] directly into Media3's
         * shared [SimpleCache] using [CacheWriter].
         *
         * - Skips already-cached byte spans (so pre-caching the currently playing track never
         *   re-downloads bytes already buffered by ExoPlayer).
         * - Runs at [Process.THREAD_PRIORITY_BACKGROUND] and cooperates with [shouldPauseForPlaybackOrUi]
         *   and [PriorityTaskManager] so live audio playback never stutters or cracks.
         * - Supports resumable chunked passes if temporarily paused during buffering or UI scrolling.
         */
        suspend fun precacheToSimpleCache(
            context: Context,
            uri: Uri,
            cacheKey: String,
            shouldContinue: () -> Boolean = { true },
            shouldPauseForPlaybackOrUi: () -> Boolean = { false },
            onProgress: (progress: Float, cachedBytes: Long, contentLength: Long) -> Unit = { _, _, _ -> }
        ): Boolean = withContext(Dispatchers.IO) {
            val cache = getOrCreateSimpleCache(context) ?: return@withContext false
            if (isTrackFullyCachedInSimpleCache(context, cacheKey)) {
                val total = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                onProgress(1f, total, total)
                return@withContext true
            }

            val factory = ObsidianCacheDataSourceFactory(
                context = context,
                simpleCache = cache,
                cachePriority = C.PRIORITY_DOWNLOAD
            )
            val cacheDataSource = factory.createPrefetchCacheDataSource() ?: return@withContext false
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

                    if (isTrackFullyCachedInSimpleCache(context, cacheKey)) {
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
                        priorityTaskManager.add(C.PRIORITY_DOWNLOAD)
                        try {
                            writer.cache()
                            true
                        } finally {
                            priorityTaskManager.remove(C.PRIORITY_DOWNLOAD)
                        }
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
                        val finalBytes = getCachedBytes(context, cacheKey)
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
                isTrackFullyCachedInSimpleCache(context, cacheKey)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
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
