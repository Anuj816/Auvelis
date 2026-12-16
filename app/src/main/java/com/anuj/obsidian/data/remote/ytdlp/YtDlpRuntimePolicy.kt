package com.anuj.obsidian.data.remote.ytdlp

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import com.anuj.obsidian.BuildConfig
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.NetworkReachabilityState
import java.io.File

/**
 * User-configurable network policy for background automatic `yt-dlp` updates.
 *
 * Defaults to [UNMETERED_ONLY], matching Android's `NetworkType.UNMETERED` and
 * `ConnectivityManager` meteredness contract accurately so users are protected from
 * unexpected mobile-data consumption without misrepresenting unmetered transports as Wi-Fi-only.
 */
enum class YtDlpAutoUpdatePolicy(
    val prefValue: String,
    val displayLabel: String
) {
    UNMETERED_ONLY("unmetered_only", "Unmetered Only"),
    ANY_NETWORK("any_network", "Any Network"),
    DISABLED("disabled", "Disabled");

    companion object {
        fun fromPrefValue(raw: String?): YtDlpAutoUpdatePolicy {
            if (raw.equals("wifi_only", ignoreCase = true)) {
                // Backwards compatibility with previously persisted preference value
                return UNMETERED_ONLY
            }
            return entries.firstOrNull { it.prefValue.equals(raw, ignoreCase = true) } ?: UNMETERED_ONLY
        }
    }
}

enum class AutoUpdateDenyReason {
    DISABLED,
    OFFLINE_MODE,
    LOW_RAM_DEVICE,
    POWER_SAVE_MODE,
    BATTERY_LOW,
    LOW_STORAGE,
    BACKGROUND_RESTRICTED,
    NO_NETWORK,
    UNVALIDATED_NETWORK,
    METERED_NETWORK,
    PLAYBACK_ACTIVE
}

sealed class AutoUpdateGateDecision {
    data object Allowed : AutoUpdateGateDecision()
    data class Denied(val reason: AutoUpdateDenyReason) : AutoUpdateGateDecision()
}

data class DeviceRuntimeProfile(
    val tier: DevicePerformanceTier,
    val isLowRamDevice: Boolean,
    val totalRamMb: Long,
    val memoryClassMb: Int,
    val isPowerSaveMode: Boolean,
    val isBackgroundRestricted: Boolean,
    val isBatteryLow: Boolean = false,
    val availableStorageBytes: Long = Long.MAX_VALUE
)

data class PersistedRuntimeMetadata(
    val ytDlpVersion: String,
    val ytDlpEjsVersion: String,
    val isOverrideActive: Boolean,
    val lastSuccessfulUpdateMs: Long,
    val source: String
)

/**
 * Single shared device-capability, network-policy, and runtime-metadata component for `yt-dlp`.
 *
 * Design guarantees:
 * - Used identically by startup-triggered updates (`ObsidianApplication`), periodic WorkManager
 *   updates (`YtDlpAutoUpdateWorker`), and `YtDlpUpdater` so neither path can bypass safeguards.
 * - Reuses [DevicePerformanceManager] and Android's [ActivityManager] / [PowerManager] /
 *   [ConnectivityManager] / [BatteryManager] / [StatFs] APIs without duplicating tier logic.
 * - Connectivity checks fail closed (never fall back to stale cached state to authorize an update)
 *   and require validated internet connectivity (`NET_CAPABILITY_VALIDATED`).
 * - Reads exact bundled versions from [BuildConfig.BUNDLED_YTDLP_VERSION] and
 *   [BuildConfig.BUNDLED_YTDLP_EJS_VERSION] or on-disk/persisted metadata WITHOUT starting Python.
 * - Enforces a 128 MiB minimum free-storage floor so wheels, staging, and rollback backup always
 *   fit safely without ever deleting the previous working runtime to make room.
 */
object YtDlpRuntimePolicy {
    internal const val PREFS_NAME = "obsidian_ytdlp_prefs"
    private const val KEY_AUTO_UPDATE_POLICY = "auto_update_policy"
    private const val KEY_PERSISTED_YTDLP_VERSION = "persisted_ytdlp_version"
    private const val KEY_PERSISTED_EJS_VERSION = "persisted_ejs_version"
    private const val KEY_PERSISTED_IS_OVERRIDE = "persisted_is_override_active"
    private const val KEY_PERSISTED_APP_VERSION_CODE = "persisted_app_version_code"
    private const val KEY_LAST_SUCCESSFUL_UPDATE_MS = "last_successful_update_ms"

    /**
     * Minimum free internal storage required before attempting an automatic runtime update:
     * accommodates existing runtime (~18 MiB) + downloaded wheels (~4 MiB) + staging (~18 MiB)
     * + `backup_prev` rollback copy (~18 MiB) + generous OS/app headroom without ever deleting
     * the previous working runtime to make space.
     */
    internal const val MIN_FREE_STORAGE_BYTES = 128L * 1024L * 1024L
    internal const val LOW_BATTERY_THRESHOLD_PERCENT = 15

    internal val BUNDLED_YTDLP_VERSION: String
        get() = BuildConfig.BUNDLED_YTDLP_VERSION
    internal val BUNDLED_EJS_VERSION: String
        get() = BuildConfig.BUNDLED_YTDLP_EJS_VERSION

    private val PYTHON_VERSION_REGEX = Regex("""__version__\s*=\s*(?:version\s*=\s*)?['"]([^'"]+)['"]""")

    fun getAutoUpdatePolicy(context: Context): YtDlpAutoUpdatePolicy {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_AUTO_UPDATE_POLICY, null)
        val policy = YtDlpAutoUpdatePolicy.fromPrefValue(raw)
        // Updates are silent and have no UI anymore, so a legacy DISABLED value would strand
        // users on an outdated extractor with no way to re-enable it.
        return if (policy == YtDlpAutoUpdatePolicy.DISABLED) YtDlpAutoUpdatePolicy.UNMETERED_ONLY else policy
    }

    fun setAutoUpdatePolicy(context: Context, policy: YtDlpAutoUpdatePolicy) {
        val appCtx = context.applicationContext ?: context
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_AUTO_UPDATE_POLICY, policy.prefValue)
            .apply()
        YtDlpAutoUpdateWorker.scheduleForPolicy(
            context = appCtx,
            policy = policy,
            replaceExisting = true
        )
    }

    fun getLastSuccessfulUpdateMs(context: Context): Long {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_SUCCESSFUL_UPDATE_MS, 0L)
    }

    fun persistRuntimeMetadata(
        context: Context,
        status: YtDlpEngineStatus,
        successfulUpdateTimestampMs: Long? = null
    ) {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (status.ytDlpVersion.isNotBlank()) {
                putString(KEY_PERSISTED_YTDLP_VERSION, status.ytDlpVersion)
            }
            if (status.ytDlpEjsVersion.isNotBlank()) {
                putString(KEY_PERSISTED_EJS_VERSION, status.ytDlpEjsVersion)
            }
            putBoolean(KEY_PERSISTED_IS_OVERRIDE, status.isOverrideActive)
            putInt(KEY_PERSISTED_APP_VERSION_CODE, BuildConfig.VERSION_CODE)
            if (successfulUpdateTimestampMs != null && successfulUpdateTimestampMs > 0L) {
                putLong(KEY_LAST_SUCCESSFUL_UPDATE_MS, successfulUpdateTimestampMs)
            }
        }.apply()
    }

    /**
     * Parses `__version__ = '...'` or `__version__ = version = '...'` directly from a pure-Python
     * version file on disk without launching CPython / Chaquopy.
     */
    internal fun parsePythonVersionFile(file: File): String? {
        if (!file.isFile || file.length() <= 0L || file.length() > 64L * 1024L) return null
        return runCatching {
            val content = file.readText(Charsets.UTF_8)
            PYTHON_VERSION_REGEX.find(content)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Resolves the currently installed `yt-dlp` & `yt-dlp-ejs` versions strictly without
     * initializing Chaquopy / Python:
     * 1. Already-initialized in-memory [YtDlpEngineStatus] (zero cost).
     * 2. On-disk active override `yt_dlp/version.py` & `yt_dlp_ejs/_version.py` (pure Kotlin file read).
     * 3. Persisted SharedPreferences metadata recorded during a prior run on this APK version.
     * 4. Exact reproducible bundled versions exposed via [BuildConfig.BUNDLED_YTDLP_VERSION] and
     *    [BuildConfig.BUNDLED_YTDLP_EJS_VERSION].
     */
    fun readInstalledVersionMetadataWithoutPython(
        context: Context,
        activeOverrideDir: File = File(File(context.applicationContext.filesDir, "ytdlp_runtime"), "active"),
        inMemoryStatus: YtDlpEngineStatus? = null
    ): PersistedRuntimeMetadata {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastUpdatedMs = prefs.getLong(KEY_LAST_SUCCESSFUL_UPDATE_MS, 0L)

        // 1. In-memory initialized status (if Python is already running)
        if (inMemoryStatus != null && inMemoryStatus.isInitialized && inMemoryStatus.isAvailable && inMemoryStatus.ytDlpVersion.isNotBlank()) {
            return PersistedRuntimeMetadata(
                ytDlpVersion = inMemoryStatus.ytDlpVersion,
                ytDlpEjsVersion = inMemoryStatus.ytDlpEjsVersion.ifBlank { BUNDLED_EJS_VERSION },
                isOverrideActive = inMemoryStatus.isOverrideActive,
                lastSuccessfulUpdateMs = lastUpdatedMs,
                source = "in_memory"
            )
        }

        // 2. Active override directory on disk (pure-Kotlin parse, zero Python startup)
        val diskYtVersion = parsePythonVersionFile(File(activeOverrideDir, "yt_dlp/version.py"))
        val diskEjsVersion = parsePythonVersionFile(File(activeOverrideDir, "yt_dlp_ejs/_version.py"))
        if (diskYtVersion != null) {
            val persistedEjs = prefs.getString(KEY_PERSISTED_EJS_VERSION, null).orEmpty()
            return PersistedRuntimeMetadata(
                ytDlpVersion = diskYtVersion,
                ytDlpEjsVersion = diskEjsVersion ?: persistedEjs.ifBlank { BUNDLED_EJS_VERSION },
                isOverrideActive = true,
                lastSuccessfulUpdateMs = lastUpdatedMs,
                source = "override_disk"
            )
        }

        // 3. Persisted SharedPreferences metadata (valid for current APK versionCode)
        val savedVersionCode = prefs.getInt(KEY_PERSISTED_APP_VERSION_CODE, -1)
        val savedYt = prefs.getString(KEY_PERSISTED_YTDLP_VERSION, null).orEmpty()
        val savedEjs = prefs.getString(KEY_PERSISTED_EJS_VERSION, null).orEmpty()
        val savedOverride = prefs.getBoolean(KEY_PERSISTED_IS_OVERRIDE, false)
        if (savedYt.isNotBlank() && savedVersionCode == BuildConfig.VERSION_CODE && !savedOverride) {
            return PersistedRuntimeMetadata(
                ytDlpVersion = savedYt,
                ytDlpEjsVersion = savedEjs.ifBlank { BUNDLED_EJS_VERSION },
                isOverrideActive = false,
                lastSuccessfulUpdateMs = lastUpdatedMs,
                source = "persisted_prefs"
            )
        }

        // 4. Exact build-pinned bundled versions (no false "older than bundled" assumptions)
        return PersistedRuntimeMetadata(
            ytDlpVersion = BUNDLED_YTDLP_VERSION,
            ytDlpEjsVersion = BUNDLED_EJS_VERSION,
            isOverrideActive = false,
            lastSuccessfulUpdateMs = lastUpdatedMs,
            source = "bundled_build_config"
        )
    }

    /**
     * Evaluates whether a sticky `ACTION_BATTERY_CHANGED` intent indicates unsafe or unknown
     * battery state for automatic background updates.
     *
     * Strictly FAILS CLOSED:
     * - Missing intent -> `true` (unknown battery status must not authorize automatic updates).
     * - Missing `EXTRA_LEVEL`, `EXTRA_SCALE`, or `EXTRA_PLUGGED` (`!hasExtra(...)`) -> `true`.
     * - Malformed or invalid `EXTRA_LEVEL` / `EXTRA_SCALE` (`level < 0`, `scale <= 0`, `level > scale`) -> `true`.
     * - Malformed or invalid `EXTRA_PLUGGED` (`plugged < 0`) -> `true`.
     * - Valid reading while plugged into AC/USB/Wireless/Dock (`plugged > 0`) -> `false`.
     * - Valid reading on battery (`plugged == 0`) -> `pct <= LOW_BATTERY_THRESHOLD_PERCENT`.
     */
    internal fun evaluateBatteryLowFromIntent(batteryIntent: Intent?): Boolean {
        if (batteryIntent == null) return true
        if (!batteryIntent.hasExtra(BatteryManager.EXTRA_LEVEL) ||
            !batteryIntent.hasExtra(BatteryManager.EXTRA_SCALE) ||
            !batteryIntent.hasExtra(BatteryManager.EXTRA_PLUGGED)
        ) {
            return true
        }
        val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        if (level < 0 || scale <= 0 || level > scale || plugged < 0) return true
        if (plugged > 0) return false
        val pct = (level.toLong() * 100L) / scale.toLong()
        if (pct !in 0L..100L) return true
        return pct <= LOW_BATTERY_THRESHOLD_PERCENT.toLong()
    }

    internal fun evaluateBatteryLow(context: Context): Boolean {
        return runCatching {
            val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            evaluateBatteryLowFromIntent(batteryIntent)
        }.getOrDefault(true)
    }

    internal fun evaluateAvailableStorageBytes(context: Context): Long {
        return runCatching {
            val filesAvail = StatFs(context.filesDir.absolutePath).availableBytes
            val cacheAvail = StatFs(context.cacheDir.absolutePath).availableBytes
            minOf(filesAvail, cacheAvail)
        }.getOrDefault(0L)
    }

    /**
     * Evaluates device memory/power/battery/storage/background restrictions using the shared
     * [DevicePerformanceManager] and Android system services.
     *
     * All safety checks fail closed when Android system services or readings are unavailable.
     */
    fun evaluateDeviceProfile(context: Context): DeviceRuntimeProfile {
        val appCtx = context.applicationContext ?: context
        val am = runCatching { appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
        val pm = runCatching { appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val cm = runCatching { appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()

        val tier = DevicePerformanceManager.getDeviceTier(appCtx)
        val totalRamMb = DevicePerformanceManager.getTotalRamMb(appCtx)
        val isLowRam = runCatching { am?.isLowRamDevice ?: true }.getOrDefault(true)
        val memoryClassMb = runCatching { am?.memoryClass ?: 128 }.getOrDefault(128)
        val isPowerSave = runCatching { pm?.isPowerSaveMode ?: true }.getOrDefault(true)
        val isBatteryLow = evaluateBatteryLow(appCtx)
        val availableStorageBytes = evaluateAvailableStorageBytes(appCtx)
        val isAppBgRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { am?.isBackgroundRestricted ?: true }.getOrDefault(true)
        } else {
            false
        }
        val isDataSaverEnabled = runCatching {
            cm == null || cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(true)

        return DeviceRuntimeProfile(
            tier = tier,
            isLowRamDevice = isLowRam,
            totalRamMb = totalRamMb,
            memoryClassMb = memoryClassMb,
            isPowerSaveMode = isPowerSave,
            isBackgroundRestricted = isAppBgRestricted || isDataSaverEnabled,
            isBatteryLow = isBatteryLow,
            availableStorageBytes = availableStorageBytes
        )
    }

    /**
     * Single shared rule governing whether background / startup Python initialization should be
     * skipped to protect memory and battery. Does NOT disable manual `yt-dlp` extraction.
     */
    fun shouldSkipBackgroundPythonInit(profile: DeviceRuntimeProfile): Boolean {
        return profile.isLowRamDevice ||
            profile.tier == DevicePerformanceTier.POTATO ||
            profile.isPowerSaveMode ||
            profile.isBatteryLow ||
            profile.isBackgroundRestricted
    }

    fun shouldEagerlyWarmPythonOnStartup(profile: DeviceRuntimeProfile): Boolean {
        return !shouldSkipBackgroundPythonInit(profile)
    }

    private fun failClosedNetworkState(): NetworkReachabilityState = NetworkReachabilityState(
        isConnected = false,
        isValidated = false,
        isMetered = true,
        transportType = "NONE",
        lastUpdatedEpochMs = System.currentTimeMillis()
    )

    /**
     * Evaluates LIVE network connectivity, validation, and meteredness directly via Android's
     * [ConnectivityManager]. Strictly FAILS CLOSED on missing services, null capabilities, or
     * exceptions — never falls back to stale cached connectivity state to authorize an update.
     */
    fun evaluateLiveConnectivity(context: Context): NetworkReachabilityState {
        val appCtx = context.applicationContext ?: context
        val cm = runCatching { appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()
            ?: return failClosedNetworkState()

        return runCatching {
            val activeNet = cm.activeNetwork ?: return@runCatching failClosedNetworkState()
            val caps = cm.getNetworkCapabilities(activeNet) ?: return@runCatching failClosedNetworkState()
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isNotRestricted = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val notMeteredCap = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val isMetered = !notMeteredCap || cm.isActiveNetworkMetered
            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "OTHER"
            }
            val connected = hasInternet && isNotRestricted
            NetworkReachabilityState(
                isConnected = connected,
                isValidated = connected && isValidated,
                isMetered = isMetered,
                transportType = if (connected) transport else "NONE",
                lastUpdatedEpochMs = System.currentTimeMillis()
            )
        }.getOrElse { failClosedNetworkState() }
    }

    /**
     * Pure deterministic gate deciding whether an automatic background `yt-dlp` update may run.
     * Shared identically by startup-triggered updates and WorkManager periodic updates.
     */
    fun evaluateAutomaticUpdateGate(
        policy: YtDlpAutoUpdatePolicy,
        profile: DeviceRuntimeProfile,
        networkState: NetworkReachabilityState,
        isOfflineMode: Boolean,
        isPlaybackActive: Boolean
    ): AutoUpdateGateDecision {
        if (policy == YtDlpAutoUpdatePolicy.DISABLED) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.DISABLED)
        }
        if (isOfflineMode) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.OFFLINE_MODE)
        }
        if (profile.isPowerSaveMode) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.POWER_SAVE_MODE)
        }
        if (profile.isBatteryLow) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW)
        }
        if (profile.isBackgroundRestricted) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BACKGROUND_RESTRICTED)
        }
        if (profile.isLowRamDevice || profile.tier == DevicePerformanceTier.POTATO) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.LOW_RAM_DEVICE)
        }
        if (profile.availableStorageBytes < MIN_FREE_STORAGE_BYTES) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.LOW_STORAGE)
        }
        if (isPlaybackActive) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.PLAYBACK_ACTIVE)
        }
        if (!networkState.isConnected || networkState.transportType == "NONE") {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.NO_NETWORK)
        }
        if (!networkState.isValidated) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.UNVALIDATED_NETWORK)
        }
        if (policy == YtDlpAutoUpdatePolicy.UNMETERED_ONLY && networkState.isMetered) {
            return AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.METERED_NETWORK)
        }
        return AutoUpdateGateDecision.Allowed
    }

    fun evaluateAutomaticUpdateGate(context: Context): AutoUpdateGateDecision {
        val appCtx = context.applicationContext ?: context
        val policy = getAutoUpdatePolicy(appCtx)
        val profile = evaluateDeviceProfile(appCtx)
        val networkState = evaluateLiveConnectivity(appCtx)
        val isOfflineMode = runCatching {
            ObsidianApplication.getRepositoryOrNull()?.settings?.value?.offlineMode == true
        }.getOrDefault(false)
        val isPlaybackActive = runCatching {
            ObsidianApplication.getPlayerManagerOrNull()?.isPlaying() == true
        }.getOrDefault(false)

        return evaluateAutomaticUpdateGate(
            policy = policy,
            profile = profile,
            networkState = networkState,
            isOfflineMode = isOfflineMode,
            isPlaybackActive = isPlaybackActive
        )
    }
}
