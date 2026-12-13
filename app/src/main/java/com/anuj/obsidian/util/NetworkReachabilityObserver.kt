package com.anuj.obsidian.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class NetworkReachabilityState(
    val isConnected: Boolean = false,
    val isValidated: Boolean = false,
    val isMetered: Boolean = false,
    val transportType: String = "NONE",
    val dnsServers: List<String> = emptyList(),
    val interfaceName: String = "",
    val networkHandle: Long = 0L,
    val lastUpdatedEpochMs: Long = System.currentTimeMillis()
) {
    /**
     * True when the device has an active network interface capable of internet routing.
     */
    val hasActiveInternet: Boolean
        get() = isConnected && (isValidated || transportType != "NONE")

    /**
     * Compares all meaningful network state fields, ignoring [lastUpdatedEpochMs], so repeated
     * RSSI / bandwidth-only [ConnectivityManager.NetworkCallback.onCapabilitiesChanged] callbacks
     * never emit spurious state updates.
     */
    fun hasSameConnectivityProfile(other: NetworkReachabilityState): Boolean {
        return isConnected == other.isConnected &&
            isValidated == other.isValidated &&
            isMetered == other.isMetered &&
            transportType == other.transportType &&
            dnsServers == other.dnsServers &&
            interfaceName == other.interfaceName &&
            networkHandle == other.networkHandle
    }

    fun toDiagnosticSummary(): String {
        val dnsStr = if (dnsServers.isEmpty()) "none" else dnsServers.joinToString(",")
        return "connected=$isConnected, validated=$isValidated, transport=$transportType, metered=$isMetered, iface=${interfaceName.ifBlank { "n/a" }}, dns=[$dnsStr]"
    }
}

/**
 * Centralized single source of truth for network reachability powered by
 * [ConnectivityManager.NetworkCallback].
 *
 * Features:
 * - Semantic deduplication: ignores RSSI / link-bandwidth fluctuations where connectivity profile
 *   is unchanged, eliminating StateFlow churn on active Wi-Fi/cellular connections.
 * - Debounced transition stream ([debouncedReachabilityState]): coalesces rapid Wi-Fi <-> cellular
 *   handoffs (e.g. onLost -> onAvailable -> onCapabilitiesChanged bursts) before triggering online
 *   discovery or sync workloads.
 * - Lock-free, IPC-throttled [isNetworkAvailable] fast path so main-thread or high-frequency callers
 *   never stall on synchronous ConnectivityManager Binder calls.
 */
object NetworkReachabilityObserver {
    private const val TAG = "ObsidianNetwork"
    private const val DEFAULT_DEBOUNCE_MS = 450L
    private const val FALLBACK_IPC_THROTTLE_MS = 2_500L

    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _reachabilityState = MutableStateFlow(NetworkReachabilityState())
    val reachabilityState: StateFlow<NetworkReachabilityState> = _reachabilityState.asStateFlow()

    private val _debouncedReachabilityState = MutableStateFlow(NetworkReachabilityState())
    val debouncedReachabilityState: StateFlow<NetworkReachabilityState> = _debouncedReachabilityState.asStateFlow()

    private val isRegistered = AtomicBoolean(false)
    private val lastFallbackIpcElapsedMs = AtomicLong(0L)
    private val debounceLock = Any()
    private var pendingDebounceJob: Job? = null

    @Volatile
    internal var debounceDelayMs: Long = DEFAULT_DEBOUNCE_MS

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    val isNetworkAvailable: Boolean
        get() {
            val current = _reachabilityState.value
            if (current.hasActiveInternet) return true
            // Once the system NetworkCallback is registered, avoid synchronous Binder IPC on every
            // offline check unless enough cooldown has passed as a safety refresh.
            val ctx = appContext ?: return false
            val nowElapsed = SystemClock.elapsedRealtime()
            val lastCheck = lastFallbackIpcElapsedMs.get()
            if (isRegistered.get() && (nowElapsed - lastCheck) < FALLBACK_IPC_THROTTLE_MS) {
                return false
            }
            if (!lastFallbackIpcElapsedMs.compareAndSet(lastCheck, nowElapsed)) {
                return _reachabilityState.value.hasActiveInternet
            }
            return refreshCurrentState(ctx).hasActiveInternet
        }

    fun init(context: Context) {
        val cleanContext = context.applicationContext ?: context
        appContext = cleanContext
        val initialState = refreshCurrentState(cleanContext)
        _debouncedReachabilityState.value = initialState

        if (!isRegistered.compareAndSet(false, true)) {
            return
        }

        val cm = cleanContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            Log.w(TAG, "ConnectivityManager unavailable on this device")
            return
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val updated = evaluateNetworkState(cm, network)
                updateState(updated, "onAvailable")
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val linkProps = runCatching { cm.getLinkProperties(network) }.getOrNull()
                val updated = buildStateFromCapabilities(network, networkCapabilities, linkProps)
                updateState(updated, "onCapabilitiesChanged")
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties
            ) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                val updated = buildStateFromCapabilities(network, caps, linkProperties)
                updateState(updated, "onLinkPropertiesChanged")
            }

            override fun onLost(network: Network) {
                val fallbackActive = runCatching { cm.activeNetwork }.getOrNull()
                val updated = if (fallbackActive != null && fallbackActive != network) {
                    evaluateNetworkState(cm, fallbackActive)
                } else {
                    NetworkReachabilityState(
                        isConnected = false,
                        isValidated = false,
                        transportType = "NONE",
                        lastUpdatedEpochMs = System.currentTimeMillis()
                    )
                }
                updateState(updated, "onLost")
            }

            override fun onUnavailable() {
                val updated = NetworkReachabilityState(
                    isConnected = false,
                    isValidated = false,
                    transportType = "NONE",
                    lastUpdatedEpochMs = System.currentTimeMillis()
                )
                updateState(updated, "onUnavailable")
            }
        }

        try {
            cm.registerDefaultNetworkCallback(callback)
            activeCallback = callback
            Log.i(TAG, "Registered ConnectivityManager.NetworkCallback (${_reachabilityState.value.toDiagnosticSummary()})")
        } catch (e: Exception) {
            isRegistered.set(false)
            Log.w(TAG, "Failed to register NetworkCallback: ${e.message}")
            ObsidianCrashLogger.logWarning(TAG, "Failed to register NetworkCallback: ${e.message}")
        }
    }

    fun refreshCurrentState(context: Context? = appContext): NetworkReachabilityState {
        val ctx = context ?: return _reachabilityState.value
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return _reachabilityState.value
        return try {
            val activeNet = cm.activeNetwork
            val state = if (activeNet != null) {
                evaluateNetworkState(cm, activeNet)
            } else {
                @Suppress("DEPRECATION")
                val legacyInfo = cm.activeNetworkInfo
                @Suppress("DEPRECATION")
                val legacyConnected = legacyInfo?.isConnected == true
                NetworkReachabilityState(
                    isConnected = legacyConnected,
                    isValidated = legacyConnected,
                    transportType = if (legacyConnected) "LEGACY" else "NONE",
                    lastUpdatedEpochMs = System.currentTimeMillis()
                )
            }
            val prev = _reachabilityState.value
            if (!prev.hasSameConnectivityProfile(state)) {
                _reachabilityState.value = state
                scheduleDebouncedEmission(state)
            }
            state
        } catch (e: Exception) {
            Log.d(TAG, "refreshCurrentState note: ${e.message}")
            _reachabilityState.value
        }
    }

    private fun evaluateNetworkState(
        cm: ConnectivityManager,
        network: Network
    ): NetworkReachabilityState {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        val linkProps = runCatching { cm.getLinkProperties(network) }.getOrNull()
        return buildStateFromCapabilities(network, caps, linkProps)
    }

    private fun buildStateFromCapabilities(
        network: Network,
        caps: NetworkCapabilities?,
        linkProps: LinkProperties?
    ): NetworkReachabilityState {
        val hasInternetCap = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
        val isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: false
        val isNotRestricted = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) ?: true
        val isMetered = caps?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) } ?: false

        val transport = when {
            caps == null -> "UNKNOWN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "OTHER"
        }

        val dnsList = linkProps?.dnsServers
            ?.mapNotNull { it.hostAddress }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        val iface = linkProps?.interfaceName.orEmpty()
        val handle = network.networkHandle

        return NetworkReachabilityState(
            isConnected = hasInternetCap && isNotRestricted,
            isValidated = isValidated,
            isMetered = isMetered,
            transportType = if (hasInternetCap) transport else "NONE",
            dnsServers = dnsList,
            interfaceName = iface,
            networkHandle = handle,
            lastUpdatedEpochMs = System.currentTimeMillis()
        )
    }

    private fun updateState(newState: NetworkReachabilityState, sourceEvent: String) {
        val prev = _reachabilityState.value
        // Ignore pure timestamp / signal-strength callbacks where connectivity profile did not change
        if (prev.hasSameConnectivityProfile(newState)) {
            return
        }
        _reachabilityState.value = newState
        scheduleDebouncedEmission(newState)

        if (prev.isConnected != newState.isConnected ||
            prev.isValidated != newState.isValidated ||
            prev.transportType != newState.transportType ||
            prev.dnsServers != newState.dnsServers
        ) {
            val msg = "Network state transition [$sourceEvent]: ${newState.toDiagnosticSummary()}"
            Log.i(TAG, msg)
            if (!newState.isConnected) {
                ObsidianCrashLogger.logWarning(TAG, msg)
            }
        }
    }

    private fun scheduleDebouncedEmission(targetState: NetworkReachabilityState) {
        val delayWindow = debounceDelayMs.coerceAtLeast(0L)
        synchronized(debounceLock) {
            pendingDebounceJob?.cancel()
            if (delayWindow == 0L) {
                if (!_debouncedReachabilityState.value.hasSameConnectivityProfile(targetState)) {
                    _debouncedReachabilityState.value = targetState
                }
                return
            }
            pendingDebounceJob = observerScope.launch {
                delay(delayWindow)
                val latest = _reachabilityState.value
                if (!_debouncedReachabilityState.value.hasSameConnectivityProfile(latest)) {
                    _debouncedReachabilityState.value = latest
                }
            }
        }
    }

    @VisibleForTesting
    internal fun publishStateForTesting(
        newState: NetworkReachabilityState,
        sourceEvent: String = "test"
    ) {
        updateState(newState, sourceEvent)
    }

    @VisibleForTesting
    internal fun resetForTesting(
        initialState: NetworkReachabilityState = NetworkReachabilityState(),
        debounceMs: Long = DEFAULT_DEBOUNCE_MS
    ) {
        synchronized(debounceLock) {
            pendingDebounceJob?.cancel()
            pendingDebounceJob = null
        }
        debounceDelayMs = debounceMs
        _reachabilityState.value = initialState
        _debouncedReachabilityState.value = initialState
        lastFallbackIpcElapsedMs.set(0L)
    }
}
