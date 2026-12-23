package com.anuj.obsidian

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

// Crash logs are shareable (FileProvider logs/ path), so credentials must never reach disk.
private val CrashLogUrlUserInfo = Regex("""(https?://)([^/\s:@]+):([^@\s/]+)@""", RegexOption.IGNORE_CASE)
private val CrashLogBearer = Regex("""(bearer\s+)[A-Za-z0-9._~+/=-]{8,}""", RegexOption.IGNORE_CASE)
private val CrashLogSecretParam = Regex(
    """([?&\s](?:p|password|passwd|pass|pwd|t|token|s|salt|api_key|apikey|api_sig|sk|secret|auth|session|pin|access_token|refresh_token)=)[^&\s"']+""",
    RegexOption.IGNORE_CASE
)

internal fun redactCrashLogText(raw: String): String =
    raw.replace(CrashLogUrlUserInfo, "$1$2:***@")
        .replace(CrashLogBearer, "$1***")
        .replace(CrashLogSecretParam, "$1***")

data class CrashLogEntry(
    val id: Long = ObsidianCrashLogger.nextId(),
    val timestamp: Long = System.currentTimeMillis(),
    val level: String = "ERROR",
    val tag: String = "Obsidian",
    val message: String = "",
    val stackTrace: String? = null,
    val diagnosticAdvice: String? = null,
    val deviceState: String? = null,
    val rootCause: String? = null,
    val failingFrame: String? = null
)

data class RecurringCrashGroup(
    val signature: String,
    val exceptionType: String,
    val topStackFrame: String,
    val sampleMessage: String,
    val count: Int,
    val lastTimestamp: Long
)

object ObsidianCrashLogger {
    private const val TAG = "ObsidianCrashLogger"
    private const val MAX_LOGS = 200
    private const val MAX_LOG_FILE_BYTES = 384 * 1024L
    private const val MAX_ROTATED_FILES = 4
    private const val PREFS_EXIT_REASONS = "obsidian_crash_exit_tracking"
    private const val KEY_LAST_EXIT_TS = "last_exit_info_timestamp"

    private val idCounter = AtomicLong(System.currentTimeMillis() * 1000L)
    private val fileLock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ObsidianCrashLogIO").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var logDir: File? = null
    @Volatile
    private var processStartMs: Long = System.currentTimeMillis()
    @Volatile
    var telemetryProvider: (() -> String)? = null

    private val _logs = MutableStateFlow<List<CrashLogEntry>>(emptyList())
    val logs: StateFlow<List<CrashLogEntry>> = _logs.asStateFlow()

    private val _recurringGroups = MutableStateFlow<List<RecurringCrashGroup>>(emptyList())
    val recurringGroups: StateFlow<List<RecurringCrashGroup>> = _recurringGroups.asStateFlow()

    fun nextId(): Long = idCounter.incrementAndGet()

    /**
     * Returns a reusable [kotlinx.coroutines.CoroutineExceptionHandler] that records uncaught
     * coroutine exceptions without terminating the app process.
     */
    fun coroutineExceptionHandler(tag: String): kotlinx.coroutines.CoroutineExceptionHandler =
        kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            if (throwable is kotlinx.coroutines.CancellationException) return@CoroutineExceptionHandler
            if (throwable is VirtualMachineError || throwable is LinkageError) {
                runCatching {
                    logExceptionInternal(
                        throwable = throwable,
                        context = "FatalCoroutine[$tag]",
                        syncPersist = true,
                        threadName = Thread.currentThread().name
                    )
                }
                Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread.currentThread(), throwable)
                throw throwable
            }
            logException(throwable, "Coroutine[$tag]")
        }

    internal fun isGlRenderThreadName(threadName: String): Boolean =
        threadName.startsWith("GLThread") || threadName.startsWith("ObsidianMilkdropGLThread")

    internal fun shouldIsolateUncaughtGlException(threadName: String, throwable: Throwable): Boolean =
        isGlRenderThreadName(threadName) && throwable is Exception

    fun startupElapsedMs(nowMs: Long = System.currentTimeMillis()): Long =
        (nowMs - processStartMs).coerceAtLeast(0L)

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        processStartMs = System.currentTimeMillis()
        CrashLoopManager.onProcessStartupReset()

        val logsFolder = File(appCtx.filesDir, "logs")
        logDir = logsFolder
        runCatching {
            ioExecutor.execute {
                runCatching {
                    logsFolder.mkdirs()
                    loadPersistedLogs(logsFolder)
                    collectHistoricalExitReasons(appCtx)
                }
            }
        }

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val isolateGlException = shouldIsolateUncaughtGlException(thread.name, throwable)
            try {
                logExceptionInternal(
                    throwable = throwable,
                    context = "Uncaught[${thread.name}]",
                    syncPersist = true,
                    threadName = thread.name
                )
                val elapsedMs = startupElapsedMs()
                if (!isolateGlException && CrashLoopManager.isWithinStartupCrashWindow(elapsedMs)) {
                    CrashLoopManager.recordStartupCrash(
                        appCtx,
                        "${throwable.javaClass.simpleName}: ${throwable.message ?: "Fatal crash"}"
                    )
                }
            } catch (_: Throwable) {
                // Never mask original uncaught exception
            }
            if (isolateGlException) {
                Log.e(TAG, "Isolated recoverable GLThread exception on ${thread.name}; keeping app & audio alive", throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    fun extractDeepestCause(throwable: Throwable): Throwable {
        val visited = HashSet<Throwable>(8)
        var current: Throwable = throwable
        while (visited.add(current)) {
            val next = current.cause ?: break
            current = next
        }
        return current
    }

    fun formatCausalChain(throwable: Throwable): String {
        val chain = mutableListOf<String>()
        val visited = HashSet<Throwable>(8)
        var current: Throwable? = throwable
        while (current != null && visited.add(current) && chain.size < 6) {
            val type = current.javaClass.simpleName.ifBlank { "Throwable" }
            val msg = current.message?.take(140)?.replace('\n', ' ')?.trim().orEmpty()
            chain.add(if (msg.isNotBlank()) "$type: $msg" else type)
            current = current.cause
        }
        return chain.joinToString("  <-  ")
    }

    fun extractPrimaryAppFrame(throwable: Throwable): String {
        val deepest = extractDeepestCause(throwable)
        val appFrame = deepest.stackTrace.firstOrNull { el ->
            el.className.startsWith("com.anuj.obsidian")
        } ?: throwable.stackTrace.firstOrNull { el ->
            el.className.startsWith("com.anuj.obsidian")
        } ?: deepest.stackTrace.firstOrNull() ?: throwable.stackTrace.firstOrNull()

        return if (appFrame != null) {
            val simpleClass = appFrame.className.substringAfterLast('.')
            val linePart = if (appFrame.lineNumber >= 0) ":${appFrame.lineNumber}" else ""
            "$simpleClass.${appFrame.methodName}(${appFrame.fileName ?: "src"}$linePart)"
        } else {
            "Unknown frame"
        }
    }

    fun diagnoseExactReason(throwable: Throwable, contextTag: String = ""): String {
        val root = extractDeepestCause(throwable)
        val type = root.javaClass.simpleName
        val outerType = throwable.javaClass.simpleName
        val msg = "${throwable.message.orEmpty()} | ${root.message.orEmpty()} | $contextTag".lowercase(Locale.US)

        return when {
            root is OutOfMemoryError || throwable is OutOfMemoryError ->
                "Out of memory ($type). Large album artwork, FFT buffers, or long waveform decoding exceeded JVM heap."
            "egl" in msg || "gl_out_of_memory" in msg || "glthread" in msg || "opengl" in msg ->
                "OpenGL / EGL shader or context fault ($type). Switch Visualizer performance mode to Balanced/Potato or fallback GPU mode."
            root is UnsatisfiedLinkError ->
                "Native C++ library missing for this CPU ABI ($type: ${root.message}). Falling back to Kotlin GPU/software path."
            "audiosink" in msg || "audiotrack" in msg || "writeexception" in msg || "initializationexception" in msg ->
                "AudioTrack hardware sink failed to open or stalled ($type). Check USB DAC/Bluetooth sample rate or toggle AAudio Low-Latency."
            "mediacodec" in msg || "decoder" in msg ->
                "MediaCodec audio decoder error ($type). File may use an unsupported codec profile or corrupted container header."
            "unrecognizedinputformatexception" in msg || "parserexception" in msg || "malformed" in msg ->
                "Audio container/stream format cannot be parsed ($type). Verify file integrity or server stream URL."
            "sourceerror" in msg || "datasource" in msg || "403" in msg || "404" in msg || "401" in msg ->
                "Media source unavailable or HTTP error ($type). Remote link may have expired, auth failed, or NAS server rejected access."
            "securityexception" in msg || "permission denial" in msg || "eacces" in msg ->
                "Storage/URI permission denied ($type). Re-grant folder access or re-link the SAF directory in Settings."
            "enoent" in msg || "filenotfound" in msg || "no such file" in msg ->
                "Audio file missing or moved on storage ($type). Run Library Rescan in Settings to sync paths."
            "sqlite" in msg || "room" in msg || "cursor" in msg || "schema" in msg ->
                "SQLite/Room persistence fault ($type). Database integrity check or schema migration encountered a conflict."
            "unknownhost" in msg || "timeout" in msg || "ssl" in msg || "connectexception" in msg ->
                "Network connection failed or timed out ($type). Check Wi-Fi/NAS reachability or TLS configuration."
            "networkonmainthread" in msg ->
                "Network operation attempted on Main UI thread ($type). Should be dispatched to Dispatchers.IO."
            "concurrentmodification" in msg ->
                "Shared collection mutated concurrently while iterating ($type). Missing snapshot copy or lock."
            else ->
                "Root exception [$outerType -> $type]: ${root.message?.take(180)?.ifBlank { "No detail message" } ?: "No detail message"}"
        }
    }

    private fun buildRuntimeTelemetrySnapshot(threadName: String, includeNativeAndExtra: Boolean = true): String {
        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxHeapMb = rt.maxMemory() / (1024 * 1024)
        val uptimeSec = ((System.currentTimeMillis() - processStartMs) / 1000L).coerceAtLeast(0L)
        val nativeMb = if (includeNativeAndExtra) {
            runCatching { Debug.getNativeHeapAllocatedSize() / (1024 * 1024) }.getOrDefault(-1L)
        } else -1L
        val extra = if (includeNativeAndExtra) {
            runCatching { telemetryProvider?.invoke().orEmpty() }.getOrDefault("")
        } else ""
        return buildString {
            append("${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            append(" | Thread=$threadName")
            append(" | Uptime=${uptimeSec}s")
            append(" | Heap=${usedHeapMb}/${maxHeapMb}MB")
            if (nativeMb >= 0L) append(" | Native=${nativeMb}MB")
            if (extra.isNotBlank()) append(" | $extra")
        }
    }

    private fun collectHistoricalExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (exits.isEmpty()) return

            val prefs = context.getSharedPreferences(PREFS_EXIT_REASONS, Context.MODE_PRIVATE)
            val lastSeenTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            var newestTs = lastSeenTs

            exits.sortedBy { it.timestamp }.forEach { info ->
                if (info.timestamp <= lastSeenTs) return@forEach
                newestTs = maxOf(newestTs, info.timestamp)
                val reason = info.reason
                val isAbnormal = reason == android.app.ApplicationExitInfo.REASON_CRASH ||
                    reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    reason == android.app.ApplicationExitInfo.REASON_ANR ||
                    reason == android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE
                if (!isAbnormal) return@forEach

                val reasonLabel = when (reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH (SIGSEGV/SIGABRT)"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "UNCAUGHT_JAVA_CRASH"
                    android.app.ApplicationExitInfo.REASON_ANR -> "ANR (UI/Main Thread Freeze)"
                    android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "STARTUP_INIT_FAILURE"
                    else -> "EXIT_REASON_$reason"
                }
                val advice = when (reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ->
                        "Previous process terminated by native C++ / JNI signal (status=${info.status}). Often caused by projectM OpenGL shader driver crash or native audio decoder."
                    android.app.ApplicationExitInfo.REASON_ANR ->
                        "Android Watchdog killed the app because Main/Service thread blocked > 5s. Description: ${info.description ?: "none"}."
                    else ->
                        "Process exited abnormally in previous session (${info.description ?: "status=${info.status}"})."
                }
                val entry = CrashLogEntry(
                    id = nextId(),
                    timestamp = info.timestamp,
                    level = if (reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) "NATIVE_CRASH" else "PROCESS_EXIT",
                    tag = "ProcessExitInfo",
                    message = "$reasonLabel in ${info.processName}: ${info.description ?: "status=${info.status}"}",
                    stackTrace = null,
                    diagnosticAdvice = advice,
                    deviceState = "RSS=${info.rss / 1024}MB | PSS=${info.pss / 1024}MB | Importance=${info.importance}",
                    rootCause = "$reasonLabel (signal/status=${info.status})",
                    failingFrame = info.description ?: "Native/System Watchdog"
                )
                appendEntry(entry, syncPersist = true)
            }

            if (newestTs > lastSeenTs) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "collectHistoricalExitReasons notice: ${e.message}")
        }
    }

    fun logException(throwable: Throwable, context: String = "") {
        logExceptionInternal(throwable, context, syncPersist = false, threadName = Thread.currentThread().name)
    }

    private fun logExceptionInternal(
        throwable: Throwable,
        context: String = "",
        syncPersist: Boolean = false,
        threadName: String = Thread.currentThread().name
    ) {
        Log.e(TAG, "Handled exception [$context]: ${throwable.message}", throwable)
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val trace = sw.toString()
        val deepest = extractDeepestCause(throwable)
        val causalChain = formatCausalChain(throwable)
        val topAppFrame = extractPrimaryAppFrame(throwable)
        val exactReason = diagnoseExactReason(throwable, context)
        val entry = CrashLogEntry(
            id = nextId(),
            timestamp = System.currentTimeMillis(),
            level = if (context.startsWith("Uncaught")) "FATAL" else "ERROR",
            tag = context.ifBlank { "Exception" },
            message = "${throwable.javaClass.simpleName}: ${throwable.message ?: deepest.message ?: "No message"}",
            stackTrace = trace,
            diagnosticAdvice = exactReason,
            deviceState = buildRuntimeTelemetrySnapshot(threadName),
            rootCause = causalChain,
            failingFrame = topAppFrame
        )
        appendEntry(entry, syncPersist = syncPersist)
    }

    fun logPlaybackError(tag: String, message: String, throwable: Throwable? = null, diagnosticAdvice: String? = null) {
        Log.e(TAG, "PlaybackError [$tag]: $message", throwable)
        val trace = throwable?.let {
            val sw = StringWriter()
            it.printStackTrace(PrintWriter(sw))
            sw.toString()
        }
        val causalChain = throwable?.let { formatCausalChain(it) } ?: message
        val topFrame = throwable?.let { extractPrimaryAppFrame(it) } ?: tag
        val autoAdvice = diagnosticAdvice ?: throwable?.let { diagnoseExactReason(it, "$tag: $message") }
            ?: "Playback pipeline error occurred. Automatic stream recovery was triggered."

        val entry = CrashLogEntry(
            id = nextId(),
            timestamp = System.currentTimeMillis(),
            level = "PLAYBACK_ERROR",
            tag = tag,
            message = message,
            stackTrace = trace,
            diagnosticAdvice = autoAdvice,
            deviceState = buildRuntimeTelemetrySnapshot(Thread.currentThread().name),
            rootCause = causalChain,
            failingFrame = topFrame
        )
        appendEntry(entry)
    }

    fun logPlaybackError(throwable: Throwable) {
        logPlaybackError(
            tag = "ExoPlayer",
            message = "${throwable.javaClass.simpleName}: ${throwable.message ?: "Playback error"}",
            throwable = throwable
        )
    }

    fun logWarning(tag: String, message: String) {
        Log.w(TAG, "[$tag] $message")
        val entry = CrashLogEntry(
            id = nextId(),
            timestamp = System.currentTimeMillis(),
            level = "WARN",
            tag = tag,
            message = message,
            diagnosticAdvice = "Non-fatal runtime warning recorded by Auvelis watchdog.",
            deviceState = buildRuntimeTelemetrySnapshot(Thread.currentThread().name, includeNativeAndExtra = false),
            rootCause = message,
            failingFrame = tag
        )
        appendEntry(entry)
    }

    fun logMessage(message: String) {
        Log.d(TAG, message)
        val entry = CrashLogEntry(
            id = nextId(),
            timestamp = System.currentTimeMillis(),
            level = "INFO",
            tag = TAG,
            message = message
        )
        appendEntry(entry)
    }

    fun log(message: String) {
        logMessage(message)
    }

    private fun appendEntry(entry: CrashLogEntry, syncPersist: Boolean = false) {
        _logs.update { current ->
            (listOf(entry) + current).take(MAX_LOGS)
        }
        if (syncPersist) {
            recomputeRecurringGroups(_logs.value)
            persistEntryToRotatingFile(entry)
        } else {
            runCatching {
                ioExecutor.execute {
                    recomputeRecurringGroups(_logs.value)
                    persistEntryToRotatingFile(entry)
                }
            }
        }
    }

    private fun persistEntryToRotatingFile(entry: CrashLogEntry) {
        val dir = logDir ?: return
        synchronized(fileLock) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val activeFile = File(dir, "crash_log_current.jsonl")
                val lineObj = JSONObject().apply {
                    put("id", entry.id)
                    put("timestamp", entry.timestamp)
                    put("level", entry.level)
                    put("tag", entry.tag)
                    put("message", redactCrashLogText(entry.message))
                    if (entry.stackTrace != null) put("stackTrace", redactCrashLogText(entry.stackTrace.take(5000)))
                    if (entry.diagnosticAdvice != null) put("diagnosticAdvice", entry.diagnosticAdvice)
                    if (entry.deviceState != null) put("deviceState", entry.deviceState)
                    if (entry.rootCause != null) put("rootCause", redactCrashLogText(entry.rootCause))
                    if (entry.failingFrame != null) put("failingFrame", entry.failingFrame)
                }
                activeFile.appendText(lineObj.toString() + "\n", Charsets.UTF_8)

                if (activeFile.length() > MAX_LOG_FILE_BYTES) {
                    rotateLogFiles(dir)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed persisting crash log entry: ${e.message}")
            }
        }
    }

    private fun rotateLogFiles(dir: File) {
        for (i in MAX_ROTATED_FILES downTo 1) {
            val src = if (i == 1) File(dir, "crash_log_current.jsonl") else File(dir, "crash_log_${i - 1}.jsonl")
            val dst = File(dir, "crash_log_$i.jsonl")
            if (dst.exists() && i == MAX_ROTATED_FILES) {
                dst.delete()
            }
            if (src.exists()) {
                src.renameTo(dst)
            }
        }
    }

    private fun loadPersistedLogs(dir: File) {
        synchronized(fileLock) {
            try {
                val files = buildList {
                    val cur = File(dir, "crash_log_current.jsonl")
                    if (cur.exists()) add(cur)
                    for (i in 1..MAX_ROTATED_FILES) {
                        val f = File(dir, "crash_log_$i.jsonl")
                        if (f.exists()) add(f)
                    }
                }
                val loaded = mutableListOf<CrashLogEntry>()
                for (file in files) {
                    val lines = file.readLines(Charsets.UTF_8)
                    for (line in lines) {
                        if (line.isBlank()) continue
                        runCatching {
                            val obj = JSONObject(line)
                            loaded.add(
                                CrashLogEntry(
                                    id = obj.optLong("id", nextId()),
                                    timestamp = obj.optLong("timestamp", 0L),
                                    level = obj.optString("level", "ERROR"),
                                    tag = obj.optString("tag", "Obsidian"),
                                    message = obj.optString("message", ""),
                                    stackTrace = obj.optString("stackTrace", "").ifBlank { null },
                                    diagnosticAdvice = obj.optString("diagnosticAdvice", "").ifBlank { null },
                                    deviceState = obj.optString("deviceState", "").ifBlank { null },
                                    rootCause = obj.optString("rootCause", "").ifBlank { null },
                                    failingFrame = obj.optString("failingFrame", "").ifBlank { null }
                                )
                            )
                        }
                    }
                }
                if (loaded.isNotEmpty()) {
                    _logs.update { current ->
                        (current + loaded)
                            .distinctBy { it.id }
                            .sortedByDescending { it.timestamp }
                            .take(MAX_LOGS)
                    }
                    recomputeRecurringGroups(_logs.value)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed loading persisted logs: ${e.message}")
            }
        }
    }

    private fun recomputeRecurringGroups(entries: List<CrashLogEntry>) {
        val grouped = entries.groupBy { (it.failingFrame ?: it.tag) + "|" + it.message.take(40) }
        val groups = grouped.map { (sig, list) ->
            val first = list.first()
            val topFrame = first.failingFrame ?: first.stackTrace?.lineSequence()?.drop(1)?.firstOrNull()?.trim() ?: first.tag
            RecurringCrashGroup(
                signature = sig,
                exceptionType = first.message.substringBefore(":"),
                topStackFrame = topFrame,
                sampleMessage = first.message,
                count = list.size,
                lastTimestamp = first.timestamp
            )
        }.filter { it.count > 1 }
        _recurringGroups.value = groups
    }

    fun getLogs(): List<CrashLogEntry> = _logs.value

    fun getCrashLogs(): List<CrashLogEntry> = _logs.value

    fun getRecurringCrashGroups(): List<RecurringCrashGroup> = _recurringGroups.value

    fun clearLogs() {
        _logs.value = emptyList()
        _recurringGroups.value = emptyList()
        val dir = logDir ?: return
        synchronized(fileLock) {
            runCatching {
                dir.listFiles()?.forEach { file ->
                    if (file.name.startsWith("crash_log_") && file.name.endsWith(".jsonl")) {
                        file.delete()
                    }
                }
            }
        }
    }

    fun clearCrashLogs() = clearLogs()

    fun refreshLogs() {
        val dir = logDir ?: appContext?.let { File(it.filesDir, "logs") } ?: return
        runCatching {
            ioExecutor.execute {
                loadPersistedLogs(dir)
            }
        }
    }

    fun refreshCrashLogs() = refreshLogs()

    fun exportCrashReportFile(context: Context): File {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val outFile = File(dir, "auvelis_diagnostic_report.txt")
        outFile.writeText(generateFullDiagnosticReport(context), Charsets.UTF_8)
        return outFile
    }

    private val reportDateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun generateFullDiagnosticReport(context: Context): String {
        val sb = StringBuilder()
        val df = reportDateFormat.get() ?: SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        sb.append("=== AUVELIS DIAGNOSTIC CRASH REPORT ===\n")
        sb.append("Generated: ${df.format(Date())}\n")
        sb.append("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})\n")
        sb.append("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}\n")
        sb.append("Runtime Telemetry: ${buildRuntimeTelemetrySnapshot(Thread.currentThread().name)}\n")
        sb.append("Recorded Log Count: ${_logs.value.size}\n\n")

        if (_recurringGroups.value.isNotEmpty()) {
            sb.append("--- RECURRING CRASH SIGNATURES ---\n")
            _recurringGroups.value.forEach { group ->
                sb.append("• ${group.count}x ${group.exceptionType} @ ${group.topStackFrame}\n  ${group.sampleMessage}\n")
            }
            sb.append("\n")
        }

        _logs.value.take(40).forEach { entry ->
            sb.append("[${df.format(Date(entry.timestamp))}] [${entry.level}] [${entry.tag}]\n")
            sb.append("Summary: ${entry.message}\n")
            if (!entry.rootCause.isNullOrBlank()) {
                sb.append("Root Cause Chain: ${entry.rootCause}\n")
            }
            if (!entry.failingFrame.isNullOrBlank()) {
                sb.append("Failing Frame: ${entry.failingFrame}\n")
            }
            if (!entry.diagnosticAdvice.isNullOrBlank()) {
                sb.append("Exact Reason / Diagnosis: ${entry.diagnosticAdvice}\n")
            }
            if (!entry.deviceState.isNullOrBlank()) {
                sb.append("Telemetry: ${entry.deviceState}\n")
            }
            if (!entry.stackTrace.isNullOrBlank()) {
                sb.append("Stack Trace:\n").append(entry.stackTrace.take(2500)).append("\n")
            }
            sb.append("--------------------------------------------------\n")
        }
        return sb.toString()
    }
}
