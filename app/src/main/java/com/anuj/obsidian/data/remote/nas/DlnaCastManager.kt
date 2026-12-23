package com.anuj.obsidian.data.remote.nas

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

data class DlnaRendererDevice(
    val usn: String,
    val friendlyName: String,
    val locationUrl: String,
    val avTransportControlUrl: String,
    val hostIp: String,
    val protocolLabel: String = "DLNA / UPnP"
)

/**
 * Pure Kotlin SSDP/UPnP DLNA MediaRenderer discovery + LAN HTTP Range Streamer + SOAP AVTransport controller.
 */
object DlnaCastManager {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("DlnaCastManager")
    )

    private val _devices = MutableStateFlow<List<DlnaRendererDevice>>(emptyList())
    val devices: StateFlow<List<DlnaRendererDevice>> = _devices.asStateFlow()

    private val _activeDevice = MutableStateFlow<DlnaRendererDevice?>(null)
    val activeDevice: StateFlow<DlnaRendererDevice?> = _activeDevice.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _castStatus = MutableStateFlow("Not Casting")
    val castStatus: StateFlow<String> = _castStatus.asStateFlow()

    private val proxyLock = Any()
    private var proxyServerSocket: ServerSocket? = null
    private val proxyRunning = AtomicBoolean(false)
    @Volatile
    private var proxyTargetPathOrUri: String = ""
    @Volatile
    private var proxyTargetMimeType: String = "audio/flac"

    fun discoverDevices(context: Context, timeoutMs: Int = 2500) {
        if (_isDiscovering.value) return
        _isDiscovering.value = true
        _castStatus.value = "Scanning LAN for DLNA/UPnP & mDNS speakers..."

        scope.launch {
            val foundMap = LinkedHashMap<String, DlnaRendererDevice>()
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val multicastLock = runCatching {
                wifiManager?.createMulticastLock("obsidian_ssdp_lock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()

            // Start optional mDNS NsdManager scan in parallel
            val nsdManager = runCatching {
                context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            }.getOrNull()
            val nsdListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String?) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {}
                override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
                override fun onDiscoveryStopped(serviceType: String?) {}
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            }
            val nsdStarted = runCatching {
                nsdManager?.discoverServices("_googlecast._tcp.", NsdManager.PROTOCOL_DNS_SD, nsdListener)
                true
            }.getOrDefault(false)

            try {
                val searchTargets = listOf(
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1"
                )

                DatagramSocket().use { socket ->
                    val closeHandle = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
                        runCatching { socket.close() }
                    }
                    try {
                    socket.broadcast = true
                    socket.soTimeout = 600
                    val group = InetAddress.getByName("239.255.255.250")

                    for (st in searchTargets) {
                        val payload = buildString {
                            append("M-SEARCH * HTTP/1.1\r\n")
                            append("HOST: 239.255.255.250:1900\r\n")
                            append("MAN: \"ssdp:discover\"\r\n")
                            append("MX: 2\r\n")
                            append("ST: $st\r\n\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        val packet = DatagramPacket(payload, payload.size, group, 1900)
                        runCatching { socket.send(packet) }
                    }

                    val deadline = System.currentTimeMillis() + timeoutMs
                    val buffer = ByteArray(4096)
                    val discoveredLocations = LinkedHashSet<Pair<String, String>>()

                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val rxPacket = DatagramPacket(buffer, buffer.size)
                            socket.receive(rxPacket)
                            val raw = String(rxPacket.data, 0, rxPacket.length, Charsets.UTF_8)
                            val location = parseHeader(raw, "LOCATION")
                            val usn = parseHeader(raw, "USN").ifBlank { location }
                            if (location.isNotBlank()) {
                                discoveredLocations.add(location to usn)
                            }
                        } catch (_: SocketTimeoutException) {
                            // Continue until overall deadline
                        }
                    }

                    for ((locationUrl, usn) in discoveredLocations) {
                        val device = fetchRendererDescription(locationUrl, usn)
                        if (device != null) {
                            foundMap[device.usn] = device
                        }
                    }
                    } finally {
                        closeHandle?.dispose()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "DlnaCastManager.discoverDevices")
            } finally {
                if (nsdStarted) {
                    runCatching { nsdManager?.stopServiceDiscovery(nsdListener) }
                }
                runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
                _devices.value = foundMap.values.toList()
                _isDiscovering.value = false
                _castStatus.value = if (foundMap.isEmpty()) {
                    "No DLNA / UPnP speakers found on Wi-Fi"
                } else {
                    "Found ${foundMap.size} DLNA renderer(s)"
                }
            }
        }
    }

    suspend fun castTrack(
        context: Context,
        device: DlnaRendererDevice,
        track: DownloadedTrack
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val directStreamUrl = if (
                track.localFilePath.startsWith("http://", ignoreCase = true) ||
                track.localFilePath.startsWith("https://", ignoreCase = true)
            ) {
                track.localFilePath
            } else {
                NetworkMusicServerManager.resolveStreamUrl(track.localFilePath)
            }
            val streamUrl = directStreamUrl ?: startOrUpdateProxyServer(context, track)
                ?: return@withContext Result.failure(IllegalStateException("Unable to determine local Wi-Fi IP for LAN streaming"))

            val mimeType = resolveMimeType(track.format)
            val metadataDidl = buildDidlLiteMetadata(track, streamUrl, mimeType)

            val setUriEnvelope = buildSoapEnvelope(
                serviceType = "urn:schemas-upnp-org:service:AVTransport:1",
                action = "SetAVTransportURI",
                innerXml = """
                    <InstanceID>0</InstanceID>
                    <CurrentURI>${escapeXml(streamUrl)}</CurrentURI>
                    <CurrentURIMetaData>${escapeXml(metadataDidl)}</CurrentURIMetaData>
                """.trimIndent()
            )
            val setResp = sendSoapAction(device.avTransportControlUrl, "SetAVTransportURI", setUriEnvelope)
            if (!setResp.isSuccessful) {
                stopProxyServer()
                return@withContext Result.failure(IllegalStateException("SetAVTransportURI failed (HTTP ${setResp.code})"))
            }

            val playEnvelope = buildSoapEnvelope(
                serviceType = "urn:schemas-upnp-org:service:AVTransport:1",
                action = "Play",
                innerXml = "<InstanceID>0</InstanceID><Speed>1</Speed>"
            )
            val playResp = sendSoapAction(device.avTransportControlUrl, "Play", playEnvelope)
            if (!playResp.isSuccessful) {
                stopProxyServer()
                return@withContext Result.failure(IllegalStateException("DLNA Play failed (HTTP ${playResp.code})"))
            }

            _activeDevice.value = device
            _castStatus.value = "Casting \"${track.title}\" to ${device.friendlyName}"
            Result.success(_castStatus.value)
        } catch (e: CancellationException) {
            stopProxyServer()
            throw e
        } catch (e: Throwable) {
            stopProxyServer()
            ObsidianCrashLogger.logException(e, "DlnaCastManager.castTrack")
            _castStatus.value = "Cast failed: ${e.message}"
            Result.failure(e)
        }
    }

    suspend fun pauseCast(): Result<Unit> = sendSimpleTransportAction("Pause")

    suspend fun resumeCast(): Result<Unit> = sendSoapEnvelopeWithInner("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

    suspend fun stopCast(): Result<Unit> {
        val res = sendSimpleTransportAction("Stop")
        stopProxyServer()
        _activeDevice.value = null
        _castStatus.value = "Cast Stopped"
        return res
    }

    private suspend fun sendSimpleTransportAction(action: String): Result<Unit> =
        sendSoapEnvelopeWithInner(action, "<InstanceID>0</InstanceID>")

    private suspend fun sendSoapEnvelopeWithInner(action: String, innerXml: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val device = _activeDevice.value ?: return@withContext Result.failure(IllegalStateException("No active cast device"))
            try {
                val envelope = buildSoapEnvelope("urn:schemas-upnp-org:service:AVTransport:1", action, innerXml)
                val resp = sendSoapAction(device.avTransportControlUrl, action, envelope)
                if (resp.isSuccessful) {
                    if (action == "Pause") _castStatus.value = "Paused on ${device.friendlyName}"
                    if (action == "Play") _castStatus.value = "Playing on ${device.friendlyName}"
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("DLNA $action failed (HTTP ${resp.code})"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

    @Volatile private var proxyAuthToken: String = java.util.UUID.randomUUID().toString().replace("-", "")

    private fun startOrUpdateProxyServer(context: Context, track: DownloadedTrack): String? {
        val wifiIp = getLocalWifiIpv4() ?: return null
        proxyTargetPathOrUri = track.localFilePath
        proxyTargetMimeType = resolveMimeType(track.format)
        val token = java.util.UUID.randomUUID().toString().replace("-", "")
        proxyAuthToken = token

        val activeServer = synchronized(proxyLock) {
            var existing = proxyServerSocket
            if (!proxyRunning.get() || existing == null || existing.isClosed) {
                val createdServer = ServerSocket(0)
                proxyServerSocket = createdServer
                existing = createdServer
                proxyRunning.set(true)
                val appCtx = context.applicationContext
                scope.launch(Dispatchers.IO) {
                    while (proxyRunning.get() && !createdServer.isClosed) {
                        try {
                            val client = createdServer.accept()
                            launch(Dispatchers.IO) {
                                handleProxyClient(appCtx, client)
                            }
                        } catch (_: Throwable) {
                            if (!proxyRunning.get()) break
                        }
                    }
                }
            }
            existing
        }
        val port = activeServer?.localPort?.takeIf { it > 0 } ?: return null
        val ext = track.format.lowercase().replace(NON_ALNUM_REGEX, "").ifBlank { "flac" }
        return "http://$wifiIp:$port/dlna/$token/stream.$ext"
    }

    fun stopProxyServer() {
        synchronized(proxyLock) {
            proxyRunning.set(false)
            runCatching { proxyServerSocket?.close() }
            proxyServerSocket = null
        }
    }

    private fun handleProxyClient(context: Context, client: Socket) {
        client.use { sock ->
            runCatching { sock.soTimeout = 10_000 }
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val expectedTokenPath = "/dlna/$proxyAuthToken/"
            val requestTarget = requestLine.split(" ").getOrNull(1).orEmpty()
            if (!requestTarget.startsWith(expectedTokenPath)) {
                runCatching {
                    sock.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
                return
            }
            var rangeHeader: String? = null
            var headerLinesRead = 0
            while (headerLinesRead < 48) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) break
                headerLinesRead++
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(":").trim()
                }
            }

            val pathOrUri = proxyTargetPathOrUri
            val mime = proxyTargetMimeType
            val out = sock.getOutputStream()
            val isHead = requestLine.startsWith("HEAD", ignoreCase = true)

            val totalSize = resolveTotalLength(context, pathOrUri)
            val streamForGet = if (!isHead) openStream(context, pathOrUri) else null
            if ((!isHead && streamForGet == null) || (isHead && totalSize < 0L)) {
                runCatching {
                    out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
                return
            }

            var rangeStart = 0L
            var rangeEnd = if (totalSize > 0L) totalSize - 1L else -1L
            var isPartial = false

            if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalSize > 0L) {
                val spec = rangeHeader.removePrefix("bytes=").trim()
                val startStr = spec.substringBefore("-")
                val endStr = spec.substringAfter("-", "")
                rangeStart = startStr.toLongOrNull()?.coerceIn(0L, totalSize - 1L) ?: 0L
                rangeEnd = endStr.toLongOrNull()?.coerceIn(rangeStart, totalSize - 1L) ?: (totalSize - 1L)
                isPartial = true
            }

            val contentLength = if (totalSize > 0L && rangeEnd >= rangeStart) (rangeEnd - rangeStart + 1L) else -1L

            val headers = buildString {
                append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: $mime\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n")
                if (contentLength >= 0L) append("Content-Length: $contentLength\r\n")
                if (isPartial && totalSize > 0L) {
                    append("Content-Range: bytes $rangeStart-$rangeEnd/$totalSize\r\n")
                }
                append("\r\n")
            }
            if (isHead) {
                out.write(headers.toByteArray(Charsets.US_ASCII))
                out.flush()
                return
            }

            streamForGet?.use { input ->
                out.write(headers.toByteArray(Charsets.US_ASCII))
                if (rangeStart > 0L) {
                    val soughtDirectly = input is FileInputStream && runCatching {
                        input.channel.position(rangeStart)
                        true
                    }.getOrDefault(false)
                    if (!soughtDirectly) {
                        var skipped = 0L
                        while (skipped < rangeStart) {
                            val s = input.skip(rangeStart - skipped)
                            if (s <= 0) {
                                if (input.read() == -1) break
                                skipped++
                            } else {
                                skipped += s
                            }
                        }
                    }
                }
                val buf = ByteArray(64 * 1024)
                var remaining = if (contentLength >= 0L) contentLength else Long.MAX_VALUE
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = input.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
            }
            out.flush()
        }
    }

    private fun resolveTotalLength(context: Context, pathOrUri: String): Long {
        if (pathOrUri.startsWith("content://")) {
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(pathOrUri), "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
        }
        val f = File(pathOrUri)
        return if (f.exists() && f.isFile) f.length() else -1L
    }

    private fun openStream(context: Context, pathOrUri: String) =
        if (pathOrUri.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(pathOrUri))
        } else {
            val f = File(pathOrUri)
            if (f.exists() && f.isFile) FileInputStream(f) else null
        }

    private fun fetchRendererDescription(locationUrl: String, usn: String): DlnaRendererDevice? {
        return runCatching {
            val resp = LanHttpTransport.request(locationUrl, method = "GET", timeoutMs = 4000)
            if (!resp.isSuccessful) return null
            val xml = resp.bodyString()
            val friendlyName = extractXmlTag(xml, "friendlyName").ifBlank { "DLNA Speaker" }
            val avTransportSection = xml.substringAfter("AVTransport:1", "")
            val rawControl = extractXmlTag(avTransportSection.ifBlank { xml }, "controlURL")
            if (rawControl.isBlank()) return null

            val baseUri = URI(locationUrl)
            val resolvedControl = baseUri.resolve(rawControl).toString()
            DlnaRendererDevice(
                usn = usn,
                friendlyName = friendlyName,
                locationUrl = locationUrl,
                avTransportControlUrl = resolvedControl,
                hostIp = baseUri.host.orEmpty()
            )
        }.getOrNull()
    }

    private fun sendSoapAction(controlUrl: String, action: String, envelope: String): LanHttpResponse {
        val headers = mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPACTION" to "\"urn:schemas-upnp-org:service:AVTransport:1#$action\""
        )
        return LanHttpTransport.request(
            urlString = controlUrl,
            method = "POST",
            headers = headers,
            bodyBytes = envelope.toByteArray(Charsets.UTF_8),
            timeoutMs = 6000
        )
    }

    private fun buildSoapEnvelope(serviceType: String, action: String, innerXml: String): String =
        """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$serviceType">
      $innerXml
    </u:$action>
  </s:Body>
</s:Envelope>"""

    private fun buildDidlLiteMetadata(track: DownloadedTrack, streamUrl: String, mimeType: String): String =
        """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
  <item id="0" parentID="-1" restricted="1">
    <dc:title>${escapeXml(track.title)}</dc:title>
    <dc:creator>${escapeXml(track.artist)}</dc:creator>
    <upnp:artist>${escapeXml(track.artist)}</upnp:artist>
    <upnp:album>${escapeXml(track.album)}</upnp:album>
    <upnp:class>object.item.audioItem.musicTrack</upnp:class>
    <res protocolInfo="http-get:*:$mimeType:*">${escapeXml(streamUrl)}</res>
  </item>
</DIDL-Lite>"""

    private fun parseHeader(raw: String, key: String): String {
        val line = raw.lineSequence().firstOrNull { it.startsWith("$key:", ignoreCase = true) } ?: return ""
        return line.substringAfter(":").trim()
    }

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
    private val xmlTagRegexCache = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    private fun extractXmlTag(xml: String, tag: String): String {
        val regex = xmlTagRegexCache.computeIfAbsent(tag) { key ->
            val escaped = Regex.escape(key)
            Regex("<(?:[a-zA-Z0-9_]+:)?$escaped>([^<]+)</(?:[a-zA-Z0-9_]+:)?$escaped>", RegexOption.IGNORE_CASE)
        }
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun resolveMimeType(format: String): String = when (format.lowercase()) {
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "mp3" -> "audio/mpeg"
        "m4a", "alac", "aac" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        else -> "audio/flac"
    }

    private fun getLocalWifiIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }
}
