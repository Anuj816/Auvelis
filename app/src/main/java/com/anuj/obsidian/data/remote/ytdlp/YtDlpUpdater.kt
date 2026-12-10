package com.anuj.obsidian.data.remote.ytdlp

import android.content.Context
import android.util.Log
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Transactional pure-Python `yt-dlp` & `yt-dlp-ejs` in-app updater backed by official PyPI metadata.
 *
 * Security, Google Play integrity, and rollback safeguards:
 * - Only downloads `py3-none-any.whl` from official HTTPS `pypi.org` / `files.pythonhosted.org`.
 * - Verifies exact SHA-256 checksum reported by PyPI before unpacking.
 * - Rejects zip-slip traversal (`..`) and strictly allowlists pure-Python / metadata files;
 *   rejects native/JVM binaries (`.so`, `.dex`, `.jar`, `.apk`, `.dll`, `.exe`, `.sh`, ELF magic).
 * - Acquires exclusive runtime access on `ChaquopyYtDlpEngine` before swapping `active` so active
 *   extractions/downloads are never interrupted or corrupted.
 * - Preserves previous working runtime in `backup_prev` until the newly installed runtime reloads
 *   and passes its health check; restores `backup_prev` automatically under `NonCancellable` if
 *   swap, initialization, or health check fails, or if the app process terminates mid-update.
 */
object YtDlpUpdater {
    private const val TAG = "YtDlpUpdater"
    private const val YTDLP_PYPI_URL = "https://pypi.org/pypi/yt-dlp/json"
    private const val EJS_PYPI_URL = "https://pypi.org/pypi/yt-dlp-ejs/json"
    private const val PREFS_NAME = "obsidian_ytdlp_prefs"
    private const val KEY_LAST_CHECKED_MS = "last_checked_ms"
    private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"
    private const val KEY_LAST_AUTO_FAILURE_VERSION = "last_auto_failure_version"
    private const val KEY_LAST_AUTO_FAILURE_MS = "last_auto_failure_ms"
    internal const val AUTO_UPDATE_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    internal const val AUTO_UPDATE_FAILURE_BACKOFF_MS = 6L * 60L * 60L * 1000L
    internal const val AUTO_UPDATE_TRANSIENT_BACKOFF_MS = 60L * 60L * 1000L
    private const val RUNTIME_ROOT_DIR = "ytdlp_runtime"
    private const val ACTIVE_DIR_NAME = "active"
    private const val BACKUP_DIR_NAME = "backup_prev"
    private const val TX_MARKER_FILE = "update_tx_state.txt"
    private const val STAGING_PREFIX = "staging_"
    private const val LEGACY_BACKUP_PREFIX = "backup_"

    private val updateMutex = Mutex()
    private val _updateState = MutableStateFlow<YtDlpUpdateState>(YtDlpUpdateState.Idle)
    val updateState: StateFlow<YtDlpUpdateState> = _updateState.asStateFlow()

    private val httpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val ALLOWED_PACKAGE_ROOTS = setOf("yt_dlp/", "yt_dlp_ejs/")
    private val ALLOWED_SUFFIXES = setOf(".py", ".pyi", ".js", ".json", ".txt", ".md")
    private val BLOCKED_BINARY_SUFFIXES = setOf(
        ".so", ".dex", ".jar", ".apk", ".aab", ".dll", ".exe", ".dylib", ".sh", ".bat", ".bin", ".pyd"
    )
    private val NON_DIGITS_REGEX = Regex("[^0-9]+")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    data class PyPiWheelAsset(
        val packageName: String,
        val version: String,
        val wheelUrl: String,
        val sha256: String,
        val sizeBytes: Long
    )

    internal data class TransactionOutcome(
        val committed: Boolean,
        val rolledBackToBackup: Boolean,
        val rolledBackToBundled: Boolean,
        val finalStatus: YtDlpEngineStatus,
        val diagnosticMessage: String = ""
    )

    sealed class SilentAutoUpdateResult {
        data class UpToDate(val currentVersion: String) : SilentAutoUpdateResult()
        data class Updated(val previousVersion: String, val newVersion: String) : SilentAutoUpdateResult()
        data object SkippedThrottled : SilentAutoUpdateResult()
        data object SkippedBusy : SilentAutoUpdateResult()
        data class SkippedPolicy(val reason: AutoUpdateDenyReason) : SilentAutoUpdateResult()
        data class SkippedBackoff(val version: String) : SilentAutoUpdateResult()
        data class Failed(val reason: String, val isRetryable: Boolean = false) : SilentAutoUpdateResult()
    }

    fun getLastCheckedMs(context: Context): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECKED_MS, 0L)
    }

    private fun saveLastCheckedMs(context: Context, timestampMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_CHECKED_MS, timestampMs)
            .apply()
    }

    internal fun getLastAutoCheckMs(context: Context): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_CHECK_MS, 0L)
    }

    internal fun saveLastAutoCheckMs(context: Context, timestampMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_AUTO_CHECK_MS, timestampMs)
            .apply()
    }

    private fun recordAutoUpdateFailure(context: Context, version: String, timestampMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_AUTO_FAILURE_VERSION, version)
            .putLong(KEY_LAST_AUTO_FAILURE_MS, timestampMs)
            .apply()
    }

    private fun clearAutoUpdateFailure(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LAST_AUTO_FAILURE_VERSION)
            .remove(KEY_LAST_AUTO_FAILURE_MS)
            .apply()
    }

    internal fun isInAutoUpdateFailureBackoff(
        context: Context,
        candidateVersion: String,
        nowMs: Long
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val failedVersion = prefs.getString(KEY_LAST_AUTO_FAILURE_VERSION, null).orEmpty()
        val failedAtMs = prefs.getLong(KEY_LAST_AUTO_FAILURE_MS, 0L)
        if (failedAtMs <= 0L) return false
        val elapsed = (nowMs - failedAtMs).coerceAtLeast(0L)
        return if (failedVersion.isNotBlank() && failedVersion == candidateVersion) {
            elapsed < AUTO_UPDATE_FAILURE_BACKOFF_MS
        } else if (failedVersion.isBlank()) {
            elapsed < AUTO_UPDATE_TRANSIENT_BACKOFF_MS
        } else {
            false
        }
    }

    internal fun isValidExtractedRuntimeDir(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val initPy = File(dir, "yt_dlp/__init__.py")
        val versionPy = File(dir, "yt_dlp/version.py")
        val ydlPy = File(dir, "yt_dlp/YoutubeDL.py")
        // Require non-empty core package entry point (and version/YoutubeDL if full wheel)
        return initPy.isFile && initPy.length() > 0L &&
            (!versionPy.exists() || versionPy.length() > 0L) &&
            (!ydlPy.exists() || ydlPy.length() > 0L)
    }

    internal fun isCompleteStagedWheelDir(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        return File(dir, "yt_dlp/__init__.py").let { it.isFile && it.length() > 0L } &&
            File(dir, "yt_dlp/version.py").let { it.isFile && it.length() > 0L } &&
            File(dir, "yt_dlp/YoutubeDL.py").let { it.isFile && it.length() > 0L }
    }

    private fun moveDirectoryAtomicallyOrCopy(source: File, target: File): Boolean {
        if (!source.exists() || !source.isDirectory) return false
        target.parentFile?.mkdirs()
        if (target.exists()) {
            target.deleteRecursively()
        }
        if (source.renameTo(target)) {
            return true
        }
        return runCatching {
            source.copyRecursively(target, overwrite = true)
            source.deleteRecursively()
            target.isDirectory
        }.onFailure { err ->
            Log.e(TAG, "Directory move/copy failed (${source.name} -> ${target.name}): ${err.message}")
            runCatching { target.deleteRecursively() }
        }.getOrDefault(false)
    }

    /**
     * Recovers from an interrupted runtime update (e.g., process kill or crash mid-swap):
     * - If a transaction marker (`SWAPPING` / `ROLLING_BACK`) is present or `active` is missing/broken
     *   while a valid `backup_prev` exists, restores `backup_prev` -> `active`.
     * - Cleans up stale incomplete `staging_*` directories and obsolete markers safely.
     * - Never modifies or corrupts the APK-bundled Python runtime.
     */
    fun recoverInterruptedUpdateIfNeeded(context: Context): Boolean {
        val runtimeRoot = File(context.applicationContext.filesDir, RUNTIME_ROOT_DIR)
        return recoverInterruptedUpdateInRoot(runtimeRoot)
    }

    internal fun recoverInterruptedUpdateInRoot(
        runtimeRoot: File,
        preserveStagingDir: File? = null
    ): Boolean {
        if (!runtimeRoot.exists() || !runtimeRoot.isDirectory) return false
        val activeDir = File(runtimeRoot, ACTIVE_DIR_NAME)
        val backupDir = File(runtimeRoot, BACKUP_DIR_NAME)
        val txMarker = File(runtimeRoot, TX_MARKER_FILE)
        val txState = runCatching { if (txMarker.isFile) txMarker.readText().trim() else "" }.getOrDefault("")
        var recoveredFromBackup = false

        val activeValid = isValidExtractedRuntimeDir(activeDir)
        val backupValid = isValidExtractedRuntimeDir(backupDir)

        if (txState == "SWAPPING" || txState == "ROLLING_BACK" || (!activeValid && backupValid)) {
            if (backupValid) {
                Log.w(TAG, "Recovering interrupted yt-dlp update (txState='$txState', activeValid=$activeValid): restoring backup_prev")
                runCatching { if (activeDir.exists()) activeDir.deleteRecursively() }
                if (moveDirectoryAtomicallyOrCopy(backupDir, activeDir)) {
                    recoveredFromBackup = true
                } else {
                    Log.e(TAG, "Failed to restore backup_prev during crash recovery; falling back to bundled runtime")
                    runCatching { activeDir.deleteRecursively() }
                }
            } else if (!activeValid && activeDir.exists()) {
                Log.w(TAG, "Removing corrupt incomplete active yt-dlp runtime directory; falling back to bundled runtime")
                runCatching { activeDir.deleteRecursively() }
            }
        } else if (activeValid && backupDir.exists()) {
            // Crash happened after successful commit before deleting backup_prev
            runCatching { backupDir.deleteRecursively() }
        }

        runCatching { if (txMarker.exists()) txMarker.delete() }

        val preservedPath = preserveStagingDir?.let {
            runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
        }
        // Clean up any abandoned staging_* or legacy backup_* directories
        runtimeRoot.listFiles()?.forEach { child ->
            if (child.isDirectory &&
                (child.name.startsWith(STAGING_PREFIX) ||
                    (child.name.startsWith(LEGACY_BACKUP_PREFIX) && child.name != BACKUP_DIR_NAME))
            ) {
                val childPath = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                if (preservedPath == null || childPath != preservedPath) {
                    runCatching { child.deleteRecursively() }
                }
            }
        }
        return recoveredFromBackup
    }

    suspend fun checkForUpdates(context: Context): YtDlpUpdateState = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val appCtx = context.applicationContext ?: context
            val engine = ChaquopyYtDlpEngine.getInstance(appCtx)
            runManualCheckForUpdatesPipeline(
                context = appCtx,
                readInstalledMetadataWithoutPython = {
                    YtDlpRuntimePolicy.readInstalledVersionMetadataWithoutPython(
                        context = appCtx,
                        activeOverrideDir = engine.activeOverrideDirectory(),
                        inMemoryStatus = engine.status.value.takeIf { engine.isInitializedInMemory() }
                    )
                },
                fetchLatestAsset = { fetchLatestPyPiWheel(YTDLP_PYPI_URL, "yt-dlp") }
            )
        }
    }

    internal suspend fun runManualCheckForUpdatesPipeline(
        context: Context,
        readInstalledMetadataWithoutPython: suspend () -> PersistedRuntimeMetadata,
        fetchLatestAsset: suspend () -> PyPiWheelAsset?
    ): YtDlpUpdateState {
        _updateState.value = YtDlpUpdateState.Checking
        return try {
            val appCtx = context.applicationContext ?: context
            // Separate version checking from Python initialization: read persisted/on-disk metadata
            // instead of starting Chaquopy just to compare against PyPI.
            // Manual checks are intentionally NOT gated by background automatic-update restrictions.
            val installedMeta = readInstalledMetadataWithoutPython()
            val currentVersion = installedMeta.ytDlpVersion.ifBlank { "unknown" }

            val latestAsset = fetchLatestAsset()
            saveLastCheckedMs(appCtx, System.currentTimeMillis())

            val state = if (latestAsset == null) {
                YtDlpUpdateState.Error("Unable to locate official pure-Python wheel on PyPI.")
            } else if (compareVersions(latestAsset.version, currentVersion) > 0) {
                YtDlpUpdateState.UpdateAvailable(
                    currentVersion = currentVersion,
                    latestVersion = latestAsset.version,
                    wheelSizeBytes = latestAsset.sizeBytes
                )
            } else {
                YtDlpUpdateState.UpToDate(currentVersion)
            }
            _updateState.value = state
            state
        } catch (ce: CancellationException) {
            _updateState.value = YtDlpUpdateState.Idle
            throw ce
        } catch (t: Throwable) {
            val err = YtDlpUpdateState.Error(t.message ?: "Failed to check PyPI for yt-dlp updates.")
            _updateState.value = err
            err
        }
    }

    suspend fun installLatestUpdate(context: Context): YtDlpUpdateState = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val appCtx = context.applicationContext ?: context
            val engine = ChaquopyYtDlpEngine.getInstance(appCtx)
            val runtimeRoot = engine.runtimeRootDirectory().apply { mkdirs() }
            val stagingDir = File(runtimeRoot, "${STAGING_PREFIX}${System.currentTimeMillis()}")
            val wheelTempDir = File(appCtx.cacheDir, "ytdlp_wheel_tmp_${System.currentTimeMillis()}").apply { mkdirs() }

            try {
                _updateState.value = YtDlpUpdateState.Checking
                val ytAsset = fetchLatestPyPiWheel(YTDLP_PYPI_URL, "yt-dlp")
                    ?: return@withLock YtDlpUpdateState.Error("No compatible pure-Python yt-dlp wheel found.").also {
                        _updateState.value = it
                    }
                val ejsAsset = fetchOptionalEjsAssetCancellable()

                val ytWheelFile = File(wheelTempDir, "yt_dlp-${ytAsset.version}.whl")
                _updateState.value = YtDlpUpdateState.Downloading(ytAsset.version, 0.05f)
                downloadAndVerifyWheel(ytAsset, ytWheelFile, checkPolicy = null) { frac ->
                    _updateState.value = YtDlpUpdateState.Downloading(
                        ytAsset.version,
                        (0.05f + frac * 0.70f).coerceIn(0f, 0.85f)
                    )
                }

                currentCoroutineContext().ensureActive()
                stagingDir.mkdirs()
                extractValidatedPurePythonWheel(ytWheelFile, stagingDir)

                if (ejsAsset != null) {
                    currentCoroutineContext().ensureActive()
                    val ejsWheelFile = File(wheelTempDir, "yt_dlp_ejs-${ejsAsset.version}.whl")
                    installOptionalEjsIntoStaging(
                        downloadEjs = { downloadAndVerifyWheel(ejsAsset, ejsWheelFile, checkPolicy = null) {} },
                        extractEjs = { extractValidatedPurePythonWheel(ejsWheelFile, stagingDir) },
                        logTag = "Optional yt-dlp-ejs update skipped"
                    )
                }

                currentCoroutineContext().ensureActive()
                if (!isCompleteStagedWheelDir(stagingDir)) {
                    throw IllegalStateException("Extracted yt-dlp wheel is incomplete (missing core package files)")
                }

                _updateState.value = YtDlpUpdateState.Downloading(ytAsset.version, 0.92f)
                currentCoroutineContext().ensureActive()

                val txOutcome = engine.withExclusiveRuntimeUpdate { reloadLocked ->
                    applyStagedRuntimeTransaction(
                        runtimeRoot = runtimeRoot,
                        stagingDir = stagingDir,
                        expectedVersion = ytAsset.version,
                        reloadAndHealthCheck = { reloadLocked() }
                    )
                }

                val nowMs = System.currentTimeMillis()
                saveLastCheckedMs(appCtx, nowMs)

                val finalState = if (txOutcome.committed) {
                    YtDlpRuntimePolicy.persistRuntimeMetadata(
                        context = appCtx,
                        status = txOutcome.finalStatus,
                        successfulUpdateTimestampMs = nowMs
                    )
                    clearAutoUpdateFailure(appCtx)
                    val finalVersion = txOutcome.finalStatus.ytDlpVersion.ifBlank { ytAsset.version }
                    YtDlpUpdateState.Updated(finalVersion)
                } else {
                    YtDlpUpdateState.Error(
                        txOutcome.diagnosticMessage.ifBlank {
                            "Updated yt-dlp failed validation; restored previous working runtime."
                        }
                    )
                }
                _updateState.value = finalState
                finalState
            } catch (ce: CancellationException) {
                _updateState.value = YtDlpUpdateState.Idle
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "installLatestUpdate failed: ${t.message}")
                val isDiskFull = generateSequence(t) { it.cause }.any { cause ->
                    val msg = cause.message.orEmpty()
                    msg.contains("ENOSPC", ignoreCase = true) ||
                        msg.contains("No space left", ignoreCase = true) ||
                        msg.contains("EDQUOT", ignoreCase = true)
                }
                val message = if (isDiskFull) {
                    "Storage full (ENOSPC) — free up space and retry updating yt-dlp."
                } else {
                    t.message ?: "Failed to update yt-dlp."
                }
                val err = YtDlpUpdateState.Error(message)
                _updateState.value = err
                err
            } finally {
                runCatching { stagingDir.deleteRecursively() }
                runCatching { wheelTempDir.deleteRecursively() }
            }
        }
    }

    /**
     * Checks PyPI in the background and silently installs a newer pure-Python `yt-dlp` / `yt-dlp-ejs`
     * runtime if allowed by [YtDlpRuntimePolicy].
     *
     * Low-RAM, network, and non-intrusive guarantees:
     * - Evaluates [YtDlpRuntimePolicy.evaluateAutomaticUpdateGate] BEFORE touching Chaquopy or network:
     *   low-RAM devices, metered networks (under default Unmetered Only policy), battery saver,
     *   unknown/low battery, low storage, background restrictions, offline mode, and active playback
     *   are all respected.
     * - Separates version checking (pure Kotlin metadata/disk read), wheel downloading/staging (pure JVM),
     *   and transactional installation (exclusive runtime lock + Python health check + rollback) so Python
     *   is NEVER initialized merely to check whether an update exists.
     * - Never emits `Checking`, `Downloading`, `UpdateAvailable`, or `Error` to [updateState] and never
     *   shows notifications, toasts, or dialogs.
     */
    suspend fun checkAndInstallSilentlyIfAvailable(
        context: Context,
        minCheckIntervalMs: Long = AUTO_UPDATE_CHECK_INTERVAL_MS,
        forceCheck: Boolean = false
    ): SilentAutoUpdateResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val gateDecision = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(appCtx)
        if (gateDecision is AutoUpdateGateDecision.Denied) {
            return@withContext SilentAutoUpdateResult.SkippedPolicy(gateDecision.reason)
        }
        if (!updateMutex.tryLock()) {
            return@withContext SilentAutoUpdateResult.SkippedBusy
        }
        try {
            val engine = ChaquopyYtDlpEngine.getInstance(appCtx)
            runSilentAutoUpdatePipeline(
                context = appCtx,
                minCheckIntervalMs = minCheckIntervalMs,
                forceCheck = forceCheck,
                nowProvider = { System.currentTimeMillis() },
                evaluateGate = { YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(appCtx) },
                readInstalledMetadataWithoutPython = {
                    YtDlpRuntimePolicy.readInstalledVersionMetadataWithoutPython(
                        context = appCtx,
                        activeOverrideDir = engine.activeOverrideDirectory(),
                        inMemoryStatus = engine.status.value.takeIf { engine.isInitializedInMemory() }
                    )
                },
                fetchYtDlpAsset = { fetchLatestPyPiWheel(YTDLP_PYPI_URL, "yt-dlp") },
                fetchEjsAsset = { fetchOptionalEjsAssetCancellable() },
                downloadAndStageWithoutPython = { ytAsset, ejsAsset ->
                    downloadAndStageVerifiedWheelsWithoutPython(
                        appCtx = appCtx,
                        runtimeRoot = engine.runtimeRootDirectory(),
                        ytAsset = ytAsset,
                        ejsAsset = ejsAsset,
                        evaluateGate = { YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(appCtx) }
                    )
                },
                installStagedRuntime = { stagingDir, expectedVersion ->
                    installStagedRuntimeWithRollback(
                        appCtx = appCtx,
                        engine = engine,
                        stagingDir = stagingDir,
                        expectedVersion = expectedVersion
                    )
                }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Silent yt-dlp auto-update skipped due to error: ${t.message}")
            SilentAutoUpdateResult.Failed(
                reason = t.message ?: "Silent auto-update error",
                isRetryable = isTransientNetworkError(t)
            )
        } finally {
            updateMutex.unlock()
        }
    }

    internal suspend fun runSilentAutoUpdatePipeline(
        context: Context,
        minCheckIntervalMs: Long = AUTO_UPDATE_CHECK_INTERVAL_MS,
        forceCheck: Boolean = false,
        nowProvider: () -> Long = { System.currentTimeMillis() },
        evaluateGate: () -> AutoUpdateGateDecision = { AutoUpdateGateDecision.Allowed },
        readInstalledMetadataWithoutPython: suspend () -> PersistedRuntimeMetadata,
        fetchYtDlpAsset: suspend () -> PyPiWheelAsset?,
        fetchEjsAsset: suspend () -> PyPiWheelAsset?,
        downloadAndStageWithoutPython: suspend (PyPiWheelAsset, PyPiWheelAsset?) -> File,
        installStagedRuntime: suspend (File, String) -> TransactionOutcome
    ): SilentAutoUpdateResult {
        val preGate = evaluateGate()
        if (preGate is AutoUpdateGateDecision.Denied) {
            return SilentAutoUpdateResult.SkippedPolicy(preGate.reason)
        }

        val nowMs = nowProvider()
        if (!forceCheck) {
            val lastAutoCheckMs = getLastAutoCheckMs(context)
            if (lastAutoCheckMs > 0L && (nowMs - lastAutoCheckMs) in 0L until minCheckIntervalMs) {
                return SilentAutoUpdateResult.SkippedThrottled
            }
            if (isInAutoUpdateFailureBackoff(context, candidateVersion = "", nowMs = nowMs)) {
                return SilentAutoUpdateResult.SkippedBackoff("")
            }
        }

        // Stage 1: Version check strictly WITHOUT initializing Python
        val installedMeta = readInstalledMetadataWithoutPython()
        val currentYtVersion = installedMeta.ytDlpVersion.ifBlank { "0" }
        val currentEjsVersion = installedMeta.ytDlpEjsVersion.ifBlank { "0" }

        val ytAsset = try {
            fetchYtDlpAsset()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            recordAutoUpdateFailure(context, "", nowProvider())
            Log.d(TAG, "Silent PyPI check failed: ${t.message}")
            return SilentAutoUpdateResult.Failed(
                reason = t.message ?: "PyPI check failed",
                isRetryable = isTransientNetworkError(t)
            )
        }

        val checkedAtMs = nowProvider()
        saveLastAutoCheckMs(context, checkedAtMs)
        saveLastCheckedMs(context, checkedAtMs)

        if (ytAsset == null) {
            return SilentAutoUpdateResult.Failed("No compatible pure-Python yt-dlp wheel found", isRetryable = false)
        }

        val ejsAsset = fetchEjsAsset()
        val ytHasUpdate = compareVersions(ytAsset.version, currentYtVersion) > 0
        val ejsHasUpdate = ejsAsset != null &&
            currentEjsVersion != "0" &&
            compareVersions(ejsAsset.version, currentEjsVersion) > 0

        if (!ytHasUpdate && !ejsHasUpdate) {
            clearAutoUpdateFailure(context)
            return SilentAutoUpdateResult.UpToDate(currentYtVersion)
        }

        val targetSignature = if (ejsHasUpdate) {
            "${ytAsset.version}+ejs-${ejsAsset.version}"
        } else {
            ytAsset.version
        }
        if (!forceCheck && isInAutoUpdateFailureBackoff(context, targetSignature, checkedAtMs)) {
            return SilentAutoUpdateResult.SkippedBackoff(targetSignature)
        }

        // Re-check policy right before downloading (e.g., network switched to metered or playback started)
        val preDownloadGate = evaluateGate()
        if (preDownloadGate is AutoUpdateGateDecision.Denied) {
            return SilentAutoUpdateResult.SkippedPolicy(preDownloadGate.reason)
        }

        // Stage 2: Download & pure-Python wheel staging strictly WITHOUT initializing Python
        val stagingDir = try {
            currentCoroutineContext().ensureActive()
            downloadAndStageWithoutPython(ytAsset, ejsAsset)
        } catch (ce: CancellationException) {
            throw ce
        } catch (denied: PolicyDeniedDuringDownloadException) {
            Log.d(TAG, "Silent yt-dlp download aborted due to policy change: ${denied.reason}")
            return SilentAutoUpdateResult.SkippedPolicy(denied.reason)
        } catch (t: Throwable) {
            recordAutoUpdateFailure(context, targetSignature, nowProvider())
            Log.w(TAG, "Silent yt-dlp download/staging failed: ${t.message}")
            return SilentAutoUpdateResult.Failed(
                reason = t.message ?: "Silent download failed",
                isRetryable = isTransientNetworkError(t)
            )
        }

        try {
            currentCoroutineContext().ensureActive()
            // Re-check policy right before acquiring exclusive runtime lock so active playback /
            // network transitions are never violated
            val preInstallGate = evaluateGate()
            if (preInstallGate is AutoUpdateGateDecision.Denied) {
                return SilentAutoUpdateResult.SkippedPolicy(preInstallGate.reason)
            }

            // Stage 3: Transactional installation + health check + automatic rollback
            val txOutcome = try {
                installStagedRuntime(stagingDir, ytAsset.version)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                recordAutoUpdateFailure(context, targetSignature, nowProvider())
                Log.w(TAG, "Silent yt-dlp auto-update install failed: ${t.message}")
                return SilentAutoUpdateResult.Failed(t.message ?: "Silent install failed", isRetryable = false)
            }

            return if (txOutcome.committed) {
                val committedAtMs = nowProvider()
                clearAutoUpdateFailure(context)
                YtDlpRuntimePolicy.persistRuntimeMetadata(
                    context = context,
                    status = txOutcome.finalStatus,
                    successfulUpdateTimestampMs = committedAtMs
                )
                val finalVersion = txOutcome.finalStatus.ytDlpVersion.ifBlank { ytAsset.version }
                // Quietly clear any stale manual UpdateAvailable banner if it has now been superseded,
                // without ever emitting Checking / Downloading / Error states.
                val currentUiState = _updateState.value
                if (currentUiState is YtDlpUpdateState.UpdateAvailable &&
                    compareVersions(finalVersion, currentUiState.latestVersion) >= 0
                ) {
                    _updateState.value = YtDlpUpdateState.Idle
                }
                Log.i(TAG, "Silently auto-updated yt-dlp in background: $currentYtVersion -> $finalVersion")
                SilentAutoUpdateResult.Updated(previousVersion = currentYtVersion, newVersion = finalVersion)
            } else {
                recordAutoUpdateFailure(context, targetSignature, nowProvider())
                Log.w(TAG, "Silent yt-dlp auto-update rolled back: ${txOutcome.diagnosticMessage}")
                SilentAutoUpdateResult.Failed(
                    reason = txOutcome.diagnosticMessage.ifBlank { "Health check rollback" },
                    isRetryable = false
                )
            }
        } finally {
            runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
        }
    }

    internal class PolicyDeniedDuringDownloadException(val reason: AutoUpdateDenyReason) : Exception(reason.name)

    private suspend fun fetchOptionalEjsAssetCancellable(): PyPiWheelAsset? {
        return try {
            currentCoroutineContext().ensureActive()
            fetchLatestPyPiWheel(EJS_PYPI_URL, "yt-dlp-ejs")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Optional yt-dlp-ejs metadata fetch skipped: ${t.message}")
            null
        }
    }

    /**
     * Executes the optional `yt-dlp-ejs` wheel download & extraction while strictly propagating
     * [CancellationException] and [PolicyDeniedDuringDownloadException], yet safely swallowing
     * ordinary network/extraction failures so core `yt-dlp` updates remain resilient.
     */
    internal suspend fun installOptionalEjsIntoStaging(
        downloadEjs: suspend () -> Unit,
        extractEjs: () -> Unit,
        logTag: String
    ) {
        try {
            currentCoroutineContext().ensureActive()
            downloadEjs()
            currentCoroutineContext().ensureActive()
            extractEjs()
        } catch (ce: CancellationException) {
            throw ce
        } catch (denied: PolicyDeniedDuringDownloadException) {
            throw denied
        } catch (t: Throwable) {
            Log.w(TAG, "$logTag: ${t.message}")
        }
    }

    private fun isTransientNetworkError(t: Throwable): Boolean {
        return generateSequence(t) { it.cause }.any { cause ->
            cause is java.net.SocketTimeoutException ||
                cause is java.net.UnknownHostException ||
                cause is java.net.ConnectException ||
                cause is java.io.InterruptedIOException
        }
    }

    internal suspend fun stageWheelsWithCancellationSafety(
        runtimeRoot: File,
        wheelTempDir: File,
        stagingPrefix: String,
        ytAsset: PyPiWheelAsset,
        ejsAsset: PyPiWheelAsset?,
        downloadYt: suspend (File) -> Unit,
        extractYt: (File, File) -> Unit,
        downloadEjs: suspend (File) -> Unit,
        extractEjs: (File, File) -> Unit
    ): File {
        runtimeRoot.mkdirs()
        wheelTempDir.mkdirs()
        val stagingDir = File(runtimeRoot, "${stagingPrefix}${System.currentTimeMillis()}_${System.nanoTime() % 10_000L}")
        try {
            currentCoroutineContext().ensureActive()
            val ytWheelFile = File(wheelTempDir, "yt_dlp-${ytAsset.version}.whl")
            downloadYt(ytWheelFile)

            currentCoroutineContext().ensureActive()
            stagingDir.mkdirs()
            extractYt(ytWheelFile, stagingDir)

            if (ejsAsset != null) {
                currentCoroutineContext().ensureActive()
                val ejsWheelFile = File(wheelTempDir, "yt_dlp_ejs-${ejsAsset.version}.whl")
                installOptionalEjsIntoStaging(
                    downloadEjs = { downloadEjs(ejsWheelFile) },
                    extractEjs = { extractEjs(ejsWheelFile, stagingDir) },
                    logTag = "Silent optional yt-dlp-ejs update skipped"
                )
            }

            currentCoroutineContext().ensureActive()
            if (!isCompleteStagedWheelDir(stagingDir)) {
                throw IllegalStateException("Extracted yt-dlp wheel is incomplete")
            }
            return stagingDir
        } catch (t: Throwable) {
            runCatching { stagingDir.deleteRecursively() }
            throw t
        } finally {
            runCatching { wheelTempDir.deleteRecursively() }
        }
    }

    private suspend fun downloadAndStageVerifiedWheelsWithoutPython(
        appCtx: Context,
        runtimeRoot: File,
        ytAsset: PyPiWheelAsset,
        ejsAsset: PyPiWheelAsset?,
        evaluateGate: () -> AutoUpdateGateDecision
    ): File {
        val policyCheck: () -> Unit = {
            val decision = evaluateGate()
            if (decision is AutoUpdateGateDecision.Denied) {
                throw PolicyDeniedDuringDownloadException(decision.reason)
            }
        }
        val wheelTempDir = File(appCtx.cacheDir, "ytdlp_auto_wheel_tmp_${System.currentTimeMillis()}")
        return stageWheelsWithCancellationSafety(
            runtimeRoot = runtimeRoot,
            wheelTempDir = wheelTempDir,
            stagingPrefix = "${STAGING_PREFIX}auto_",
            ytAsset = ytAsset,
            ejsAsset = ejsAsset,
            downloadYt = { dest -> downloadAndVerifyWheel(ytAsset, dest, checkPolicy = policyCheck) {} },
            extractYt = { wheel, stage -> extractValidatedPurePythonWheel(wheel, stage) },
            downloadEjs = { dest ->
                val asset = ejsAsset ?: return@stageWheelsWithCancellationSafety
                downloadAndVerifyWheel(asset, dest, checkPolicy = policyCheck) {}
            },
            extractEjs = { wheel, stage -> extractValidatedPurePythonWheel(wheel, stage) }
        )
    }

    private suspend fun installStagedRuntimeWithRollback(
        appCtx: Context,
        engine: ChaquopyYtDlpEngine,
        stagingDir: File,
        expectedVersion: String
    ): TransactionOutcome {
        val runtimeRoot = engine.runtimeRootDirectory().apply { mkdirs() }
        return engine.withExclusiveRuntimeUpdate { reloadLocked ->
            applyStagedRuntimeTransaction(
                runtimeRoot = runtimeRoot,
                stagingDir = stagingDir,
                expectedVersion = expectedVersion,
                reloadAndHealthCheck = { reloadLocked() }
            )
        }
    }

    /**
     * Core transactional swap + health-check + rollback algorithm.
     * MUST be invoked under exclusive runtime access (`engine.withExclusiveRuntimeUpdate`).
     *
     * Invariants:
     * 1. Existing working `active` directory is preserved in `backup_prev` BEFORE installing `stagingDir`.
     * 2. `backup_prev` is deleted ONLY AFTER `reloadAndHealthCheck()` succeeds AND reports a healthy active override.
     * 3. Any validation failure, exception, or cancellation triggers a `NonCancellable` rollback that restores
     *    `backup_prev` -> `active` (or cleanly falls back to bundled runtime if no prior override existed)
     *    and reloads the previous working runtime.
     */
    internal suspend fun applyStagedRuntimeTransaction(
        runtimeRoot: File,
        stagingDir: File,
        expectedVersion: String,
        requireOverrideActive: Boolean = true,
        reloadAndHealthCheck: suspend () -> YtDlpEngineStatus
    ): TransactionOutcome {
        runtimeRoot.mkdirs()
        recoverInterruptedUpdateInRoot(runtimeRoot, preserveStagingDir = stagingDir)

        val activeDir = File(runtimeRoot, ACTIVE_DIR_NAME)
        val backupDir = File(runtimeRoot, BACKUP_DIR_NAME)
        val txMarker = File(runtimeRoot, TX_MARKER_FILE)

        if (!isValidExtractedRuntimeDir(stagingDir)) {
            return TransactionOutcome(
                committed = false,
                rolledBackToBackup = false,
                rolledBackToBundled = false,
                finalStatus = YtDlpEngineStatus(isInitialized = true, isAvailable = false),
                diagnosticMessage = "Staged runtime failed integrity validation before swap."
            )
        }

        val hadPreviousOverride = isValidExtractedRuntimeDir(activeDir)
        var swappedIntoActive = false

        suspend fun rollbackToPrevious(reason: String): TransactionOutcome = withContext(NonCancellable) {
            Log.w(TAG, "Rolling back yt-dlp runtime update ($expectedVersion): $reason")
            runCatching { txMarker.writeText("ROLLING_BACK") }
            runCatching { if (activeDir.exists()) activeDir.deleteRecursively() }

            var restoredBackup = false
            if (hadPreviousOverride && isValidExtractedRuntimeDir(backupDir)) {
                restoredBackup = moveDirectoryAtomicallyOrCopy(backupDir, activeDir)
                if (!restoredBackup) {
                    Log.e(TAG, "Backup restoration failed; falling back to APK-bundled yt-dlp runtime")
                    runCatching { activeDir.deleteRecursively() }
                }
            }
            val restoredStatus = runCatching { reloadAndHealthCheck() }.getOrElse { reloadErr ->
                Log.e(TAG, "Reload after rollback threw: ${reloadErr.message}")
                YtDlpEngineStatus(
                    isInitialized = true,
                    isAvailable = false,
                    healthCheckPassed = false,
                    lastError = reloadErr.message
                )
            }
            runCatching { if (txMarker.exists()) txMarker.delete() }
            val fallbackLabel = if (restoredBackup) {
                "restored previous runtime (${restoredStatus.ytDlpVersion.ifBlank { "override" }})"
            } else {
                "restored bundled runtime (${restoredStatus.ytDlpVersion.ifBlank { "bundled" }})"
            }
            TransactionOutcome(
                committed = false,
                rolledBackToBackup = restoredBackup,
                rolledBackToBundled = !restoredBackup,
                finalStatus = restoredStatus,
                diagnosticMessage = "$reason; $fallbackLabel."
            )
        }

        try {
            currentCoroutineContext().ensureActive()
            txMarker.writeText("SWAPPING")
            if (backupDir.exists()) {
                backupDir.deleteRecursively()
            }
            if (hadPreviousOverride) {
                if (!moveDirectoryAtomicallyOrCopy(activeDir, backupDir)) {
                    runCatching { txMarker.delete() }
                    throw IllegalStateException("Failed to preserve existing working runtime in backup_prev")
                }
            } else if (activeDir.exists()) {
                activeDir.deleteRecursively()
            }

            if (!moveDirectoryAtomicallyOrCopy(stagingDir, activeDir)) {
                return rollbackToPrevious("Failed to move staged yt-dlp runtime into active directory")
            }
            swappedIntoActive = true

            // Keep backup_prev intact until reload + health check BOTH succeed!
            val reloaded = reloadAndHealthCheck()
            val overrideVerified = !requireOverrideActive || reloaded.isOverrideActive
            val healthy = reloaded.isAvailable && reloaded.healthCheckPassed && overrideVerified

            if (healthy) {
                // Commit point reached: delete marker & backup ONLY after validation succeeded
                runCatching { txMarker.delete() }
                runCatching { if (backupDir.exists()) backupDir.deleteRecursively() }
                Log.i(TAG, "Transactional yt-dlp update committed successfully: version=${reloaded.ytDlpVersion}")
                return TransactionOutcome(
                    committed = true,
                    rolledBackToBackup = false,
                    rolledBackToBundled = false,
                    finalStatus = reloaded
                )
            } else {
                val failureReason = reloaded.lastError?.takeIf { it.isNotBlank() }
                    ?: if (!overrideVerified) "Updated runtime was not loaded from active override directory"
                    else "Updated yt-dlp failed runtime health check"
                return rollbackToPrevious(failureReason)
            }
        } catch (ce: CancellationException) {
            if (swappedIntoActive || (hadPreviousOverride && !activeDir.exists())) {
                rollbackToPrevious("Update cancelled during activation")
            } else {
                runCatching { txMarker.delete() }
            }
            throw ce
        } catch (t: Throwable) {
            if (swappedIntoActive || (hadPreviousOverride && !activeDir.exists())) {
                return rollbackToPrevious(t.message ?: "Runtime reload threw ${t::class.java.simpleName}")
            }
            runCatching { txMarker.delete() }
            throw t
        }
    }

    suspend fun resetToBundled(context: Context): YtDlpEngineStatus = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val appCtx = context.applicationContext ?: context
            val engine = ChaquopyYtDlpEngine.getInstance(appCtx)
            val status = engine.withExclusiveRuntimeUpdate { reloadLocked ->
                val runtimeRoot = engine.runtimeRootDirectory()
                runCatching { File(runtimeRoot, TX_MARKER_FILE).delete() }
                runCatching { File(runtimeRoot, BACKUP_DIR_NAME).deleteRecursively() }
                runCatching { engine.activeOverrideDirectory().deleteRecursively() }
                reloadLocked()
            }
            if (status.isAvailable && status.healthCheckPassed) {
                YtDlpRuntimePolicy.persistRuntimeMetadata(appCtx, status)
            }
            _updateState.value = YtDlpUpdateState.Idle
            status
        }
    }

    internal fun compareVersions(candidate: String, current: String): Int {
        val a = candidate.trim().split(NON_DIGITS_REGEX).filter { it.isNotEmpty() }.mapNotNull { it.toLongOrNull() }
        val b = current.trim().split(NON_DIGITS_REGEX).filter { it.isNotEmpty() }.mapNotNull { it.toLongOrNull() }
        if (a.isEmpty() && b.isEmpty()) return 0
        if (a.isNotEmpty() && b.isEmpty()) return 1
        if (a.isEmpty()) return -1
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0L }
            val bv = b.getOrElse(i) { 0L }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    internal fun parsePyPiWheelJson(jsonText: String, packageName: String): PyPiWheelAsset? {
        val root = JSONObject(jsonText)
        val info = root.optJSONObject("info") ?: return null
        val version = info.optString("version", "").trim()
        if (version.isBlank()) return null
        val urls = root.optJSONArray("urls") ?: return null
        for (i in 0 until urls.length()) {
            val entry = urls.optJSONObject(i) ?: continue
            val packagetype = entry.optString("packagetype", "")
            val filename = entry.optString("filename", "")
            val wheelUrl = entry.optString("url", "")
            if (packagetype == "bdist_wheel" &&
                filename.endsWith("py3-none-any.whl", ignoreCase = true) &&
                wheelUrl.startsWith("https://")
            ) {
                val digests = entry.optJSONObject("digests")
                val sha256 = digests?.optString("sha256", "").orEmpty().lowercase()
                if (sha256.length == 64) {
                    return PyPiWheelAsset(
                        packageName = packageName,
                        version = version,
                        wheelUrl = wheelUrl,
                        sha256 = sha256,
                        sizeBytes = entry.optLong("size", 0L)
                    )
                }
            }
        }
        return null
    }

    private suspend fun fetchLatestPyPiWheel(pypiUrl: String, packageName: String): PyPiWheelAsset? {
        currentCoroutineContext().ensureActive()
        val req = Request.Builder()
            .url(pypiUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "Auvelis/2.6.1 (Android)")
            .build()
        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        return try {
            call.execute().use { resp ->
                currentCoroutineContext().ensureActive()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("PyPI HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                parsePyPiWheelJson(body, packageName)
            }
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            throw t
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun downloadAndVerifyWheel(
        asset: PyPiWheelAsset,
        destFile: File,
        checkPolicy: (() -> Unit)? = null,
        onProgress: (Float) -> Unit
    ) {
        currentCoroutineContext().ensureActive()
        checkPolicy?.invoke()
        val req = Request.Builder()
            .url(asset.wheelUrl)
            .header("User-Agent", "Auvelis/2.6.1 (Android)")
            .build()
        val digest = MessageDigest.getInstance("SHA-256")
        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        try {
            call.execute().use { resp ->
                currentCoroutineContext().ensureActive()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Wheel download failed (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw IllegalStateException("Empty wheel response")
                val total = body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes
                var downloaded = 0L
                var bytesSincePolicyCheck = 0L
                destFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var lastProgressEmitNs = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            bytesSincePolicyCheck += n
                            if (checkPolicy != null && bytesSincePolicyCheck >= 256L * 1024L) {
                                bytesSincePolicyCheck = 0L
                                checkPolicy.invoke()
                            }
                            if (total > 0L) {
                                val nowNs = System.nanoTime()
                                if (nowNs - lastProgressEmitNs >= 60_000_000L || downloaded >= total) {
                                    lastProgressEmitNs = nowNs
                                    onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            currentCoroutineContext().ensureActive()
            throw t
        } finally {
            cancelHandle.dispose()
        }

        val actualSha = bytesToHex(digest.digest())
        if (!actualSha.equals(asset.sha256, ignoreCase = true)) {
            destFile.delete()
            throw SecurityException("SHA-256 verification failed for ${asset.packageName} ${asset.version}")
        }
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    internal fun isAllowedWheelEntryPath(entryName: String): Boolean {
        val normalized = entryName.replace('\\', '/').trimStart('/')
        if (normalized.isBlank() || normalized.contains("..") || normalized.endsWith("/")) {
            return false
        }
        val lower = normalized.lowercase()
        if (BLOCKED_BINARY_SUFFIXES.any { lower.endsWith(it) }) {
            return false
        }
        if (ALLOWED_PACKAGE_ROOTS.none { lower.startsWith(it) }) {
            return false
        }
        if (lower.endsWith("license") || lower.endsWith("notice") || lower.endsWith("py.typed")) {
            return true
        }
        return ALLOWED_SUFFIXES.any { lower.endsWith(it) }
    }

    internal fun verifyFileSha256(file: File, expectedSha256: String): Boolean {
        if (!file.isFile || expectedSha256.length != 64) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return bytesToHex(digest.digest()).equals(expectedSha256, ignoreCase = true)
    }

    private fun readFullyUpTo(input: java.io.InputStream, dest: ByteArray): Int {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n <= 0) break
            offset += n
        }
        return offset
    }

    internal fun extractValidatedPurePythonWheel(wheelFile: File, targetDir: File) {
        if (!wheelFile.isFile || wheelFile.length() < 22L) {
            throw IllegalStateException("Wheel archive is missing or truncated: ${wheelFile.name}")
        }
        val canonicalTarget = targetDir.canonicalFile
        val headerCheck = ByteArray(4)
        val buf = ByteArray(32 * 1024)
        val maxEntries = 6_000
        val maxUncompressedBytes = 150L * 1024L * 1024L
        var totalEntries = 0
        var extractedEntries = 0
        var totalExtractedBytes = 0L

        ZipInputStream(BufferedInputStream(FileInputStream(wheelFile), 64 * 1024)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                totalEntries++
                if (totalEntries > maxEntries) {
                    throw SecurityException("Wheel archive exceeded maximum entry limit ($maxEntries)")
                }
                val name = entry.name
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val lower = name.lowercase()
                if (BLOCKED_BINARY_SUFFIXES.any { lower.endsWith(it) }) {
                    throw SecurityException("Blocked disallowed binary entry in wheel: $name")
                }
                if (!isAllowedWheelEntryPath(name)) {
                    zis.closeEntry()
                    continue
                }
                val outFile = File(canonicalTarget, name).canonicalFile
                if (!outFile.path.startsWith(canonicalTarget.path + File.separator)) {
                    throw SecurityException("Zip path traversal blocked: $name")
                }
                outFile.parentFile?.mkdirs()
                val firstRead = readFullyUpTo(zis, headerCheck)
                val isElf = firstRead >= 4 &&
                    headerCheck[0] == 0x7F.toByte() &&
                    headerCheck[1] == 'E'.code.toByte() &&
                    headerCheck[2] == 'L'.code.toByte() &&
                    headerCheck[3] == 'F'.code.toByte()
                val isDex = firstRead >= 4 &&
                    headerCheck[0] == 'd'.code.toByte() &&
                    headerCheck[1] == 'e'.code.toByte() &&
                    headerCheck[2] == 'x'.code.toByte() &&
                    headerCheck[3] == 0x0A.toByte()
                if (isElf || isDex) {
                    throw SecurityException("Blocked native/executable binary payload in wheel entry: $name")
                }
                BufferedOutputStream(FileOutputStream(outFile), 32 * 1024).use { fos ->
                    if (firstRead > 0) {
                        fos.write(headerCheck, 0, firstRead)
                        totalExtractedBytes += firstRead
                    }
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        totalExtractedBytes += n
                        if (totalExtractedBytes > maxUncompressedBytes) {
                            throw SecurityException("Wheel archive exceeded maximum uncompressed size limit")
                        }
                        fos.write(buf, 0, n)
                    }
                }
                extractedEntries++
                zis.closeEntry()
            }
        }
        if (totalEntries == 0 || extractedEntries == 0) {
            throw IllegalStateException("Wheel archive is corrupt or contains no valid Python package entries")
        }
    }
}
