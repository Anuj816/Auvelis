package com.anuj.obsidian.data.remote

import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.util.NetworkReachabilityObserver
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

enum class NetworkFailureCategory(val code: String) {
    DNS_RESOLUTION_FAILURE("DNS_FAILURE"),
    SOCKET_CONNECT_TIMEOUT("SOCKET_CONNECT_TIMEOUT"),
    SOCKET_READ_TIMEOUT("SOCKET_READ_TIMEOUT"),
    SOCKET_CONNECTION_REFUSED("SOCKET_REFUSED"),
    SOCKET_CONNECTION_RESET("SOCKET_RESET"),
    NETWORK_UNREACHABLE("NETWORK_UNREACHABLE"),
    SSL_TLS_HANDSHAKE_FAILURE("SSL_TLS_FAILURE"),
    HTTP_ERROR_STATUS("HTTP_STATUS_ERROR"),
    IO_FAILURE("IO_FAILURE")
}

/**
 * Diagnostics, structured DNS/socket failure logging, and DNS-over-HTTPS (DoH) fallback
 * specifically tailored for Obsidian's search and streaming provider integrators.
 */
object ProviderNetworkDiagnostics {
    private const val TAG = "ObsidianProviderNet"

    private data class CachedDnsEntry(
        val addresses: List<InetAddress>,
        val expiresAtEpochMs: Long
    )

    private val dohCache = ConcurrentHashMap<String, CachedDnsEntry>()
    private const val DOH_CACHE_TTL_MS = 10 * 60 * 1000L

    // Bootstrap client using direct IP literals (1.1.1.1 / 8.8.8.8) so it never depends on system DNS
    private val dohBootstrapClient: OkHttpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * Maps a URL or hostname to its logical search/streaming provider integrator.
     */
    fun identifySearchProvider(hostOrUrl: String): String {
        val lower = hostOrUrl.lowercase()
        return when {
            lower.contains("jiosaavn.com") -> "JioSaavn-Official"
            lower.contains("saavn.dev") || lower.contains("jiosaavn-api") || lower.contains("vercel.app") -> "JioSaavn-Mirror"
            lower.contains("saavncdn.com") -> "JioSaavn-CDN"
            lower.contains("deezer.com") || lower.contains("dzcdn.net") -> "Deezer"
            lower.contains("spotify.com") || lower.contains("scdn.co") || lower.contains("spotify.link") || lower.contains("spoti.fi") -> "Spotify"
            lower.contains("itunes.apple.com") || lower.contains("mzstatic.com") -> "Apple-iTunes"
            lower.contains("jamendo.com") -> "Jamendo-SoundCloud"
            lower.contains("soundcloud.com") -> "SoundCloud"
            lower.contains("music.amazon") || lower.contains("a2z.com") -> "AmazonMusic"
            lower.contains("tidal.com") -> "Tidal"
            lower.contains("qobuz.com") -> "Qobuz"
            lower.contains("lrclib.net") -> "Lyrics-LRCLIB"
            lower.contains("music.163.com") -> "Lyrics-NetEase"
            lower.contains("kugou.com") -> "Lyrics-KuGou"
            lower.contains("y.qq.com") -> "Lyrics-QQMusic"
            lower.contains("githubusercontent.com") -> "ExtensionRegistry"
            else -> "GenericProvider"
        }
    }

    fun identifyProviderFromUrl(hostOrUrl: String): String = identifySearchProvider(hostOrUrl)

    /**
     * Classifies a network/socket [Throwable] into a specific [NetworkFailureCategory]
     * for actionable diagnostics.
     */
    fun classifyNetworkFailure(error: Throwable): NetworkFailureCategory {
        val root = unwrapRootCause(error)
        val msg = (root.message ?: error.message ?: "").lowercase()
        return when {
            root is UnknownHostException || error is UnknownHostException || msg.contains("unable to resolve host") || msg.contains("no address associated") ->
                NetworkFailureCategory.DNS_RESOLUTION_FAILURE
            root is SocketTimeoutException || error is SocketTimeoutException -> {
                if (msg.contains("connect timed out") || msg.contains("failed to connect")) {
                    NetworkFailureCategory.SOCKET_CONNECT_TIMEOUT
                } else {
                    NetworkFailureCategory.SOCKET_READ_TIMEOUT
                }
            }
            root is ConnectException || msg.contains("connection refused") || msg.contains("econnrefused") ->
                NetworkFailureCategory.SOCKET_CONNECTION_REFUSED
            root is NoRouteToHostException || msg.contains("enetunreach") || msg.contains("ehostunreach") || msg.contains("network is unreachable") ->
                NetworkFailureCategory.NETWORK_UNREACHABLE
            root is SSLHandshakeException || root is SSLException || error is SSLException ->
                NetworkFailureCategory.SSL_TLS_HANDSHAKE_FAILURE
            root is SocketException || msg.contains("connection reset") || msg.contains("econnreset") || msg.contains("broken pipe") ->
                NetworkFailureCategory.SOCKET_CONNECTION_RESET
            else -> NetworkFailureCategory.IO_FAILURE
        }
    }

    fun classifyFailure(error: Throwable): NetworkFailureCategory = classifyNetworkFailure(error)

    private fun unwrapRootCause(t: Throwable): Throwable {
        var cur = t
        var depth = 0
        while (depth < 8) {
            val next = cur.cause
            if (next == null || next === cur) break
            cur = next
            depth++
        }
        return cur
    }

    /**
     * Logs a detailed diagnostic entry for search/stream provider network failures, including
     * DNS/socket classification and current [NetworkReachabilityObserver] state.
     */
    fun logProviderFailure(
        provider: String,
        operation: String,
        url: String,
        error: Throwable? = null,
        throwable: Throwable? = null,
        elapsedMs: Long = -1L
    ) {
        val actualError = error ?: throwable ?: return
        if (actualError is kotlinx.coroutines.CancellationException) return
        val category = classifyNetworkFailure(actualError)
        val root = unwrapRootCause(actualError)
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().ifBlank { url.take(64) }
        val reachability = NetworkReachabilityObserver.reachabilityState.value.toDiagnosticSummary()
        val timing = if (elapsedMs >= 0L) " (${elapsedMs}ms)" else ""
        val diagnosticMessage =
            "[$provider] $operation failed [${category.code}]$timing | host=$host | cause=${root.javaClass.simpleName}: ${root.message} | net=($reachability)"
        Log.w(TAG, diagnosticMessage)
        ObsidianCrashLogger.logWarning("ProviderNet:$provider", diagnosticMessage)
    }

    fun logProviderHttpStatus(
        provider: String,
        operation: String,
        url: String,
        httpCode: Int = 0,
        statusCode: Int = 0,
        responseSnippet: String = "",
        elapsedMs: Long = -1L
    ) {
        val code = if (statusCode != 0) statusCode else httpCode
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().ifBlank { url.take(64) }
        val reachability = NetworkReachabilityObserver.reachabilityState.value.toDiagnosticSummary()
        val timing = if (elapsedMs >= 0L) " (${elapsedMs}ms)" else ""
        val snippet = if (responseSnippet.isNotBlank()) " | msg=${responseSnippet.take(80)}" else ""
        val msg = "[$provider] $operation HTTP $code$timing | host=$host$snippet | net=($reachability)"
        Log.w(TAG, msg)
        if (code >= 400) {
            ObsidianCrashLogger.logWarning("ProviderNet:$provider", msg)
        }
    }

    /**
     * Resilient [Dns] implementation that logs DNS resolution issues for search providers
     * and falls back to DNS-over-HTTPS (Cloudflare 1.1.1.1 / Google 8.8.8.8) when the device's
     * system DNS fails to resolve a search provider hostname despite an active internet connection.
     */
    object DiagnosticFallbackDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val cleanHost = hostname.trim()
            if (cleanHost.isBlank()) return Dns.SYSTEM.lookup(hostname)

            val provider = identifySearchProvider(cleanHost)
            val startNs = System.nanoTime()
            try {
                val systemAddresses = Dns.SYSTEM.lookup(cleanHost)
                if (systemAddresses.isNotEmpty()) {
                    return systemAddresses
                }
            } catch (sysDnsErr: UnknownHostException) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                val reachability = NetworkReachabilityObserver.reachabilityState.value.toDiagnosticSummary()
                Log.w(
                    TAG,
                    "[$provider] System DNS lookup failed for '$cleanHost' (${elapsedMs}ms): ${sysDnsErr.message} | net=($reachability). Attempting DoH fallback..."
                )
                ObsidianCrashLogger.logWarning(
                    "ProviderNet:$provider",
                    "System DNS failed for '$cleanHost' (${elapsedMs}ms) | net=($reachability) — trying DoH fallback"
                )

                val dohResolved = resolveViaDohFallback(cleanHost, provider)
                if (dohResolved.isNotEmpty()) {
                    return dohResolved
                }
                throw sysDnsErr
            }

            val fallback = resolveViaDohFallback(cleanHost, provider)
            if (fallback.isNotEmpty()) return fallback
            throw UnknownHostException("Unable to resolve host $cleanHost")
        }

        private fun resolveViaDohFallback(hostname: String, provider: String): List<InetAddress> {
            val now = System.currentTimeMillis()
            dohCache[hostname]?.let { cached ->
                if (cached.expiresAtEpochMs > now && cached.addresses.isNotEmpty()) {
                    Log.d(TAG, "[$provider] Using cached DoH resolution for '$hostname': ${cached.addresses.mapNotNull { it.hostAddress }}")
                    return cached.addresses
                }
            }

            val dohEndpoints = listOf(
                "https://1.1.1.1/dns-query?name=$hostname&type=A",
                "https://8.8.8.8/resolve?name=$hostname&type=A"
            )

            for (dohUrl in dohEndpoints) {
                try {
                    val req = Request.Builder()
                        .url(dohUrl)
                        .header("Accept", "application/dns-json")
                        .build()
                    dohBootstrapClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            if (body.startsWith("{")) {
                                val json = JSONObject(body)
                                val answers = json.optJSONArray("Answer")
                                if (answers != null && answers.length() > 0) {
                                    val resolved = mutableListOf<InetAddress>()
                                    for (i in 0 until answers.length()) {
                                        val ans = answers.optJSONObject(i) ?: continue
                                        val recordType = ans.optInt("type", 0)
                                        val data = ans.optString("data", "").trim()
                                        // Type 1 = A (IPv4), Type 28 = AAAA (IPv6)
                                        if ((recordType == 1 || recordType == 28) && data.isNotBlank()) {
                                            val rawIpBytes = parseIpLiteralBytes(data)
                                            if (rawIpBytes != null) {
                                                resolved.add(InetAddress.getByAddress(hostname, rawIpBytes))
                                            }
                                        }
                                    }
                                    if (resolved.isNotEmpty()) {
                                        if (dohCache.size >= 128) {
                                            dohCache.entries.removeIf { it.value.expiresAtEpochMs <= now }
                                            if (dohCache.size >= 128) {
                                                val iter = dohCache.keys.iterator()
                                                var removed = 0
                                                while (iter.hasNext() && removed < 32) {
                                                    iter.next()
                                                    iter.remove()
                                                    removed++
                                                }
                                            }
                                        }
                                        dohCache[hostname] = CachedDnsEntry(
                                            addresses = resolved,
                                            expiresAtEpochMs = now + DOH_CACHE_TTL_MS
                                        )
                                        Log.i(
                                            TAG,
                                            "[$provider] DoH fallback succeeded for '$hostname' -> ${resolved.mapNotNull { it.hostAddress }}"
                                        )
                                        return resolved
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "[$provider] DoH endpoint $dohUrl failed for '$hostname': ${e.message}")
                }
            }
            return emptyList()
        }

        private fun parseIpLiteralBytes(ip: String): ByteArray? {
            val parts = ip.split(".")
            if (parts.size == 4) {
                val bytes = ByteArray(4)
                for (i in 0..3) {
                    val octet = parts[i].toIntOrNull() ?: return null
                    if (octet !in 0..255) return null
                    bytes[i] = octet.toByte()
                }
                return bytes
            }
            return null
        }
    }

    /**
     * OkHttp [EventListener] that records fine-grained DNS resolution and TCP/TLS socket
     * connection telemetry & failures for search provider calls.
     */
    class ProviderDiagnosticEventListener(call: Call) : EventListener() {
        private val requestUrl = call.request().url.toString()
        private val host = call.request().url.host
        private val provider = identifySearchProvider(requestUrl)
        private var dnsStartNs: Long = 0L
        private var connectStartNs: Long = 0L
        private var callStartNs: Long = System.nanoTime()

        override fun callStart(call: Call) {
            callStartNs = System.nanoTime()
        }

        override fun dnsStart(call: Call, domainName: String) {
            dnsStartNs = System.nanoTime()
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            val elapsedMs = if (dnsStartNs > 0L) (System.nanoTime() - dnsStartNs) / 1_000_000L else 0L
            if (elapsedMs > 800L) {
                val ips = inetAddressList.take(3).mapNotNull { it.hostAddress }.joinToString(",")
                Log.w(TAG, "[$provider] Slow DNS lookup (${elapsedMs}ms) for $domainName -> [$ips]")
            }
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            connectStartNs = System.nanoTime()
        }

        override fun connectFailed(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: Protocol?,
            ioe: IOException
        ) {
            val elapsedMs = if (connectStartNs > 0L) (System.nanoTime() - connectStartNs) / 1_000_000L else -1L
            val category = classifyNetworkFailure(ioe)
            val reachability = NetworkReachabilityObserver.reachabilityState.value.toDiagnosticSummary()
            val msg =
                "[$provider] Socket connectFailed [${category.code}] (${elapsedMs}ms) | remote=$inetSocketAddress | proto=${protocol ?: "none"} | host=$host | err=${ioe.javaClass.simpleName}: ${ioe.message} | net=($reachability)"
            Log.w(TAG, msg)
            ObsidianCrashLogger.logWarning("ProviderSocket:$provider", msg)
        }

        override fun callFailed(call: Call, ioe: IOException) {
            if (ioe.message?.contains("Canceled", ignoreCase = true) == true) return
            val elapsedMs = (System.nanoTime() - callStartNs) / 1_000_000L
            val category = classifyNetworkFailure(ioe)
            // Avoid duplicate log if connectFailed already logged the socket error, unless it's DNS or Read timeout
            if (category == NetworkFailureCategory.DNS_RESOLUTION_FAILURE ||
                category == NetworkFailureCategory.SOCKET_READ_TIMEOUT ||
                connectStartNs == 0L
            ) {
                logProviderFailure(
                    provider = provider,
                    operation = "HTTP ${call.request().method}",
                    url = requestUrl,
                    error = ioe,
                    elapsedMs = elapsedMs
                )
            }
        }
    }

    val eventListenerFactory: EventListener.Factory = EventListener.Factory { call ->
        ProviderDiagnosticEventListener(call)
    }
}
