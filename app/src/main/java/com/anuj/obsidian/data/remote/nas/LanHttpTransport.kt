package com.anuj.obsidian.data.remote.nas

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class LanHttpResponse(
    val code: Int,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray
) {
    val isSuccessful: Boolean get() = code in 200..299 || code == 207
    fun bodyString(): String = bodyBytes.toString(Charsets.UTF_8)
}

/**
 * Security-aware HTTP helper for NAS & DLNA LAN endpoints.
 * Keeps public internet traffic strictly HTTPS while allowing verified RFC1918 / link-local / mDNS
 * LAN hosts to use HTTP/1.1 cleanly even under Android's strict public cleartext policy.
 */
object LanHttpTransport {
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_BODY_BYTES = 16 * 1024 * 1024

    private fun readBoundedStream(input: java.io.InputStream, maxBytes: Int = MAX_BODY_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw java.io.IOException("LAN HTTP response exceeded $maxBytes byte limit")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun isPrivateLanHost(host: String): Boolean {
        val clean = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (clean.isBlank()) return false
        if (clean == "localhost" || clean.endsWith(".local") || clean.endsWith(".lan") || clean.endsWith(".home.arpa")) {
            return true
        }
        val ipv4 = parseIpv4Bytes(clean)
        if (ipv4 != null) {
            val b0 = ipv4[0].toInt() and 0xFF
            val b1 = ipv4[1].toInt() and 0xFF
            return when {
                b0 == 10 -> true // 10.0.0.0/8
                b0 == 127 -> true // 127.0.0.0/8
                b0 == 169 && b1 == 254 -> true // 169.254.0.0/16
                b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12
                b0 == 192 && b1 == 168 -> true // 192.168.0.0/16
                else -> false
            }
        }
        return runCatching {
            val addr = InetAddress.getByName(clean)
            addr.isSiteLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress
        }.getOrDefault(false)
    }

    fun normalizeServerUrl(rawUrl: String): String {
        var u = rawUrl.trim()
        if (u.isBlank()) return ""
        val hasHttp = u.startsWith("http://", ignoreCase = true)
        val hasHttps = u.startsWith("https://", ignoreCase = true)
        if (!hasHttp && !hasHttps) {
            val candidateHost = u.substringBefore("/").substringBefore(":")
            u = if (isPrivateLanHost(candidateHost)) "http://$u" else "https://$u"
        } else if (hasHttp) {
            val candidateHost = runCatching { URL(u).host }.getOrDefault("")
            if (!isPrivateLanHost(candidateHost)) {
                u = "https://" + u.substring(7)
            }
        }
        return u.trimEnd('/')
    }

    fun request(
        urlString: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        timeoutMs: Int = 10000
    ): LanHttpResponse {
        val url = URL(urlString)
        val isHttp = url.protocol.equals("http", ignoreCase = true)
        val host = url.host.orEmpty()

        if (isHttp && !isPrivateLanHost(host)) {
            throw SecurityException("Cleartext HTTP blocked for non-LAN host: $host")
        }

        if (!isHttp) {
            return executeUrlConnection(url, method, headers, bodyBytes, timeoutMs)
        }

        // For LAN HTTP (e.g., 192.168.x.x), try HttpURLConnection first; if blocked by OS policy,
        // fall back transparently to direct RFC1918 TCP HTTP/1.1 socket.
        return try {
            executeUrlConnection(url, method, headers, bodyBytes, timeoutMs)
        } catch (e: Throwable) {
            executeRawLanHttp(url, method, headers, bodyBytes, timeoutMs)
        }
    }

    private fun executeUrlConnection(
        url: URL,
        method: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        timeoutMs: Int
    ): LanHttpResponse {
        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (bodyBytes != null) {
                    doOutput = true
                    setFixedLengthStreamingMode(bodyBytes.size)
                    outputStream.use { it.write(bodyBytes) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399 || code == 207) conn.inputStream else conn.errorStream
            val data = stream?.use { readBoundedStream(it) } ?: ByteArray(0)
            val respHeaders = mutableMapOf<String, String>()
            conn.headerFields?.forEach { (k, vals) ->
                if (k != null && !vals.isNullOrEmpty()) {
                    respHeaders[k.lowercase()] = vals.joinToString(", ")
                }
            }
            return LanHttpResponse(code, respHeaders, data)
        } finally {
            conn?.disconnect()
        }
    }

    private fun executeRawLanHttp(
        url: URL,
        method: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        timeoutMs: Int
    ): LanHttpResponse {
        val port = if (url.port > 0) url.port else 80
        val path = buildString {
            append(url.path.ifEmpty { "/" })
            if (!url.query.isNullOrEmpty()) {
                append("?").append(url.query)
            }
        }
        Socket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress(url.host, port), timeoutMs)

            val out = socket.getOutputStream()
            val reqHead = buildString {
                append("$method $path HTTP/1.1\r\n")
                val hostHeader = if (port == 80) url.host else "${url.host}:$port"
                append("Host: $hostHeader\r\n")
                append("Connection: close\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                if (bodyBytes != null) {
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("\r\n")
            }
            out.write(reqHead.toByteArray(Charsets.US_ASCII))
            if (bodyBytes != null) {
                out.write(bodyBytes)
            }
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var prev3 = 0
            var prev2 = 0
            var prev1 = 0
            while (true) {
                val b = input.read()
                if (b == -1) break
                if (headerBytes.size() >= MAX_HEADER_BYTES) {
                    throw java.io.IOException("LAN HTTP response headers exceeded $MAX_HEADER_BYTES byte limit")
                }
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }
            val headerLines = headerBytes.toString("ISO-8859-1").split("\r\n")
            val statusCode = headerLines.firstOrNull()
                ?.split(" ")
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?: 500
            val respHeaders = mutableMapOf<String, String>()
            for (i in 1 until headerLines.size) {
                val line = headerLines[i]
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    respHeaders[key] = value
                }
            }

            val rawBody = readBoundedStream(input)
            val finalBody = if (respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                decodeChunked(rawBody)
            } else {
                rawBody
            }
            return LanHttpResponse(statusCode, respHeaders, finalBody)
        }
    }

    private fun decodeChunked(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var idx = 0
        while (idx < data.size) {
            val lineEnd = findCrLf(data, idx)
            if (lineEnd == -1) break
            val sizeHex = String(data, idx, lineEnd - idx, Charsets.US_ASCII).substringBefore(";").trim()
            val chunkSize = sizeHex.toIntOrNull(16) ?: break
            idx = lineEnd + 2
            if (chunkSize <= 0) break
            val copyLen = chunkSize.coerceAtMost(data.size - idx)
            out.write(data, idx, copyLen)
            idx += copyLen + 2
        }
        return if (out.size() > 0) out.toByteArray() else data
    }

    private fun findCrLf(data: ByteArray, start: Int): Int {
        for (i in start until data.size - 1) {
            if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte()) {
                return i
            }
        }
        return -1
    }

    private fun parseIpv4Bytes(host: String): ByteArray? {
        val parts = host.split(".")
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            bytes[i] = v.toByte()
        }
        return bytes
    }
}
