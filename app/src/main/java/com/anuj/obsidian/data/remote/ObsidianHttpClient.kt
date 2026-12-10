package com.anuj.obsidian.data.remote

import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp base instance providing a single ConnectionPool, HTTP disk cache, and
 * device-tier-aware Dispatcher thread pool across all API providers, streaming buffers,
 * Coil artwork loading, scrobbling, and diagnostics.
 *
 * Includes an offline fast-fail application interceptor so public network requests fail in <1ms
 * instead of stalling threads on DNS/TCP timeouts and connection retries when offline or when
 * Obsidian's Offline Mode is enabled.
 */
object ObsidianHttpClient {

    class OfflineFastFailException(host: String) : IOException("Offline fast-fail: $host")

    /**
     * Mirrors user's explicit Offline Mode preference so public network requests fast-fail in <1ms
     * even when Wi-Fi or cellular radio is physically connected.
     */
    @Volatile
    var isAppOfflineMode: Boolean = false

    @Volatile
    private var sharedHttpCache: Cache? = null

    private fun resolveConcurrencyCaps(tier: DevicePerformanceTier): Pair<Int, Int> {
        return when (tier) {
            DevicePerformanceTier.POTATO -> 8 to 3
            DevicePerformanceTier.LOW -> 12 to 4
            DevicePerformanceTier.BALANCED -> 16 to 5
            DevicePerformanceTier.HIGH -> 24 to 6
        }
    }

    private val sharedConnectionPool: ConnectionPool by lazy {
        val tier = DevicePerformanceManager.getDeviceTier(null)
        val maxIdle = if (tier == DevicePerformanceTier.POTATO) 8 else 12
        ConnectionPool(
            maxIdleConnections = maxIdle,
            keepAliveDuration = 5,
            timeUnit = TimeUnit.MINUTES
        )
    }

    internal val sharedDispatcher: Dispatcher by lazy {
        val (maxReq, maxPerHost) = resolveConcurrencyCaps(DevicePerformanceManager.getDeviceTier(null))
        Dispatcher().apply {
            maxRequests = maxReq
            maxRequestsPerHost = maxPerHost
        }
    }

    /**
     * Dynamically updates dispatcher concurrency ceilings after hardware tier or memory-pressure
     * classification finishes without recreating sockets or breaking active requests.
     */
    fun applyDeviceTierLimits(tier: DevicePerformanceTier) {
        val (maxReq, maxPerHost) = resolveConcurrencyCaps(tier)
        runCatching {
            sharedDispatcher.maxRequests = maxReq
            sharedDispatcher.maxRequestsPerHost = maxPerHost
        }
    }

    /**
     * Initializes the shared OkHttp disk cache (12 MB on POTATO, 24 MB on higher tiers)
     * so repeated API metadata, RSS chart, and extension registry fetches reuse cached HTTP responses.
     */
    @Synchronized
    fun configureHttpCache(cacheDir: File) {
        if (sharedHttpCache != null) return
        val tier = DevicePerformanceManager.getDeviceTier(null)
        applyDeviceTierLimits(tier)
        val cacheBytes = if (tier == DevicePerformanceTier.POTATO) {
            12L * 1024L * 1024L
        } else {
            24L * 1024L * 1024L
        }
        runCatching {
            val dir = File(cacheDir, "obsidian_http_cache").apply { if (!exists()) mkdirs() }
            sharedHttpCache = Cache(dir, cacheBytes)
            val existing = cachedBaseClient
            if (existing != null && existing.cache == null) {
                cachedBaseClient = buildBaseClient()
            }
        }
    }

    private fun isLocalOrLanHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) return true
        if (h.startsWith("10.") || h.startsWith("192.168.")) return true
        if (h.startsWith("172.")) {
            val secondOctet = h.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (secondOctet != null && secondOctet in 16..31) return true
        }
        return false
    }

    private val offlineFastFailInterceptor = Interceptor { chain ->
        val request = chain.request()
        val host = request.url.host
        if (!isLocalOrLanHost(host) && (isAppOfflineMode || !NetworkReachabilityObserver.isNetworkAvailable)) {
            throw OfflineFastFailException(host)
        }
        chain.proceed(request)
    }

    @Volatile
    private var cachedBaseClient: OkHttpClient? = null

    private fun buildBaseClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .apply { sharedHttpCache?.let { cache(it) } }
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .addInterceptor(offlineFastFailInterceptor)
            .retryOnConnectionFailure(true)
            .build()

    val baseClient: OkHttpClient
        get() = cachedBaseClient ?: synchronized(this) {
            cachedBaseClient ?: buildBaseClient().also { cachedBaseClient = it }
        }

    fun newBuilder(): OkHttpClient.Builder = baseClient.newBuilder().apply {
        sharedHttpCache?.let { cache(it) }
    }
}

/**
 * Executes an OkHttp [Request] cooperatively with the calling coroutine's [Job].
 * When the calling coroutine is cancelled or times out, `call.cancel()` immediately aborts
 * the underlying socket so stale search queries, stream probes, or lyrics lookups release
 * OkHttp dispatcher slots and IO threads instead of lingering until read timeout.
 */
internal suspend inline fun <T> OkHttpClient.executeCancellable(
    request: Request,
    block: (Response) -> T
): T {
    val job = currentCoroutineContext()[Job]
    if (job != null && !job.isActive) {
        throw CancellationException("Coroutine cancelled before HTTP execution")
    }
    val call = newCall(request)
    val cancelHandle = job?.invokeOnCompletion { cause ->
        if (cause != null) {
            runCatching { call.cancel() }
        }
    }
    return try {
        call.execute().use(block)
    } catch (e: IOException) {
        if (job != null && !job.isActive) {
            throw CancellationException("HTTP call cancelled", e)
        }
        throw e
    } finally {
        cancelHandle?.dispose()
    }
}
