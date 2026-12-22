package com.anuj.obsidian.data.remote.nas

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.anuj.obsidian.data.model.TrackSourceResolver
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlin.math.min

/**
 * Policy-enforcing Media3 [DataSource] for private-LAN cleartext HTTP playback (Subsonic/Navidrome
 * NAS streaming, WebDAV, DLNA, and PartyLink LAN sync).
 *
 * Security boundary & trade-off:
 * - Android's `network_security_config.xml` enforces `<base-config cleartextTrafficPermitted="false">`
 *   with system TLS trust anchors, and XML `<domain-config>` cannot match arbitrary private IP
 *   subnets (RFC1918 `10/8`, `172.16-31/12`, `192.168/16`, link-local `169.254/16`, IPv6 `fc00::/7`,
 *   `fe80::/10`).
 * - Rather than weakening global `cleartextTrafficPermitted` or relaxing TLS certificate checks,
 *   [RoutingHttpFactory] routes:
 *     1. All `https://` URLs directly through Media3's standard platform `DefaultHttpDataSource`
 *        (strict system TLS certificate verification).
 *     2. Any public `http://` URL to an explicit [HttpDataSource.CleartextNotPermittedException]
 *        (matching `network_security_config.xml` and [TrackSourceResolver]).
 *     3. Verified private/local LAN `http://` URLs through [PrivateLanHttpDataSource], which
 *        validates BOTH the target host AND the resolved [InetAddress] as private/loopback/link-local
 *        (blocking DNS-rebinding to public IPs and blocking redirects to public cleartext HTTP)
 *        while supporting full HTTP/1.1 streaming, `Range` seeking (`206 Partial Content`), and
 *        streaming chunked transfer decoding.
 * - Trade-off: Unencrypted HTTP on the local Wi-Fi/LAN can be observed by other devices on the same
 *   trusted LAN segment; users who expose a NAS beyond a trusted LAN should configure HTTPS.
 */
@OptIn(UnstableApi::class)
class PrivateLanHttpDataSource(
    private val httpsDelegateFactory: DataSource.Factory,
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000,
    private val userAgent: String = "ObsidianMusic/1.0 (Android; Media3)"
) : BaseDataSource(/* isNetwork= */ true) {

    class RoutingHttpFactory(
        private val httpsAndPlatformHttpFactory: DataSource.Factory,
        private val connectTimeoutMs: Int = 20_000,
        private val readTimeoutMs: Int = 30_000,
        private val userAgent: String = "ObsidianMusic/1.0 (Android; Media3)"
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return RoutingHttpDataSource(
                httpsAndPlatformHttpFactory = httpsAndPlatformHttpFactory,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                userAgent = userAgent
            )
        }
    }

    /**
     * Routes `https://` to [httpsAndPlatformHttpFactory], verified private/local `http://` to
     * [PrivateLanHttpDataSource], and rejects public `http://` with a clear
     * [HttpDataSource.CleartextNotPermittedException].
     */
    private class RoutingHttpDataSource(
        private val httpsAndPlatformHttpFactory: DataSource.Factory,
        private val connectTimeoutMs: Int,
        private val readTimeoutMs: Int,
        private val userAgent: String
    ) : DataSource {
        private val transferListeners = ArrayList<TransferListener>()
        private var activeSource: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners.add(transferListener)
            activeSource?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme == "http") {
                val host = uri.host.orEmpty()
                if (!TrackSourceResolver.isLiteralPrivateOrLocalHost(host)) {
                    throw HttpDataSource.CleartextNotPermittedException(
                        IOException(
                            "Cleartext HTTP playback is blocked for public host '$host'. " +
                                "Only HTTPS is permitted for public destinations; HTTP is limited to private local networks."
                        ),
                        dataSpec
                    )
                }
                val lanSource = PrivateLanHttpDataSource(
                    httpsDelegateFactory = httpsAndPlatformHttpFactory,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    userAgent = userAgent
                )
                for (listener in transferListeners) {
                    lanSource.addTransferListener(listener)
                }
                activeSource = lanSource
                return try {
                    lanSource.open(dataSpec)
                } catch (t: Throwable) {
                    activeSource = null
                    runCatching { lanSource.close() }
                    throw t
                }
            }

            val standardSource = httpsAndPlatformHttpFactory.createDataSource()
            for (listener in transferListeners) {
                standardSource.addTransferListener(listener)
            }
            activeSource = standardSource
            return try {
                standardSource.open(dataSpec)
            } catch (t: Throwable) {
                activeSource = null
                runCatching { standardSource.close() }
                throw t
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val source = activeSource ?: throw IOException("HTTP DataSource is not open")
            return source.read(buffer, offset, length)
        }

        override fun getUri(): Uri? = activeSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> {
            return activeSource?.responseHeaders ?: emptyMap()
        }

        override fun close() {
            val source = activeSource
            activeSource = null
            source?.close()
        }
    }

    private var delegatedHttpsSource: DataSource? = null
    private var socket: Socket? = null
    private var bodyStream: InputStream? = null
    private var opened = false
    private var currentUri: Uri? = null
    private var currentResponseHeaders: Map<String, List<String>> = emptyMap()
    private var bytesToRead: Long = C.LENGTH_UNSET.toLong()
    private var bytesRead: Long = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        var currentSpec = dataSpec
        var redirects = 0

        while (true) {
            val uri = currentSpec.uri
            val scheme = uri.scheme?.lowercase().orEmpty()

            if (scheme == "https") {
                val httpsSource = httpsDelegateFactory.createDataSource()
                delegatedHttpsSource = httpsSource
                currentUri = uri
                val len = httpsSource.open(currentSpec)
                currentResponseHeaders = httpsSource.responseHeaders
                opened = true
                transferStarted(currentSpec)
                return len
            }

            if (scheme != "http") {
                throw HttpDataSource.HttpDataSourceException(
                    "Unsupported URI scheme for private-LAN HTTP playback: '$scheme'",
                    currentSpec,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }

            val host = uri.host.orEmpty()
            if (!TrackSourceResolver.isLiteralPrivateOrLocalHost(host)) {
                throw HttpDataSource.CleartextNotPermittedException(
                    IOException(
                        "Cleartext HTTP playback is blocked for non-private host '$host'. " +
                            "Use HTTPS for public servers."
                    ),
                    currentSpec
                )
            }

            // Resolve DNS and verify the concrete IP is genuinely private/local before sending bytes
            // so a malicious `.local`/`.lan` DNS response cannot rebind to a public IP over HTTP.
            val cleanHostForResolve = host.removePrefix("[").removeSuffix("]")
            val resolvedAddress = try {
                InetAddress.getByName(cleanHostForResolve)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException(
                    e,
                    currentSpec,
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            if (!TrackSourceResolver.isPrivateOrLocalInetAddress(resolvedAddress)) {
                throw HttpDataSource.CleartextNotPermittedException(
                    IOException(
                        "Blocked cleartext HTTP connection because '$host' resolved to non-private address"
                    ),
                    currentSpec
                )
            }

            val port = if (uri.port > 0) uri.port else 80
            val rawPath = buildRequestTarget(uri)
            val sock = Socket()
            try {
                sock.soTimeout = readTimeoutMs
                sock.connect(InetSocketAddress(resolvedAddress, port), connectTimeoutMs)
                sendHttpRequest(sock, currentSpec, host, port, rawPath)

                val bufferedIn = BufferedInputStream(sock.getInputStream(), 16 * 1024)
                val parsed = readHttpResponseHeaders(bufferedIn, currentSpec)

                if (parsed.statusCode in REDIRECT_CODES) {
                    val location = parsed.firstHeader("location")
                    runCatching { sock.close() }
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw HttpDataSource.InvalidResponseCodeException(
                            parsed.statusCode,
                            parsed.statusMessage,
                            null,
                            parsed.headers,
                            currentSpec,
                            ByteArray(0)
                        )
                    }
                    val resolvedRedirect = resolveRedirectUri(uri, location)
                    val redirectBuilder = currentSpec.buildUpon().setUri(resolvedRedirect)
                    if (!resolvedRedirect.host.equals(uri.host, ignoreCase = true)) {
                        // Never forward credentials to a different origin on redirect.
                        redirectBuilder.setHttpRequestHeaders(
                            currentSpec.httpRequestHeaders.filterKeys { key ->
                                !key.equals("Authorization", ignoreCase = true) &&
                                    !key.equals("Cookie", ignoreCase = true) &&
                                    !key.equals("Proxy-Authorization", ignoreCase = true)
                            }
                        )
                    }
                    currentSpec = redirectBuilder.build()
                    redirects++
                    continue
                }

                if (parsed.statusCode !in 200..299) {
                    runCatching { sock.close() }
                    throw HttpDataSource.InvalidResponseCodeException(
                        parsed.statusCode,
                        parsed.statusMessage,
                        null,
                        parsed.headers,
                        currentSpec,
                        ByteArray(0)
                    )
                }

                val respContentType = parsed.firstHeader("content-type").orEmpty().trim()
                if (respContentType.isNotBlank() &&
                    com.anuj.obsidian.data.remote.FlacStreamBufferManager.isDisallowedNonAudioContentType(respContentType)
                ) {
                    runCatching { sock.close() }
                    throw HttpDataSource.InvalidContentTypeException(respContentType, currentSpec)
                }

                val isChunked = parsed.firstHeader("transfer-encoding")
                    ?.contains("chunked", ignoreCase = true) == true
                val contentLengthHeader = parsed.firstHeader("content-length")?.toLongOrNull()
                val contentRange = parseContentRange(parsed.firstHeader("content-range"))
                val contentRangeLen = contentRange?.let { it.second - it.first + 1L }
                val responseLength = when {
                    isChunked -> C.LENGTH_UNSET.toLong()
                    contentLengthHeader != null && contentLengthHeader >= 0L -> contentLengthHeader
                    contentRangeLen != null && contentRangeLen >= 0L -> contentRangeLen
                    else -> C.LENGTH_UNSET.toLong()
                }

                val stream: InputStream = if (isChunked) {
                    ChunkedDecodingInputStream(bufferedIn)
                } else {
                    bufferedIn
                }

                // If the server ignored Range (200 instead of 206) skip to the requested offset.
                // A 206 response must actually start at (or before) the requested position.
                var bytesToSkip = when {
                    parsed.statusCode == 200 && currentSpec.position > 0L -> currentSpec.position
                    parsed.statusCode == 206 && contentRange != null -> {
                        if (contentRange.first > currentSpec.position) {
                            throw IOException(
                                "Server returned Content-Range starting at ${contentRange.first} " +
                                    "but ${currentSpec.position} was requested"
                            )
                        }
                        currentSpec.position - contentRange.first
                    }
                    else -> 0L
                }
                if (bytesToSkip > 0L) {
                    skipFully(stream, bytesToSkip)
                }

                val remaining = if (currentSpec.length != C.LENGTH_UNSET.toLong()) {
                    currentSpec.length
                } else if (responseLength != C.LENGTH_UNSET.toLong()) {
                    (responseLength - bytesToSkip).coerceAtLeast(0L)
                } else {
                    C.LENGTH_UNSET.toLong()
                }

                socket = sock
                bodyStream = stream
                currentUri = uri
                currentResponseHeaders = parsed.headers
                bytesToRead = remaining
                bytesRead = 0L
                opened = true
                transferStarted(currentSpec)
                return remaining
            } catch (e: HttpDataSource.HttpDataSourceException) {
                runCatching { sock.close() }
                throw e
            } catch (e: IOException) {
                runCatching { sock.close() }
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    currentSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        delegatedHttpsSource?.let { https ->
            val read = https.read(buffer, offset, length)
            if (read > 0) bytesTransferred(read)
            return read
        }
        val stream = bodyStream ?: return C.RESULT_END_OF_INPUT
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            val capped = min(length.toLong(), remaining).toInt()
            val n = stream.read(buffer, offset, capped)
            if (n == -1) return C.RESULT_END_OF_INPUT
            bytesRead += n
            bytesTransferred(n)
            return n
        }
        val n = stream.read(buffer, offset, length)
        if (n == -1) return C.RESULT_END_OF_INPUT
        bytesRead += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = delegatedHttpsSource?.uri ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegatedHttpsSource?.responseHeaders ?: currentResponseHeaders

    override fun close() {
        val wasOpened = opened
        opened = false
        bytesToRead = C.LENGTH_UNSET.toLong()
        bytesRead = 0L
        currentResponseHeaders = emptyMap()
        try {
            delegatedHttpsSource?.close()
        } finally {
            delegatedHttpsSource = null
            runCatching { bodyStream?.close() }
            bodyStream = null
            runCatching { socket?.close() }
            socket = null
            if (wasOpened) {
                transferEnded()
            }
        }
    }

    private fun sendHttpRequest(
        sock: Socket,
        dataSpec: DataSpec,
        host: String,
        port: Int,
        requestTarget: String
    ) {
        val safeHost = sanitizeHeaderValue(
            if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        )
        val hostHeader = if (port == 80) safeHost else "$safeHost:$port"
        val safeTarget = sanitizeHeaderValue(requestTarget)
        val method = when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_HEAD -> "HEAD"
            DataSpec.HTTP_METHOD_POST -> "POST"
            else -> "GET"
        }
        val req = buildString {
            append("$method $safeTarget HTTP/1.1\r\n")
            append("Host: $hostHeader\r\n")
            append("User-Agent: ${sanitizeHeaderValue(userAgent)}\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Connection: close\r\n")
            if (dataSpec.position > 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                val rangeStart = dataSpec.position.coerceAtLeast(0L)
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    val rangeEnd = rangeStart + dataSpec.length - 1L
                    append("Range: bytes=$rangeStart-$rangeEnd\r\n")
                } else {
                    append("Range: bytes=$rangeStart-\r\n")
                }
            }
            for ((k, v) in dataSpec.httpRequestHeaders) {
                val sk = sanitizeHeaderValue(k)
                val sv = sanitizeHeaderValue(v)
                if (sk.isNotBlank() &&
                    !sk.equals("Host", ignoreCase = true) &&
                    !sk.equals("Connection", ignoreCase = true) &&
                    !sk.equals("Accept-Encoding", ignoreCase = true)
                ) {
                    append("$sk: $sv\r\n")
                }
            }
            append("\r\n")
        }
        val out = sock.getOutputStream()
        out.write(req.toByteArray(Charsets.ISO_8859_1))
        val body = dataSpec.httpBody
        if (body != null && body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private data class ParsedHttpHeaders(
        val statusCode: Int,
        val statusMessage: String?,
        val headers: Map<String, List<String>>
    ) {
        fun firstHeader(lowerName: String): String? {
            for ((k, values) in headers) {
                if (k.equals(lowerName, ignoreCase = true)) {
                    return values.firstOrNull()
                }
            }
            return null
        }
    }

    private fun readHttpResponseHeaders(
        input: BufferedInputStream,
        dataSpec: DataSpec
    ): ParsedHttpHeaders {
        val headerBuf = ByteArrayOutputStream(1024)
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var foundEnd = false
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (headerBuf.size() >= MAX_HEADER_BYTES) {
                throw IOException("LAN HTTP response headers exceeded $MAX_HEADER_BYTES bytes")
            }
            headerBuf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                foundEnd = true
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        if (!foundEnd) {
            throw EOFException("Malformed HTTP response from private-LAN host: header block not terminated")
        }
        val rawHeaders = headerBuf.toString("ISO-8859-1")
        val lines = rawHeaders.split("\r\n")
        val statusLine = lines.firstOrNull().orEmpty()
        val parts = statusLine.split(" ", limit = 3)
        val statusCode = parts.getOrNull(1)?.toIntOrNull()
            ?: throw HttpDataSource.HttpDataSourceException(
                "Malformed HTTP status line from private-LAN host: '$statusLine'",
                dataSpec,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        val statusMsg = parts.getOrNull(2)
        val map = LinkedHashMap<String, MutableList<String>>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                map.getOrPut(key) { ArrayList(1) }.add(value)
            }
        }
        return ParsedHttpHeaders(statusCode, statusMsg, map)
    }

    private fun resolveRedirectUri(baseUri: Uri, location: String): Uri {
        return runCatching {
            val resolved = URI(baseUri.toString()).resolve(location)
            Uri.parse(resolved.toString())
        }.getOrElse { Uri.parse(location) }
    }

    private fun buildRequestTarget(uri: Uri): String {
        val path = uri.encodedPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = uri.encodedQuery
        return if (query.isNullOrEmpty()) path else "$path?$query"
    }

    private fun parseContentRange(headerValue: String?): Pair<Long, Long>? {
        if (headerValue.isNullOrBlank()) return null
        // Format: bytes <start>-<end>/<total>
        val match = CONTENT_RANGE_REGEX.find(headerValue) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        return if (end >= start) start to end else null
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val skipBuf = ByteArray(8192)
        while (remaining > 0L) {
            val read = stream.read(skipBuf, 0, min(skipBuf.size.toLong(), remaining).toInt())
            if (read == -1) throw EOFException("Unexpected EOF while skipping to requested range offset")
            remaining -= read
        }
    }

    private fun sanitizeHeaderValue(raw: String): String =
        raw.replace("\r", "").replace("\n", "")

    /**
     * Streaming HTTP/1.1 `Transfer-Encoding: chunked` decoder so arbitrarily large FLAC streams
     * and live PartyLink audio stream directly without buffering the entire payload in RAM.
     */
    private class ChunkedDecodingInputStream(
        private val source: InputStream
    ) : InputStream() {
        private var chunkRemaining = 0
        private var finished = false

        private fun readAsciiLine(): String? {
            val out = ByteArrayOutputStream(32)
            var prev = -1
            while (true) {
                val b = source.read()
                if (b == -1) {
                    return if (out.size() == 0) null else out.toString("ISO-8859-1")
                }
                if (prev == '\r'.code && b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val len = (bytes.size - 1).coerceAtLeast(0)
                    return String(bytes, 0, len, Charsets.ISO_8859_1)
                }
                if (out.size() > 4096) throw IOException("Malformed chunked transfer line")
                out.write(b)
                prev = b
            }
        }

        private fun advanceChunkIfNeeded(): Boolean {
            if (finished) return false
            if (chunkRemaining > 0) return true
            var line = readAsciiLine() ?: run {
                finished = true
                return false
            }
            if (line.isEmpty()) {
                line = readAsciiLine() ?: run {
                    finished = true
                    return false
                }
            }
            val sizeHex = line.substringBefore(';').trim()
            val size = sizeHex.toIntOrNull(16)
                ?: throw IOException("Invalid chunk size '$sizeHex'")
            if (size <= 0) {
                finished = true
                return false
            }
            chunkRemaining = size
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n == -1) -1 else (one[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!advanceChunkIfNeeded()) return -1
            val toRead = min(len, chunkRemaining)
            val n = source.read(b, off, toRead)
            if (n == -1) {
                finished = true
                return -1
            }
            chunkRemaining -= n
            if (chunkRemaining == 0) {
                // Consume trailing CRLF after chunk payload
                readAsciiLine()
            }
            return n
        }

        override fun close() {
            source.close()
        }
    }

    companion object {
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    }
}
