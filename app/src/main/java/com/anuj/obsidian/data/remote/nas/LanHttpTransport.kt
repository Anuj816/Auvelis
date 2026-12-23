package com.anuj.obsidian.data.remote.nas

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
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
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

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
        if (com.anuj.obsidian.data.model.TrackSourceResolver.isLiteralPrivateOrLocalHost(host)) {
            return true
        }
        val clean = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (clean.isBlank()) return false
        return runCatching {
            val addr = InetAddress.getByName(clean)
            com.anuj.obsidian.data.model.TrackSourceResolver.isPrivateOrLocalInetAddress(addr)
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
    ): LanHttpResponse = executeFollowingRedirects(urlString, method, headers, bodyBytes, timeoutMs, bodySink = null)

    /**
     * Streams a successful GET body straight into [destFile] (opened only once the final response is
     * 2xx, so error responses never clobber it), fsyncs it, and enforces [maxBytes] plus the server's
     * Content-Length when present. Returns the bytes written; the caller owns rename/cleanup.
     */
    fun downloadToFile(
        urlString: String,
        destFile: File,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10000,
        maxBytes: Long = MAX_BODY_BYTES.toLong()
    ): Long {
        var written = 0L
        val response = executeFollowingRedirects(urlString, "GET", headers, null, timeoutMs) { input ->
            destFile.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    written += read
                    if (written > maxBytes) throw java.io.IOException("LAN HTTP download exceeded $maxBytes byte limit")
                    out.write(buffer, 0, read)
                }
                out.flush()
                out.fd.sync()
            }
        }
        if (!response.isSuccessful) throw java.io.IOException("LAN HTTP download failed (HTTP ${response.code})")
        val expected = response.headers["content-length"]?.trim()?.toLongOrNull()
        if (expected != null && expected >= 0L && expected != written) {
            throw java.io.IOException("LAN HTTP download incomplete: $written of $expected bytes")
        }
        return written
    }

    private fun executeFollowingRedirects(
        urlString: String,
        method: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        timeoutMs: Int,
        bodySink: ((java.io.InputStream) -> Unit)?
    ): LanHttpResponse {
        var currentUrl = URL(urlString)
        var currentMethod = method
        var currentHeaders = headers
        var currentBody = bodyBytes
        var redirects = 0
        while (true) {
            val isHttp = currentUrl.protocol.equals("http", ignoreCase = true)
            val host = currentUrl.host.orEmpty()

            if (isHttp && !isPrivateLanHost(host)) {
                throw SecurityException("Cleartext HTTP blocked for non-LAN host: $host")
            }

            val response = if (!isHttp) {
                executeUrlConnection(currentUrl, currentMethod, currentHeaders, currentBody, timeoutMs, followRedirects = false, bodySink = bodySink)
            } else {
                // For LAN HTTP (e.g., 192.168.x.x), try HttpURLConnection first; if blocked by Android's
                // OS cleartext policy (which cannot express arbitrary RFC1918/ULA subnets in XML), fall
                // back transparently to verified private-LAN TCP HTTP/1.1.
                try {
                    executeUrlConnection(currentUrl, currentMethod, currentHeaders, currentBody, timeoutMs, followRedirects = false, bodySink = bodySink)
                } catch (e: Throwable) {
                    if (e is BodySinkFailure) throw e.original
                    if (e is kotlinx.coroutines.CancellationException || e is VirtualMachineError || e is LinkageError) {
                        throw e
                    }
                    executeRawLanHttp(currentUrl, currentMethod, currentHeaders, currentBody, timeoutMs, bodySink = bodySink)
                }
            }

            val location = response.headers["location"]
            if (response.code in REDIRECT_CODES && !location.isNullOrBlank()) {
                if (redirects >= MAX_REDIRECTS) {
                    throw java.io.IOException("Too many HTTP redirects for $urlString")
                }
                val target = resolveRedirect(currentUrl, location)
                val targetProtocol = target.protocol.orEmpty().lowercase()
                if (targetProtocol != "http" && targetProtocol != "https") {
                    throw java.io.IOException("Unsupported HTTP redirect scheme: '$targetProtocol'")
                }
                if (targetProtocol == "http" && !isPrivateLanHost(target.host.orEmpty())) {
                    throw SecurityException("Redirect to non-LAN cleartext host blocked: ${target.host}")
                }
                if (!target.host.equals(currentUrl.host, ignoreCase = true)) {
                    // Never forward credentials to a different origin on redirect.
                    currentHeaders = currentHeaders.filterKeys { key ->
                        !key.equals("Authorization", ignoreCase = true) &&
                            !key.equals("Cookie", ignoreCase = true) &&
                            !key.equals("Proxy-Authorization", ignoreCase = true)
                    }
                }
                if (response.code == 303 ||
                    ((response.code == 301 || response.code == 302) && currentMethod.equals("POST", ignoreCase = true))
                ) {
                    currentMethod = "GET"
                    currentBody = null
                }
                currentUrl = target
                redirects++
                continue
            }
            return response
        }
    }

    private fun resolveRedirect(base: URL, location: String): URL {
        return try {
            URL(base, location)
        } catch (e: java.net.MalformedURLException) {
            throw java.io.IOException("Malformed HTTP redirect location '$location'", e)
        }
    }

    private fun executeUrlConnection(
        url: URL,
        method: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        timeoutMs: Int,
        followRedirects: Boolean,
        bodySink: ((java.io.InputStream) -> Unit)? = null
    ): LanHttpResponse {
        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = followRedirects
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (bodyBytes != null) {
                    doOutput = true
                    setFixedLengthStreamingMode(bodyBytes.size)
                    outputStream.use { it.write(bodyBytes) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399 || code == 207) conn.inputStream else conn.errorStream
            val data = stream?.use { input ->
                if (bodySink != null && (code in 200..299 || code == 207)) {
                    try {
                        bodySink(input)
                    } catch (t: Throwable) {
                        throw BodySinkFailure(t)
                    }
                    ByteArray(0)
                } else {
                    readBoundedStream(input)
                }
            } ?: ByteArray(0)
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
        timeoutMs: Int,
        bodySink: ((java.io.InputStream) -> Unit)? = null
    ): LanHttpResponse {
        val cleanHost = url.host.removePrefix("[").removeSuffix("]")
        val resolvedAddr = InetAddress.getByName(cleanHost)
        if (!com.anuj.obsidian.data.model.TrackSourceResolver.isPrivateOrLocalInetAddress(resolvedAddr)) {
            throw SecurityException("Cleartext HTTP blocked: host '${url.host}' resolved to non-private address")
        }
        val port = if (url.port > 0) url.port else 80
        val path = buildString {
            append(url.path.ifEmpty { "/" })
            if (!url.query.isNullOrEmpty()) {
                append("?").append(url.query)
            }
        }
        Socket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.connect(InetSocketAddress(resolvedAddr, port), timeoutMs)

            val out = socket.getOutputStream()
            fun sanitizeHeaderToken(raw: String): String = raw.replace("\r", "").replace("\n", "")
            val safeMethod = sanitizeHeaderToken(method)
            val safePath = sanitizeHeaderToken(path)
            val safeHost = sanitizeHeaderToken(url.host)
            val reqHead = buildString {
                append("$safeMethod $safePath HTTP/1.1\r\n")
                val hostHeader = if (port == 80) safeHost else "$safeHost:$port"
                append("Host: $hostHeader\r\n")
                append("Connection: close\r\n")
                headers.forEach { (k, v) ->
                    val sk = sanitizeHeaderToken(k)
                    val sv = sanitizeHeaderToken(v)
                    if (sk.isNotBlank()) append("$sk: $sv\r\n")
                }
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
            var foundHeaderEnd = false
            while (true) {
                val b = input.read()
                if (b == -1) break
                if (headerBytes.size() >= MAX_HEADER_BYTES) {
                    throw java.io.IOException("LAN HTTP response headers exceeded $MAX_HEADER_BYTES byte limit")
                }
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                    foundHeaderEnd = true
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }
            val headerLines = headerBytes.toString("ISO-8859-1").split("\r\n")
            if (!foundHeaderEnd || headerLines.isEmpty()) {
                throw java.io.IOException("Malformed HTTP response from LAN host: header block not terminated")
            }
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

            val isChunked = respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val finalBody = if (bodySink != null && (statusCode in 200..299 || statusCode == 207)) {
                bodySink(if (isChunked) ChunkedInputStream(input) else input)
                ByteArray(0)
            } else {
                val rawBody = readBoundedStream(input)
                if (isChunked) decodeChunked(rawBody) else rawBody
            }
            return LanHttpResponse(statusCode, respHeaders, finalBody)
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun decodeChunked(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var idx = 0
        while (true) {
            val lineEnd = findCrLf(data, idx)
            if (lineEnd == -1) throw java.io.IOException("Malformed chunked body: missing chunk size line")
            val sizeHex = String(data, idx, lineEnd - idx, Charsets.US_ASCII).substringBefore(";").trim()
            val chunkSize = sizeHex.toIntOrNull(16)
                ?: throw java.io.IOException("Malformed chunked body: invalid chunk size '$sizeHex'")
            idx = lineEnd + 2
            if (chunkSize == 0) break
            if (idx + chunkSize + 2 > data.size) {
                throw java.io.IOException("Malformed chunked body: truncated chunk ($chunkSize bytes declared)")
            }
            out.write(data, idx, chunkSize)
            idx += chunkSize
            if (data[idx] != '\r'.code.toByte() || data[idx + 1] != '\n'.code.toByte()) {
                throw java.io.IOException("Malformed chunked body: missing chunk terminator")
            }
            idx += 2
        }
        return out.toByteArray()
    }

    private fun findCrLf(data: ByteArray, start: Int): Int {
        for (i in start until data.size - 1) {
            if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte()) {
                return i
            }
        }
        return -1
    }

    /** Marks failures raised by the streaming body sink so they are not retried via the raw LAN path. */
    private class BodySinkFailure(val original: Throwable) : RuntimeException(original)

    /** Minimal streaming decoder for `Transfer-Encoding: chunked` bodies on the raw LAN socket path. */
    @androidx.annotation.VisibleForTesting
    internal class ChunkedInputStream(private val source: java.io.InputStream) : java.io.InputStream() {
        private var remaining = 0L
        private var done = false

        private fun readLine(): String {
            val sb = StringBuilder()
            while (true) {
                val b = source.read()
                if (b == -1) throw java.io.IOException("Malformed chunked body: unexpected end of stream")
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
            }
        }

        private fun ensureChunk(): Boolean {
            if (remaining > 0L) return true
            if (done) return false
            val size = readLine().substringBefore(';').trim().toLongOrNull(16)
                ?: throw java.io.IOException("Malformed chunked body: invalid chunk size")
            if (size == 0L) {
                while (readLine().isNotEmpty()) { /* skip trailers */ }
                done = true
                return false
            }
            remaining = size
            return true
        }

        override fun read(): Int {
            if (!ensureChunk()) return -1
            val b = source.read()
            if (b == -1) throw java.io.IOException("Malformed chunked body: truncated chunk")
            remaining--
            if (remaining == 0L) readLine()
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!ensureChunk()) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val read = source.read(b, off, toRead)
            if (read <= 0) throw java.io.IOException("Malformed chunked body: truncated chunk")
            remaining -= read
            if (remaining == 0L) readLine()
            return read
        }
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
