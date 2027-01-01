package com.anuj.obsidian.data.remote.ytdlp

import com.anuj.obsidian.data.remote.executeCancellable
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import java.net.URLEncoder
import okhttp3.Request
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Coroutine-native, writer-preferring, cancellation-safe Read-Write coordinator protecting
 * embedded Python runtime lifecycle:
 * - Independent extraction/search/download operations hold shared (read) access concurrently.
 * - Runtime replacement/reload operations hold exclusive (write) access, waiting until all
 *   in-flight operations finish and blocking new operations until the swap/reload completes.
 * - Never blocks the Android main thread and releases permits cleanly under [NonCancellable]
 *   on cancellation or failure to prevent deadlocks and permit leaks.
 */
internal class YtDlpRuntimeReadWriteGate {
    /**
     * Single-use, idempotent shared read permit that may be released safely from any thread
     * (including a background Chaquopy worker thread's `finally` block) without suspending,
     * double-releasing, or leaking.
     */
    internal class ReadPermit internal constructor(
        private val onRelease: () -> Unit
    ) {
        private val released = AtomicBoolean(false)

        fun release() {
            if (released.compareAndSet(false, true)) {
                onRelease()
            }
        }
    }

    private val stateLock = Any()
    private var activeReaders = 0
    private var writerActive = false
    private val readerWaiters = ArrayDeque<CompletableDeferred<Unit>>()
    private val writerWaiters = ArrayDeque<CompletableDeferred<Unit>>()

    private fun dispatchWaitersLocked(): List<CompletableDeferred<Unit>> {
        if (writerActive) return emptyList()
        val toComplete = ArrayList<CompletableDeferred<Unit>>(4)
        if (writerWaiters.isNotEmpty()) {
            if (activeReaders == 0) {
                while (writerWaiters.isNotEmpty()) {
                    val nextWriter = writerWaiters.removeFirst()
                    if (!nextWriter.isCompleted) {
                        writerActive = true
                        toComplete.add(nextWriter)
                        return toComplete
                    }
                }
            } else {
                // Readers are still draining; keep waiting writers ahead of new readers
                return emptyList()
            }
        }
        while (readerWaiters.isNotEmpty()) {
            val nextReader = readerWaiters.removeFirst()
            if (!nextReader.isCompleted) {
                activeReaders++
                toComplete.add(nextReader)
            }
        }
        return toComplete
    }

    private fun releaseReadInternal() {
        val toWake: List<CompletableDeferred<Unit>> = synchronized(stateLock) {
            if (activeReaders > 0) activeReaders--
            dispatchWaitersLocked()
        }
        toWake.forEach { it.complete(Unit) }
    }

    suspend fun acquireReadPermit(): ReadPermit {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val waiter: CompletableDeferred<Unit>? = synchronized(stateLock) {
            if (!writerActive && writerWaiters.isEmpty()) {
                activeReaders++
                null
            } else {
                CompletableDeferred<Unit>().also { readerWaiters.addLast(it) }
            }
        }
        if (waiter == null) {
            return ReadPermit(::releaseReadInternal)
        }
        try {
            waiter.await()
            return ReadPermit(::releaseReadInternal)
        } catch (t: Throwable) {
            val toWake: List<CompletableDeferred<Unit>> = synchronized(stateLock) {
                val removedPending = readerWaiters.remove(waiter)
                if (!removedPending) {
                    if (activeReaders > 0) activeReaders--
                    dispatchWaitersLocked()
                } else {
                    emptyList()
                }
            }
            toWake.forEach { it.complete(Unit) }
            throw t
        }
    }

    suspend fun acquireRead() {
        acquireReadPermit()
    }

    suspend fun releaseRead() = withContext(NonCancellable) {
        releaseReadInternal()
    }

    suspend fun acquireWrite() {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val waiter: CompletableDeferred<Unit>? = synchronized(stateLock) {
            if (!writerActive && activeReaders == 0) {
                writerActive = true
                null
            } else {
                CompletableDeferred<Unit>().also { writerWaiters.addLast(it) }
            }
        }
        if (waiter == null) return
        try {
            waiter.await()
        } catch (t: Throwable) {
            val toWake: List<CompletableDeferred<Unit>> = synchronized(stateLock) {
                val removedPending = writerWaiters.remove(waiter)
                if (!removedPending) {
                    writerActive = false
                }
                dispatchWaitersLocked()
            }
            toWake.forEach { it.complete(Unit) }
            throw t
        }
    }

    suspend fun releaseWrite() = withContext(NonCancellable) {
        val toWake: List<CompletableDeferred<Unit>> = synchronized(stateLock) {
            writerActive = false
            dispatchWaitersLocked()
        }
        toWake.forEach { it.complete(Unit) }
    }

    suspend fun <T> withSharedAccess(block: suspend () -> T): T {
        val permit = acquireReadPermit()
        return try {
            block()
        } finally {
            permit.release()
        }
    }

    suspend fun <T> withExclusiveAccess(block: suspend () -> T): T {
        acquireWrite()
        return try {
            block()
        } finally {
            releaseWrite()
        }
    }

    internal fun activeReaderCountForTesting(): Int = synchronized(stateLock) { activeReaders }
    internal fun isWriterActiveForTesting(): Boolean = synchronized(stateLock) { writerActive }
}

/**
 * First-class yt-dlp extraction engine interface backed by embedded Chaquopy Python (`ChaquopyYtDlpEngine`).
 * Cleanly decoupled behind an interface for deterministic Robolectric/JVM testing.
 */
interface YtDlpEngine {
    val status: StateFlow<YtDlpEngineStatus>

    suspend fun ensureInitialized(): YtDlpEngineStatus
    suspend fun reloadRuntime(): YtDlpEngineStatus

    suspend fun searchYouTube(query: String, limit: Int = 18): YtDlpSearchResponse

    /** Searches public YouTube playlists by text query (for browse-without-a-link surfaces). */
    suspend fun searchPlaylists(query: String, limit: Int = 20): YtDlpPlaylistSearchResponse =
        YtDlpPlaylistSearchResponse(ok = false, errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE)

    /** Searches YouTube (Music) albums by text query; each album opens as a playlist. */
    suspend fun searchAlbums(query: String, limit: Int = 20): YtDlpPlaylistSearchResponse =
        YtDlpPlaylistSearchResponse(ok = false, errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE)

    suspend fun fetchPlaylistTracks(playlistUrl: String, limit: Int = 30): YtDlpSearchResponse =
        YtDlpSearchResponse(ok = false, errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE)

    suspend fun extractInfo(
        url: String,
        audioQualityId: String = "hi_res_96"
    ): YtDlpExtractResponse

    /**
     * Loads one bounded page of a YouTube playlist through the same extractor as [extractInfo].
     * Default fakes may ignore paging; the embedded yt-dlp engine honours it.
     */
    suspend fun extractPlaylistPage(
        url: String,
        startIndex: Int = 1,
        limit: Int = 50,
        audioQualityId: String = "hi_res_96"
    ): YtDlpExtractResponse = extractInfo(url, audioQualityId)

    suspend fun extractInfoFresh(
        url: String,
        audioQualityId: String = "hi_res_96"
    ): YtDlpExtractResponse = extractInfo(url, audioQualityId)

    suspend fun downloadAudio(
        url: String,
        outputDir: File,
        fileStem: String,
        audioQualityId: String = "hi_res_96",
        preferredExt: String = "M4A",
        onProgress: (YtDlpDownloadProgress) -> Unit = {}
    ): YtDlpDownloadResult
}

@Keep
class CancelSignalCallback(private val cancelledFlag: AtomicBoolean) {
    @Keep
    fun isCancelled(): Boolean = cancelledFlag.get()
}

@Keep
class DownloadProgressCallback(
    private val cancelledFlag: AtomicBoolean,
    private val onProgress: (YtDlpDownloadProgress) -> Unit
) {
    @Keep
    fun onProgress(
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Double,
        etaSeconds: Int,
        status: String
    ) {
        if (cancelledFlag.get()) return
        onProgress(
            YtDlpDownloadProgress(
                downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                totalBytes = totalBytes.coerceAtLeast(0L),
                speedBytesPerSec = speedBytesPerSec.toFloat().coerceAtLeast(0f),
                etaSeconds = etaSeconds,
                status = status
            )
        )
    }
}

class ChaquopyYtDlpEngine(
    private val context: Context
) : YtDlpEngine {

    companion object {
        private const val TAG = "ChaquopyYtDlpEngine"
        private const val RUNTIME_ROOT_DIR = "ytdlp_runtime"
        private const val ACTIVE_OVERRIDE_DIR = "active"
        private val workerCounter = AtomicInteger(0)
        private val pythonExecutor = ThreadPoolExecutor(
            4,
            8,
            45L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { runnable ->
            Thread(runnable, "auvelis-ytdlp-${workerCounter.incrementAndGet()}").apply {
                isDaemon = true
                priority = (Thread.NORM_PRIORITY - 1).coerceAtLeast(Thread.MIN_PRIORITY)
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }

        @Volatile
        private var instance: ChaquopyYtDlpEngine? = null

        fun getInstance(context: Context): ChaquopyYtDlpEngine {
            return instance ?: synchronized(this) {
                instance ?: ChaquopyYtDlpEngine(context.applicationContext).also { instance = it }
            }
        }
    }

    /**
     * Runs a blocking Chaquopy Python invocation on a daemon background worker while binding
     * coroutine cancellation directly via [kotlinx.coroutines.CancellableContinuation.invokeOnCancellation],
     * flipping [cancelFlag] immediately when cancellation begins without waiting for completion.
     *
     * When [heldReadPermit] is supplied, permit ownership transfers atomically to the worker thread
     * once execution begins: if the coroutine is cancelled mid-call, the coroutine unwinds immediately
     * while the read permit remains held until the worker actually exits [block], preventing
     * `YtDlpUpdater` from swapping or unloading Python modules out from under a cancelled worker.
     */
    internal suspend fun <T> runCancellablePythonCall(
        heldReadPermit: YtDlpRuntimeReadWriteGate.ReadPermit? = null,
        block: (cancelFlag: AtomicBoolean) -> T
    ): T = withContext(Dispatchers.IO) {
        try {
            ensureActive()
        } catch (t: Throwable) {
            heldReadPermit?.release()
            throw t
        }
        suspendCancellableCoroutine { cont ->
            val cancelFlag = AtomicBoolean(false)
            val permitOwnerClaimed = AtomicBoolean(false)
            val future = try {
                pythonExecutor.submit {
                    if (!permitOwnerClaimed.compareAndSet(false, true)) {
                        // Cancelled before worker started; invokeOnCancellation already released the permit.
                        if (cont.isActive) {
                            cont.resumeWithException(CancellationException("yt-dlp operation cancelled"))
                        }
                        return@submit
                    }
                    try {
                        if (cancelFlag.get()) {
                            if (cont.isActive) {
                                cont.resumeWithException(CancellationException("yt-dlp operation cancelled"))
                            }
                            return@submit
                        }
                        val result = block(cancelFlag)
                        if (cancelFlag.get()) {
                            if (cont.isActive) {
                                cont.resumeWithException(CancellationException("yt-dlp operation cancelled"))
                            }
                        } else if (cont.isActive) {
                            cont.resume(result)
                        }
                    } catch (ce: CancellationException) {
                        cancelFlag.set(true)
                        if (cont.isActive) cont.resumeWithException(ce)
                    } catch (t: Throwable) {
                        if (cancelFlag.get()) {
                            if (cont.isActive) {
                                cont.resumeWithException(CancellationException("yt-dlp operation cancelled"))
                            }
                        } else if (cont.isActive) {
                            cont.resumeWithException(t)
                        }
                    } finally {
                        heldReadPermit?.release()
                    }
                }
            } catch (t: Throwable) {
                if (permitOwnerClaimed.compareAndSet(false, true)) {
                    heldReadPermit?.release()
                }
                if (cont.isActive) cont.resumeWithException(t)
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation {
                cancelFlag.set(true)
                future.cancel(true)
                if (permitOwnerClaimed.compareAndSet(false, true)) {
                    // Worker never started; release permit immediately so writers are never starved.
                    heldReadPermit?.release()
                }
                // Otherwise worker has already claimed ownership and WILL release permit in its finally block.
            }
        }
    }

    /**
     * Acquires a shared runtime read permit and executes [block] on the Python worker pool,
     * keeping the read permit held until the worker thread finishes even if the caller is cancelled.
     */
    internal suspend fun <T> runSharedWorkerUnderRuntimeGate(
        block: (cancelFlag: AtomicBoolean) -> T
    ): T {
        val permit = runtimeGate.acquireReadPermit()
        return runCancellablePythonCall(heldReadPermit = permit, block = block)
    }

    private val appContext = context.applicationContext ?: context
    private val _status = MutableStateFlow(YtDlpEngineStatus())
    override val status: StateFlow<YtDlpEngineStatus> = _status.asStateFlow()

    internal val runtimeGate = YtDlpRuntimeReadWriteGate()
    private val runtimeInitLock = Any()
    private val moduleRef = AtomicReference<PyObject?>(null)
    private val startupRecoveryCompleted = AtomicBoolean(false)

    fun runtimeRootDirectory(): File {
        return File(appContext.filesDir, RUNTIME_ROOT_DIR)
    }

    fun activeOverrideDirectory(): File {
        return File(runtimeRootDirectory(), ACTIVE_OVERRIDE_DIR)
    }

    fun isInitializedInMemory(): Boolean {
        val current = _status.value
        return moduleRef.get() != null && current.isAvailable && current.healthCheckPassed
    }

    override suspend fun ensureInitialized(): YtDlpEngineStatus {
        val current = _status.value
        if (moduleRef.get() != null && current.isAvailable && current.healthCheckPassed) {
            return current
        }
        return withContext(Dispatchers.IO) {
            val fastRecheck = _status.value
            if (moduleRef.get() != null && fastRecheck.isAvailable && fastRecheck.healthCheckPassed) {
                return@withContext fastRecheck
            }
            runtimeGate.withExclusiveAccess {
                val rechecked = _status.value
                if (moduleRef.get() != null && rechecked.isAvailable && rechecked.healthCheckPassed) {
                    rechecked
                } else {
                    initOrReloadUnderLock(forceReload = false)
                }
            }
        }
    }

    override suspend fun reloadRuntime(): YtDlpEngineStatus = withContext(Dispatchers.IO) {
        runtimeGate.withExclusiveAccess {
            initOrReloadUnderLock(forceReload = true)
        }
    }

    /**
     * Executes a transactional runtime mutation (such as `YtDlpUpdater` swap/rollback/reset)
     * with exclusive access to the embedded Python runtime so no search, extraction, or download
     * runs concurrently with directory swaps or `sys.modules` reloads.
     *
     * Passes a deadlock-free [reloadLocked] lambda that reloads Python while already holding
     * the exclusive write lock.
     */
    internal suspend fun <T> withExclusiveRuntimeUpdate(
        block: suspend (reloadLocked: suspend () -> YtDlpEngineStatus) -> T
    ): T = withContext(Dispatchers.IO) {
        runtimeGate.withExclusiveAccess {
            block {
                withContext(Dispatchers.IO) {
                    initOrReloadUnderLock(forceReload = true)
                }
            }
        }
    }

    private fun initOrReloadUnderLock(forceReload: Boolean): YtDlpEngineStatus {
        synchronized(runtimeInitLock) {
            if (!forceReload && moduleRef.get() != null && _status.value.isAvailable && _status.value.healthCheckPassed) {
                return _status.value
            }
            return try {
                if (startupRecoveryCompleted.compareAndSet(false, true)) {
                    YtDlpUpdater.recoverInterruptedUpdateIfNeeded(appContext)
                }
                AndroidJsBridge.init(appContext)
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(appContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("obsidian_ytdlp")
                moduleRef.set(mod)

                val overrideDir = activeOverrideDirectory()
                val validOverridePath = overrideDir.takeIf {
                    it.isDirectory && File(it, "yt_dlp/__init__.py").isFile
                }?.absolutePath

                val infoJson = mod.callAttr(
                    "configure_runtime",
                    validOverridePath,
                    AndroidJsBridge,
                    forceReload
                ).toString()

                val parsed = parseStatusJson(infoJson)
                _status.value = parsed
                if (parsed.isAvailable && parsed.healthCheckPassed) {
                    YtDlpRuntimePolicy.persistRuntimeMetadata(appContext, parsed)
                }
                parsed
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to initialize Chaquopy yt-dlp engine: ${t.message}")
                val failed = YtDlpEngineStatus(
                    isInitialized = true,
                    isAvailable = false,
                    healthCheckPassed = false,
                    jsRuntimeAvailable = AndroidJsBridge.isAvailable(),
                    jsRuntimeLabel = AndroidJsBridge.describeRuntimeStatus(),
                    lastError = t.message ?: t::class.java.simpleName
                )
                _status.value = failed
                failed
            }
        }
    }

    private val inFlightSearches = ConcurrentHashMap<String, CompletableDeferred<YtDlpSearchResponse>>()

    /**
     * Coalesces identical concurrent YouTube searches (same query + limit) onto one in-flight
     * yt-dlp call: playback, download and fallback paths share the owner's immutable response
     * instead of opening duplicate network requests for the same search.
     */
    override suspend fun searchYouTube(query: String, limit: Int): YtDlpSearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return@withContext YtDlpSearchResponse(ok = true, tracks = emptyList())
        }
        val boundedLimit = limit.coerceIn(1, 30)
        val searchKey = "$cleanQuery\u0000$boundedLimit"
        var isOwner = false
        val shared = inFlightSearches.computeIfAbsent(searchKey) {
            isOwner = true
            CompletableDeferred()
        }
        if (!isOwner) {
            val sharedResult = shared.await()
            // A cancelled owner must never poison this caller: fall back to an independent search.
            if (sharedResult.errorKind != YtDlpErrorKind.CANCELLED) {
                return@withContext sharedResult
            }
            return@withContext performYouTubeSearch(cleanQuery, boundedLimit)
        }
        try {
            val result = performYouTubeSearch(cleanQuery, boundedLimit)
            shared.complete(result)
            result
        } catch (ce: CancellationException) {
            // Release waiters with a cancelled response rather than cancelling their coroutines too.
            shared.complete(
                YtDlpSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.CANCELLED,
                    errorMessage = "Search cancelled"
                )
            )
            throw ce
        } catch (t: Throwable) {
            shared.completeExceptionally(t)
            throw t
        } finally {
            inFlightSearches.remove(searchKey, shared)
        }
    }

    // --- Optional self-hosted yt-relay (tools/yt-relay/server.py): YouTube search +
    // stream extraction on the user's server; audio still streams direct from
    // YouTube. Any relay failure returns null and embedded yt-dlp runs unchanged.
    // Fresh/recovery extraction (bypassCache) deliberately skips the relay so
    // 403 recovery always re-resolves locally.
    private fun relayConfig(): Pair<String, String>? {
        val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        val base = prefs.getString("ytRelayBaseUrl", "")?.trim()?.trimEnd('/') ?: return null
        if (!base.startsWith("https://") && !base.startsWith("http://")) return null
        return base to (prefs.getString("ytRelayToken", "") ?: "")
    }

    private suspend fun relayGetJson(path: String): String? {
        val (base, token) = relayConfig() ?: return null
        return try {
            val request = Request.Builder()
                .url(base + path)
                .header("Accept", "application/json")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .get()
                .build()
            val client = ObsidianHttpClient.baseClient.newBuilder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            client.executeCancellable(request) { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            null
        }
    }

    private suspend fun relaySearch(query: String, limit: Int): YtDlpSearchResponse? =
        withTimeoutOrNull(13_000L) {
            val body = relayGetJson(
                "/search?q=${URLEncoder.encode(query, "UTF-8")}&limit=$limit"
            ) ?: return@withTimeoutOrNull null
            runCatching { parseSearchResponse(body) }.getOrNull()?.takeIf { it.ok }
        }

    private suspend fun relayExtract(url: String, audioQualityId: String): YtDlpExtractResponse? =
        withTimeoutOrNull(15_000L) {
            val body = relayGetJson(
                "/extract?url=${URLEncoder.encode(url, "UTF-8")}" +
                    "&quality=${URLEncoder.encode(audioQualityId, "UTF-8")}"
            ) ?: return@withTimeoutOrNull null
            runCatching { parseExtractResponse(body) }.getOrNull()
                ?.takeIf { it.ok && it.tracks.any { t -> t.bestAudioFormat != null } }
        }

    private suspend fun performYouTubeSearch(cleanQuery: String, boundedLimit: Int): YtDlpSearchResponse {
        relaySearch(cleanQuery, boundedLimit)?.let { return it }
        // Innertube search fast path: one direct POST (ANDROID_VR) versus
        // yt-dlp's search scrape. Any failure falls through unchanged.
        YouTubeInnertubeFastExtractor.searchFast(cleanQuery, boundedLimit)?.let { fastTracks ->
            if (fastTracks.isNotEmpty()) {
                Log.d(TAG, "Innertube search fast path hit query='$cleanQuery' results=${fastTracks.size}")
                return YtDlpSearchResponse(ok = true, tracks = fastTracks)
            }
        }
        val engineStatus = ensureInitialized()
        if (!engineStatus.isAvailable) {
            return YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }

        val permit = runtimeGate.acquireReadPermit()
        val mod = moduleRef.get()
        if (!_status.value.isAvailable || mod == null) {
            permit.release()
            return YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }
        try {
            val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                mod.callAttr(
                    "search_youtube",
                    cleanQuery,
                    boundedLimit,
                    CancelSignalCallback(cancelFlag)
                ).toString()
            }
            return parseSearchResponse(rawJson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.fromCode(null, t.message),
                errorMessage = t.message ?: "YouTube search failed"
            )
        }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): YtDlpPlaylistSearchResponse =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isBlank()) {
                return@withContext YtDlpPlaylistSearchResponse(ok = true, playlists = emptyList())
            }
            val boundedLimit = limit.coerceIn(1, 30)
            val engineStatus = ensureInitialized()
            if (!engineStatus.isAvailable) {
                return@withContext YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                    errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
                )
            }
            val permit = runtimeGate.acquireReadPermit()
            val mod = moduleRef.get()
            if (!_status.value.isAvailable || mod == null) {
                permit.release()
                return@withContext YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                    errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
                )
            }
            try {
                val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                    mod.callAttr(
                        "search_playlists",
                        cleanQuery,
                        boundedLimit,
                        CancelSignalCallback(cancelFlag)
                    ).toString()
                }
                parsePlaylistSearchResponse(rawJson)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.fromCode(null, t.message),
                    errorMessage = t.message ?: "Playlist search failed"
                )
            }
        }

    override suspend fun searchAlbums(query: String, limit: Int): YtDlpPlaylistSearchResponse =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isBlank()) {
                return@withContext YtDlpPlaylistSearchResponse(ok = true, playlists = emptyList())
            }
            val boundedLimit = limit.coerceIn(1, 30)
            val engineStatus = ensureInitialized()
            if (!engineStatus.isAvailable) {
                return@withContext YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                    errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
                )
            }
            val permit = runtimeGate.acquireReadPermit()
            val mod = moduleRef.get()
            if (!_status.value.isAvailable || mod == null) {
                permit.release()
                return@withContext YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                    errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
                )
            }
            try {
                val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                    mod.callAttr(
                        "search_albums",
                        cleanQuery,
                        boundedLimit,
                        CancelSignalCallback(cancelFlag)
                    ).toString()
                }
                parseAlbumSearchResponse(rawJson)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                YtDlpPlaylistSearchResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.fromCode(null, t.message),
                    errorMessage = t.message ?: "Album search failed"
                )
            }
        }

    override suspend fun fetchPlaylistTracks(playlistUrl: String, limit: Int): YtDlpSearchResponse = withContext(Dispatchers.IO) {
        val cleanUrl = playlistUrl.trim()
        if (cleanUrl.isBlank()) {
            return@withContext YtDlpSearchResponse(ok = true, tracks = emptyList())
        }
        val engineStatus = ensureInitialized()
        if (!engineStatus.isAvailable) {
            return@withContext YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }

        val permit = runtimeGate.acquireReadPermit()
        val mod = moduleRef.get()
        if (!_status.value.isAvailable || mod == null) {
            permit.release()
            return@withContext YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }
        try {
            val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                mod.callAttr(
                    "fetch_playlist_tracks",
                    cleanUrl,
                    limit.coerceIn(1, 50),
                    CancelSignalCallback(cancelFlag)
                ).toString()
            }
            parseSearchResponse(rawJson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            YtDlpSearchResponse(
                ok = false,
                errorKind = YtDlpErrorKind.fromCode(null, t.message),
                errorMessage = t.message ?: "YouTube chart fetch failed"
            )
        }
    }

    private val inFlightExtractions = ConcurrentHashMap<String, CompletableDeferred<YtDlpExtractResponse>>()

    /**
     * Coalesces identical concurrent player-response extractions (same URL + quality) onto one
     * yt-dlp call: link resolution and playback fallbacks share the owner's immutable response
     * instead of opening duplicate network requests for the same video. `extractInfoFresh`
     * deliberately bypasses this map so recovery always re-resolves.
     */
    override suspend fun extractInfo(url: String, audioQualityId: String): YtDlpExtractResponse =
        extractCoalesced(url = url, audioQualityId = audioQualityId, playlistStart = 0, playlistLimit = 0)

    override suspend fun extractPlaylistPage(
        url: String,
        startIndex: Int,
        limit: Int,
        audioQualityId: String
    ): YtDlpExtractResponse = extractCoalesced(
        url = url,
        audioQualityId = audioQualityId,
        playlistStart = startIndex.coerceAtLeast(1),
        playlistLimit = limit.coerceIn(1, 100)
    )

    private suspend fun extractCoalesced(
        url: String,
        audioQualityId: String,
        playlistStart: Int,
        playlistLimit: Int
    ): YtDlpExtractResponse {
        // Page 1 identifies with the plain extraction key so link/playback callers still coalesce.
        val pageKey = if (playlistStart <= 1 && (playlistLimit == 0 || playlistLimit == 50)) {
            ""
        } else {
            "\u0000p$playlistStart:$playlistLimit"
        }
        val extractionKey = "${url.trim()}\u0000$audioQualityId$pageKey"
        var isOwner = false
        val shared = inFlightExtractions.computeIfAbsent(extractionKey) {
            isOwner = true
            CompletableDeferred()
        }
        if (!isOwner) {
            val sharedResult = shared.await()
            // A cancelled owner must never poison this caller: fall back to an independent extraction.
            if (sharedResult.errorKind != YtDlpErrorKind.CANCELLED) {
                return sharedResult
            }
            return extractInfoInternal(
                url = url,
                audioQualityId = audioQualityId,
                bypassCache = false,
                playlistStart = playlistStart,
                playlistLimit = playlistLimit
            )
        }
        try {
            val result = extractInfoInternal(
                url = url,
                audioQualityId = audioQualityId,
                bypassCache = false,
                playlistStart = playlistStart,
                playlistLimit = playlistLimit
            )
            shared.complete(result)
            return result
        } catch (ce: CancellationException) {
            // Release waiters with a cancelled response rather than cancelling their coroutines too.
            shared.complete(
                YtDlpExtractResponse(
                    ok = false,
                    errorKind = YtDlpErrorKind.CANCELLED,
                    errorMessage = "Extraction cancelled"
                )
            )
            throw ce
        } catch (t: Throwable) {
            shared.completeExceptionally(t)
            throw t
        } finally {
            inFlightExtractions.remove(extractionKey, shared)
        }
    }

    override suspend fun extractInfoFresh(url: String, audioQualityId: String): YtDlpExtractResponse =
        extractInfoInternal(url = url, audioQualityId = audioQualityId, bypassCache = true)

    private suspend fun extractInfoInternal(
        url: String,
        audioQualityId: String,
        bypassCache: Boolean,
        playlistStart: Int = 0,
        playlistLimit: Int = 0
    ): YtDlpExtractResponse = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            return@withContext YtDlpExtractResponse(
                ok = false,
                errorKind = YtDlpErrorKind.UNKNOWN,
                errorMessage = "Empty YouTube URL"
            )
        }
        // Relay extraction first (single videos only; playlists stay local).
        // Fresh calls bypass the relay so 403-recovery re-resolves on-device.
        if (!bypassCache && playlistStart <= 1 && !cleanUrl.contains("list=")) {
            relayExtract(cleanUrl, audioQualityId)?.let { return@withContext it }
        }
        // Innertube fast path (single videos): one direct player POST with
        // ANDROID_VR returns playable audio URLs in a single round-trip,
        // versus yt-dlp's multi-request cascade below. Any failure falls
        // through to full extraction unchanged. Fresh (bypassCache) calls
        // skip it so 403-recovery always re-resolves via yt-dlp.
        if (!bypassCache && playlistStart <= 1 && !cleanUrl.contains("list=")) {
            YouTubeInnertubeFastExtractor.videoIdFromUrl(cleanUrl)?.let { videoId ->
                YouTubeInnertubeFastExtractor.extractFast(videoId, audioQualityId)?.let { track ->
                    Log.d(TAG, "Innertube fast path hit videoId=$videoId formats=${track.formats.size}")
                    return@withContext YtDlpExtractResponse(
                        ok = true,
                        tracks = listOf(track),
                        clientProfile = "innertube_fast",
                        extractorVersion = _status.value.ytDlpVersion,
                        ejsVersion = _status.value.ytDlpEjsVersion
                    )
                }
            }
        }
        val engineStatus = ensureInitialized()
        if (!engineStatus.isAvailable) {
            return@withContext YtDlpExtractResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage,
                extractorVersion = engineStatus.ytDlpVersion,
                ejsVersion = engineStatus.ytDlpEjsVersion
            )
        }

        val permit = runtimeGate.acquireReadPermit()
        val mod = moduleRef.get()
        if (!_status.value.isAvailable || mod == null) {
            permit.release()
            return@withContext YtDlpExtractResponse(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage,
                extractorVersion = _status.value.ytDlpVersion,
                ejsVersion = _status.value.ytDlpEjsVersion
            )
        }
        try {
            val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                mod.callAttr(
                    "extract_info",
                    cleanUrl,
                    audioQualityId,
                    CancelSignalCallback(cancelFlag),
                    bypassCache,
                    playlistStart,
                    playlistLimit
                ).toString()
            }
            parseExtractResponse(rawJson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            YtDlpExtractResponse(
                ok = false,
                errorKind = YtDlpErrorKind.fromCode(null, t.message),
                errorMessage = t.message ?: "YouTube extraction failed",
                extractorVersion = _status.value.ytDlpVersion,
                ejsVersion = _status.value.ytDlpEjsVersion
            )
        }
    }

    override suspend fun downloadAudio(
        url: String,
        outputDir: File,
        fileStem: String,
        audioQualityId: String,
        preferredExt: String,
        onProgress: (YtDlpDownloadProgress) -> Unit
    ): YtDlpDownloadResult = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            return@withContext YtDlpDownloadResult(
                ok = false,
                errorKind = YtDlpErrorKind.UNKNOWN,
                errorMessage = "Empty YouTube URL"
            )
        }
        val engineStatus = ensureInitialized()
        if (!engineStatus.isAvailable) {
            return@withContext YtDlpDownloadResult(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = engineStatus.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }

        val permit = runtimeGate.acquireReadPermit()
        val mod = moduleRef.get()
        if (!_status.value.isAvailable || mod == null) {
            permit.release()
            return@withContext YtDlpDownloadResult(
                ok = false,
                errorKind = YtDlpErrorKind.RUNTIME_UNAVAILABLE,
                errorMessage = _status.value.lastError ?: YtDlpErrorKind.RUNTIME_UNAVAILABLE.userMessage
            )
        }
        try {
            val rawJson = runCancellablePythonCall(heldReadPermit = permit) { cancelFlag ->
                mod.callAttr(
                    "download_audio",
                    cleanUrl,
                    outputDir.absolutePath,
                    fileStem,
                    audioQualityId,
                    preferredExt,
                    DownloadProgressCallback(cancelFlag, onProgress),
                    CancelSignalCallback(cancelFlag)
                ).toString()
            }
            parseDownloadResult(rawJson)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            YtDlpDownloadResult(
                ok = false,
                errorKind = YtDlpErrorKind.fromCode(null, t.message),
                errorMessage = t.message ?: "yt-dlp audio download failed"
            )
        }
    }

    internal fun parseStatusJson(rawJson: String): YtDlpEngineStatus {
        val obj = JSONObject(rawJson)
        val ytVer = obj.optString("yt_dlp_version", "")
        val hasVersion = ytVer.isNotBlank() && ytVer != "unavailable"
        val healthOk = if (obj.has("health_check_ok")) obj.optBoolean("health_check_ok", hasVersion) else hasVersion
        val healthErr = obj.optString("health_check_error", "").takeIf { it.isNotBlank() }
        val available = hasVersion && healthOk
        return YtDlpEngineStatus(
            isInitialized = true,
            isAvailable = available,
            healthCheckPassed = healthOk,
            ytDlpVersion = ytVer,
            ytDlpEjsVersion = obj.optString("yt_dlp_ejs_version", ""),
            pythonVersion = obj.optString("python_version", ""),
            isOverrideActive = obj.optBoolean("override_active", false),
            overridePath = obj.optString("override_path", ""),
            jsRuntimeAvailable = obj.optBoolean("js_runtime_available", false),
            jsRuntimeLabel = obj.optString("js_runtime_label", "Standby"),
            lastError = when {
                available -> null
                healthErr != null -> healthErr
                else -> "yt-dlp package unavailable"
            }
        )
    }

    internal fun parseSearchResponse(rawJson: String): YtDlpSearchResponse {
        val obj = JSONObject(rawJson)
        val ok = obj.optBoolean("ok", false)
        val errCode = obj.optString("error_code", "")
        val errMsg = obj.optString("error_message", "")
        val tracks = parseTracksArray(obj.optJSONArray("tracks"))
        return YtDlpSearchResponse(
            ok = ok,
            tracks = tracks,
            errorKind = if (ok) YtDlpErrorKind.NONE else YtDlpErrorKind.fromCode(errCode, errMsg),
            errorMessage = errMsg
        )
    }

    internal fun parsePlaylistSearchResponse(rawJson: String): YtDlpPlaylistSearchResponse {
        val obj = JSONObject(rawJson)
        val ok = obj.optBoolean("ok", false)
        val errCode = obj.optString("error_code", "")
        val errMsg = obj.optString("error_message", "")
        val arr = obj.optJSONArray("playlists")
        val playlists = ArrayList<YtDlpPlaylistInfo>()
        val seen = HashSet<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val playlistId = item.optString("playlist_id", "").trim()
                val title = item.optString("title", "").trim()
                if (playlistId.isBlank() || title.isBlank() || !seen.add(playlistId)) continue
                playlists.add(
                    YtDlpPlaylistInfo(
                        playlistId = playlistId,
                        title = title,
                        channel = item.optString("channel", "").trim(),
                        trackCount = item.optInt("track_count", 0),
                        thumbnailUrl = item.optString("thumbnail_url", "").trim(),
                        webpageUrl = item.optString("webpage_url", "").trim()
                            .ifBlank { "https://music.youtube.com/playlist?list=$playlistId" }
                    )
                )
            }
        }
        return YtDlpPlaylistSearchResponse(
            ok = ok,
            playlists = playlists,
            errorKind = if (ok) YtDlpErrorKind.NONE else YtDlpErrorKind.fromCode(errCode, errMsg),
            errorMessage = errMsg
        )
    }

    internal fun parseAlbumSearchResponse(rawJson: String): YtDlpPlaylistSearchResponse {
        val obj = JSONObject(rawJson)
        val ok = obj.optBoolean("ok", false)
        val errCode = obj.optString("error_code", "")
        val errMsg = obj.optString("error_message", "")
        val arr = obj.optJSONArray("albums")
        val albums = ArrayList<YtDlpPlaylistInfo>()
        val seen = HashSet<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val albumId = item.optString("album_id", "").trim()
                val title = item.optString("title", "").trim()
                if (albumId.isBlank() || title.isBlank() || !seen.add(albumId)) continue
                albums.add(
                    YtDlpPlaylistInfo(
                        playlistId = albumId,
                        title = title,
                        channel = item.optString("artist", "").trim(),
                        trackCount = item.optInt("track_count", 0),
                        thumbnailUrl = item.optString("thumbnail_url", "").trim(),
                        webpageUrl = item.optString("webpage_url", "").trim()
                            .ifBlank { "https://music.youtube.com/playlist?list=$albumId" }
                    )
                )
            }
        }
        return YtDlpPlaylistSearchResponse(
            ok = ok,
            playlists = albums,
            errorKind = if (ok) YtDlpErrorKind.NONE else YtDlpErrorKind.fromCode(errCode, errMsg),
            errorMessage = errMsg
        )
    }

    internal fun parseExtractResponse(rawJson: String): YtDlpExtractResponse {
        val obj = JSONObject(rawJson)
        val ok = obj.optBoolean("ok", false)
        val errCode = obj.optString("error_code", "")
        val errMsg = obj.optString("error_message", "")
        val failureStage = obj.optString("failure_stage", "")
        val kind = if (ok) YtDlpErrorKind.NONE else YtDlpErrorKind.fromCode(errCode, errMsg)
        val parsedStatus = obj.optInt("http_status", 0)
        val resolvedStatus = if (parsedStatus > 0) parsedStatus else inferHttpStatusFromKind(kind)
        val tracks = parseTracksArray(obj.optJSONArray("tracks"))
        val extractorVersion = obj.optString("extractor_version", "").ifBlank { _status.value.ytDlpVersion }
        val ejsVersion = obj.optString("ejs_version", "").ifBlank { _status.value.ytDlpEjsVersion }
        val clientProfile = obj.optString("client_profile", "")
        return YtDlpExtractResponse(
            ok = ok,
            isPlaylist = obj.optBoolean("is_playlist", false),
            playlistTitle = obj.optString("playlist_title", ""),
            playlistId = obj.optString("playlist_id", ""),
            playlistChannel = obj.optString("playlist_channel", ""),
            playlistDescription = obj.optString("playlist_description", ""),
            playlistThumbnailUrl = obj.optString("playlist_thumbnail", ""),
            playlistTrackCount = obj.optInt("playlist_track_count", 0),
            playlistLastUpdatedEpochSeconds = obj.optLong("playlist_modified_epoch_seconds", 0L),
            playlistPageStart = obj.optInt("playlist_page_start", 0),
            playlistHasMore = obj.optBoolean("playlist_has_more", false),
            playlistEmpty = obj.optBoolean("playlist_empty", false),
            tracks = tracks,
            errorKind = kind,
            errorMessage = errMsg,
            failureStage = failureStage,
            httpStatus = resolvedStatus,
            extractorVersion = extractorVersion,
            ejsVersion = ejsVersion,
            clientProfile = clientProfile
        )
    }

    internal fun parseDownloadResult(rawJson: String): YtDlpDownloadResult {
        val obj = JSONObject(rawJson)
        val ok = obj.optBoolean("ok", false)
        val errCode = obj.optString("error_code", "")
        val errMsg = obj.optString("error_message", "")
        val failureStage = obj.optString("failure_stage", "")
        val kind = if (ok) YtDlpErrorKind.NONE else YtDlpErrorKind.fromCode(errCode, errMsg)
        val parsedStatus = obj.optInt("http_status", 0)
        val resolvedStatus = if (parsedStatus > 0) parsedStatus else inferHttpStatusFromKind(kind)
        val failedUrlsArr = obj.optJSONArray("failed_urls")
        val failedUrls = if (failedUrlsArr != null && failedUrlsArr.length() > 0) {
            ArrayList<String>(failedUrlsArr.length()).apply {
                for (i in 0 until failedUrlsArr.length()) {
                    val u = failedUrlsArr.optString(i, "").trim()
                    if (u.isNotBlank()) add(u)
                }
            }
        } else {
            emptyList()
        }
        val extractorVersion = obj.optString("extractor_version", "").ifBlank { _status.value.ytDlpVersion }
        val ejsVersion = obj.optString("ejs_version", "").ifBlank { _status.value.ytDlpEjsVersion }
        val clientProfile = obj.optString("client_profile", "")
        return YtDlpDownloadResult(
            ok = ok,
            filePath = obj.optString("file_path", ""),
            ext = obj.optString("ext", ""),
            fileSizeBytes = obj.optLong("file_size_bytes", 0L),
            videoId = obj.optString("video_id", ""),
            webpageUrl = obj.optString("webpage_url", ""),
            title = obj.optString("title", ""),
            artist = obj.optString("artist", ""),
            durationSeconds = obj.optInt("duration_seconds", 0),
            thumbnailUrl = obj.optString("thumbnail_url", ""),
            abrKbps = obj.optInt("abr_kbps", 0),
            codec = obj.optString("codec", ""),
            errorKind = kind,
            errorMessage = errMsg,
            failureStage = failureStage,
            httpStatus = resolvedStatus,
            failedUrls = failedUrls,
            extractorVersion = extractorVersion,
            ejsVersion = ejsVersion,
            clientProfile = clientProfile
        )
    }

    private fun inferHttpStatusFromKind(kind: YtDlpErrorKind): Int = when (kind) {
        YtDlpErrorKind.HTTP_403 -> 403
        YtDlpErrorKind.HTTP_404 -> 404
        YtDlpErrorKind.HTTP_429 -> 429
        YtDlpErrorKind.HTTP_5XX -> 503
        else -> 0
    }

    private fun parseTracksArray(arr: JSONArray?): List<YtDlpTrackInfo> {
        if (arr == null || arr.length() == 0) return emptyList()
        val list = ArrayList<YtDlpTrackInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val formatsArr = item.optJSONArray("formats")
            val formats = if (formatsArr != null && formatsArr.length() > 0) {
                ArrayList<YtDlpAudioFormat>(formatsArr.length()).apply {
                    for (j in 0 until formatsArr.length()) {
                        val f = formatsArr.optJSONObject(j) ?: continue
                        val headersObj = f.optJSONObject("http_headers")
                        val headersMap = if (headersObj != null) {
                            LinkedHashMap<String, String>().apply {
                                val keys = headersObj.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    val v = headersObj.optString(k, "")
                                    if (v.isNotBlank()) put(k, v)
                                }
                            }
                        } else emptyMap()
                        add(
                            YtDlpAudioFormat(
                                formatId = f.optString("format_id", ""),
                                ext = f.optString("ext", ""),
                                acodec = f.optString("acodec", ""),
                                abrKbps = f.optInt("abr_kbps", 0),
                                tbrKbps = f.optInt("tbr_kbps", 0),
                                asrHz = f.optInt("asr_hz", 0),
                                filesizeBytes = f.optLong("filesize_bytes", 0L),
                                url = f.optString("url", ""),
                                httpHeaders = headersMap,
                                formatNote = f.optString("format_note", ""),
                                protocol = f.optString("protocol", "https"),
                                isAudioOnly = f.optBoolean("is_audio_only", true),
                                qualityScore = f.optDouble("quality_score", 0.0)
                            )
                        )
                    }
                }
            } else emptyList()

            list.add(
                YtDlpTrackInfo(
                    videoId = item.optString("video_id", ""),
                    webpageUrl = item.optString("webpage_url", ""),
                    title = item.optString("title", ""),
                    artist = item.optString("artist", ""),
                    channel = item.optString("channel", ""),
                    album = item.optString("album", ""),
                    durationSeconds = item.optInt("duration_seconds", 0),
                    thumbnailUrl = item.optString("thumbnail_url", ""),
                    releaseYear = item.optString("release_year", ""),
                    viewCount = item.optLong("view_count", 0L),
                    isLive = item.optBoolean("is_live", false),
                    isUpcoming = item.optBoolean("is_upcoming", false),
                    availability = item.optString("availability", ""),
                    playlistIndex = item.optInt("playlist_index", 0),
                    formats = formats
                )
            )
        }
        return list
    }
}
