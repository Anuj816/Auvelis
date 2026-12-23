package com.anuj.obsidian.data.remote.partylink

import android.content.Context
import android.net.Uri
import android.os.Build
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

enum class PartyLinkRole {
    OFF,
    HOST,
    GUEST
}

data class PartyLinkRoomInfo(
    val hostId: String,
    val hostName: String,
    val hostIp: String,
    val httpPort: Int,
    val trackTitle: String,
    val trackArtist: String,
    val trackAlbum: String,
    val durationSec: Int,
    val positionMs: Long,
    val isPlaying: Boolean,
    val serverEpochMs: Long
    // No streamUrl: beacons are unauthenticated broadcast, so a room carries only the
    // host endpoint (hostIp/httpPort). The playable URL is built locally after the
    // guest authorizes with the host PIN (see joinRoom/authorizeGuest).
)

/**
 * Multi-Room Local Wi-Fi Sync Play ("Obsidian Party Link").
 *
 * LAN Security & Trust Model:
 * - Designed for trusted local Wi-Fi / personal hotspot networks. While hosting is active, devices on
 *   the same LAN subnet can discover the room beacon on UDP port 49452.
 * - The HTTP audio server binds strictly to the resolved local LAN IPv4 interface address (never 0.0.0.0
 *   across WAN/cellular interfaces), validates that connecting peers originate from a private RFC1918/loopback
 *   IPv4 address, and requires a per-session random `token` query parameter plus a host PIN (a random
 *   4-digit PIN is minted when hosting starts without one) before serving `/live-audio` or `/status`.
 * - UDP beacons carry NO token and NO PIN — only hostId, host endpoint, and track/position metadata.
 *   A guest joins by presenting the host PIN (entered by its user) to `/authorize` over unicast HTTP;
 *   the host returns the session token only to a correct PIN, and the guest then constructs its own
 *   `token`+`pin` stream URL for that exact endpoint. Beacons alone can never authorize playback, and
 *   sync is pinned to the hostId + IP:port the guest successfully authorized against in this session.
 * - Calling [stopPartyLink] immediately revokes the session token, closes the `ServerSocket`, UDP sockets,
 *   and all active client sockets, and cancels all discovery/beacon/sync coroutines.
 */
object ObsidianPartyLinkManager {
    private const val UDP_PORT = 49452
    private const val PIN_WINDOW_MS = 60_000L
    private const val PIN_MAX_FAILURES = 5
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianPartyLinkManager.io")
    )
    private val mainScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianPartyLinkManager.main")
    )

    private val _role = MutableStateFlow(PartyLinkRole.OFF)
    val role: StateFlow<PartyLinkRole> = _role.asStateFlow()

    private val _discoveredRooms = MutableStateFlow<List<PartyLinkRoomInfo>>(emptyList())
    val discoveredRooms: StateFlow<List<PartyLinkRoomInfo>> = _discoveredRooms.asStateFlow()

    private val _activeRoom = MutableStateFlow<PartyLinkRoomInfo?>(null)
    val activeRoom: StateFlow<PartyLinkRoomInfo?> = _activeRoom.asStateFlow()

    private val _syncStatus = MutableStateFlow("Party Link Standby")
    val syncStatus: StateFlow<String> = _syncStatus.asStateFlow()

    private val _driftMs = MutableStateFlow(0L)
    val driftMs: StateFlow<Long> = _driftMs.asStateFlow()

    private val _hostWebUrl = MutableStateFlow("")
    val hostWebUrl: StateFlow<String> = _hostWebUrl.asStateFlow()

    private val _hostPin = MutableStateFlow("")
    val hostPin: StateFlow<String> = _hostPin.asStateFlow()

    private val serverLock = Any()
    private var httpServerSocket: ServerSocket? = null
    @Volatile private var activeBeaconSocket: DatagramSocket? = null
    @Volatile private var activeListenerSocket: DatagramSocket? = null
    private val activeClientSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()
    private val serverRunning = AtomicBoolean(false)
    private var serverAcceptJob: Job? = null
    private var beaconJob: Job? = null
    private var listenerJob: Job? = null
    private var guestSyncJob: Job? = null
    private var joinJob: Job? = null
    private val peerSyncCoordinator = NodeMeshPeerSyncCoordinator()
    private val roomLastSeenEpochMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    @Volatile
    private var sessionStreamToken: String = generateSessionToken()

    // Guest authorization pin: set only after the host accepted this guest's PIN in this session.
    // Sync requires an exact hostId + IP:port match against these, so a spoofed beacon reusing the
    // hostId from a different endpoint cannot hijack playback.
    @Volatile private var authorizedGuestHostId: String = ""
    @Volatile private var authorizedGuestEndpoint: String = ""
    @Volatile private var authorizedGuestStreamUrl: String = ""

    private fun authorizedStreamUrlFor(room: PartyLinkRoomInfo): String? {
        if (_role.value != PartyLinkRole.GUEST) return null
        if (authorizedGuestHostId != room.hostId) return null
        if (authorizedGuestEndpoint != "${room.hostIp}:${room.httpPort}") return null
        return authorizedGuestStreamUrl.takeIf { it.isNotBlank() }
    }

    // /authorize PIN throttle: a 4-digit PIN over LAN is brute-forceable without it.
    private class PinAttempts(var count: Int, var windowStartMs: Long)
    private val pinAttemptsLock = Any()
    private val pinAttempts = LinkedHashMap<String, PinAttempts>()

    private fun isPinAttemptAllowed(remoteIp: String): Boolean = synchronized(pinAttemptsLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        val state = pinAttempts[remoteIp]
        state == null || now - state.windowStartMs > PIN_WINDOW_MS || state.count < PIN_MAX_FAILURES
    }

    private fun recordPinFailure(remoteIp: String) = synchronized(pinAttemptsLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        val state = pinAttempts[remoteIp]
        if (state == null || now - state.windowStartMs > PIN_WINDOW_MS) {
            // Bounded map: evict the oldest entry instead of growing forever.
            if (pinAttempts.size >= 64) pinAttempts.remove(pinAttempts.keys.first())
            pinAttempts[remoteIp] = PinAttempts(1, now)
        } else {
            state.count++
        }
    }

    private fun clearGuestAuthorization() {
        authorizedGuestHostId = ""
        authorizedGuestEndpoint = ""
        authorizedGuestStreamUrl = ""
    }

    private val secureRandom = java.security.SecureRandom()

    private fun generateSessionToken(): String {
        val bytes = ByteArray(12)
        java.security.SecureRandom().nextBytes(bytes)
        return com.anuj.obsidian.util.formatHexBytes(bytes)
    }

    fun setHostPin(pin: String) {
        val cleaned = pin.filter { it.isDigit() }.take(6)
        _hostPin.value = if (cleaned.length in 4..6) cleaned else ""
    }

    internal fun generateHostPin(random: java.security.SecureRandom = secureRandom): String =
        random.nextInt(10_000).toString().padStart(4, '0')

    /**
     * A hosted room is never open by default: if the host has not chosen a PIN, mint a random
     * 4-digit one for this session. It is exposed on [hostPin] for the UI and enforced by
     * [isAuthorizedPartyLinkRequest] on every stream/status request.
     */
    internal fun ensureHostPinForSession(): String {
        val existing = _hostPin.value
        if (existing.isNotBlank()) return existing
        return generateHostPin().also { _hostPin.value = it }
    }

    fun getActiveStreamEndpointUrl(): String {
        val base = _hostWebUrl.value
        if (base.isBlank()) return ""
        val pinSuffix = _hostPin.value.takeIf { it.isNotBlank() }?.let { "&pin=$it" }.orEmpty()
        return "$base/live-audio?token=$sessionStreamToken$pinSuffix"
    }

    fun startHosting(context: Context) {
        stopPartyLink()
        ensureHostPinForSession()
        val appCtx = context.applicationContext
        sessionStreamToken = generateSessionToken()
        val localIp = resolveLanIpv4Address() ?: "127.0.0.1"
        val port = ensureHttpStreamServer(appCtx, localIp)
        val url = "http://$localIp:$port"
        _hostWebUrl.value = url
        _role.value = PartyLinkRole.HOST
        _syncStatus.value = "Hosting LAN Party on $url"

        val hostId = "${Build.MODEL}_${localIp}"
        val hostName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

        beaconJob = scope.launch {
            runCatchingCancellable {
                DatagramSocket().use { socket ->
                    activeBeaconSocket = socket
                    socket.broadcast = true
                    val broadcastAddr = InetAddress.getByName("255.255.255.255")
                    while (isActive && _role.value == PartyLinkRole.HOST) {
                        val pm = ObsidianApplication.getPlayerManagerOrNull()
                        val track = pm?.getCurrentTrack()
                        if (pm != null && track != null) {
                            val now = System.currentTimeMillis()
                            val posMs = pm.getCurrentPositionMs().coerceAtLeast(0L)
                            val payload = buildBeaconPayload(
                                hostId = hostId,
                                hostName = hostName,
                                hostIp = localIp,
                                httpPort = port,
                                track = track,
                                positionMs = posMs,
                                isPlaying = pm.isPlaying() || pm.playWhenReady(),
                                serverEpochMs = now
                            ).toByteArray(Charsets.UTF_8)
                            val pkt = DatagramPacket(payload, payload.size, broadcastAddr, UDP_PORT)
                            runCatching { socket.send(pkt) }
                        }
                        delay(750L)
                    }
                }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "ObsidianPartyLinkManager.startHosting")
            }
        }
    }

    fun startDiscoveryAndGuestListener(context: Context) {
        if (_role.value == PartyLinkRole.HOST) return
        val appCtx = context.applicationContext
        listenerJob?.cancel()
        runCatching { activeListenerSocket?.close() }
        activeListenerSocket = null
        _syncStatus.value = "Scanning Wi-Fi LAN for Auvelis Party Link rooms..."
        listenerJob = scope.launch {
            runCatchingCancellable {
                DatagramSocket(null).use { socket ->
                    activeListenerSocket = socket
                    socket.reuseAddress = true
                    socket.bind(InetSocketAddress(UDP_PORT))
                    socket.soTimeout = 1500
                    val buf = ByteArray(4096)
                    val roomsMap = LinkedHashMap<String, PartyLinkRoomInfo>()
                    while (isActive && _role.value != PartyLinkRole.HOST) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            socket.receive(pkt)
                            val raw = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                            parseBeaconPayload(raw)?.let { room ->
                                val nowMs = System.currentTimeMillis()
                                roomLastSeenEpochMs[room.hostId] = nowMs
                                if (roomsMap.size >= 32 && !roomsMap.containsKey(room.hostId)) {
                                    roomsMap.keys.firstOrNull()?.let {
                                        roomsMap.remove(it)
                                        roomLastSeenEpochMs.remove(it)
                                    }
                                }
                                roomsMap[room.hostId] = room
                                _discoveredRooms.value = roomsMap.values.toList()
                                val currentJoined = _activeRoom.value
                                // Only an authorized endpoint may drive sync: a beacon reusing the
                                // joined hostId from a different IP:port is ignored for playback.
                                if (_role.value == PartyLinkRole.GUEST && currentJoined != null && currentJoined.hostId == room.hostId &&
                                    authorizedStreamUrlFor(room) != null
                                ) {
                                    _activeRoom.value = room
                                    synchronizeGuestToHostFrame(appCtx, room)
                                }
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            // Prune stale unreachable peers and surface peer timeout gracefully if joined host stops responding
                            val nowMs = System.currentTimeMillis()
                            val staleIds = roomsMap.keys.filter { id ->
                                peerSyncCoordinator.isPeerTimedOut(roomLastSeenEpochMs[id] ?: 0L, nowMs)
                            }
                            if (staleIds.isNotEmpty()) {
                                staleIds.forEach { id ->
                                    roomsMap.remove(id)
                                    roomLastSeenEpochMs.remove(id)
                                }
                                _discoveredRooms.value = roomsMap.values.toList()
                                val joined = _activeRoom.value
                                if (_role.value == PartyLinkRole.GUEST && joined != null && joined.hostId in staleIds) {
                                    _syncStatus.value = "Peer timeout — ${joined.hostName} unreachable"
                                    // Stop phase-locking: the host is gone, so restore normal speed.
                                    runCatching { ObsidianApplication.getPlayerManagerOrNull()?.setPlaybackSpeed(1.0f) }
                                }
                            }
                        }
                    }
                }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "ObsidianPartyLinkManager.startDiscovery")
            }
        }
    }

    private fun probePeerConnectivity(room: PartyLinkRoomInfo, timeoutMs: Int): Boolean {
        if (!isSafeLanIpv4(room.hostIp)) return false
        return runCatching {
            java.net.Socket().use { sock ->
                sock.connect(InetSocketAddress(room.hostIp, room.httpPort), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Unicast authorization: presents the user-entered PIN to the host's `/authorize` endpoint and
     * returns the session token only if the host accepts it (HTTP 200). Room endpoint here comes
     * from a validated beacon (private IP + port) and the join is re-verified before any playback.
     */
    private fun authorizeGuest(room: PartyLinkRoomInfo, pin: String): String? {
        if (!isSafeLanIpv4(room.hostIp)) return null
        return runCatching {
            val conn = (java.net.URL("http://${room.hostIp}:${room.httpPort}/authorize?pin=$pin")
                .openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
            }
            try {
                if (conn.responseCode != 200) return null
                val body = conn.inputStream.use { ins ->
                    val buf = ByteArray(4096)
                    val n = ins.read(buf)
                    if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                }
                JSONObject(body).optString("token", "").takeIf { it.isNotBlank() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun joinRoom(context: Context, room: PartyLinkRoomInfo, pin: String) {
        val guestPin = pin.filter { it.isDigit() }.take(6)
        if (guestPin.length !in 4..6) {
            _syncStatus.value = "Enter the 4-6 digit Room PIN shown by the host"
            return
        }
        if (peerSyncCoordinator.isSyncInFlight(room.hostId)) return
        clearGuestAuthorization()
        val appCtx = context.applicationContext
        _role.value = PartyLinkRole.GUEST
        _activeRoom.value = room
        roomLastSeenEpochMs[room.hostId] = System.currentTimeMillis()
        _syncStatus.value = "Connecting to ${room.hostName}..."
        startDiscoveryAndGuestListener(appCtx)
        joinJob?.cancel()
        joinJob = scope.launch {
            when (val res = peerSyncCoordinator.syncPeer(room.hostId) {
                probePeerConnectivity(room, NodeMeshPeerSyncCoordinator.DEFAULT_CONNECT_TIMEOUT_MS.toInt())
            }) {
                is NodeMeshPeerSyncCoordinator.PeerSyncResult.Synced -> {
                    // Disconnect may have happened while the probe was in flight.
                    if (_role.value != PartyLinkRole.GUEST || _activeRoom.value?.hostId != room.hostId) return@launch
                    val token = authorizeGuest(room, guestPin)
                    // Disconnect/PIN-change may have happened while authorization was in flight.
                    if (_role.value != PartyLinkRole.GUEST || _activeRoom.value?.hostId != room.hostId) return@launch
                    if (token == null) {
                        clearGuestAuthorization()
                        _syncStatus.value = "Incorrect Room PIN for ${room.hostName} — re-enter the PIN and tap Join"
                        return@launch
                    }
                    // Pin authorization to this exact endpoint and build the playable URL locally
                    // from the token the host just issued for our PIN — never from a beacon.
                    authorizedGuestHostId = room.hostId
                    authorizedGuestEndpoint = "${room.hostIp}:${room.httpPort}"
                    authorizedGuestStreamUrl =
                        "http://${room.hostIp}:${room.httpPort}/live-audio?token=$token&pin=$guestPin"
                    _syncStatus.value = "Joined ${room.hostName} • Syncing to ${room.trackTitle}"
                    synchronizeGuestToHostFrame(appCtx, room)
                }
                is NodeMeshPeerSyncCoordinator.PeerSyncResult.DuplicateIgnored -> Unit
                is NodeMeshPeerSyncCoordinator.PeerSyncResult.Failed -> {
                    _syncStatus.value = "Peer timeout — ${room.hostName} unreachable"
                }
            }
        }
    }

    fun stopPartyLink() {
        serverRunning.set(false)
        clearGuestAuthorization()
        sessionStreamToken = generateSessionToken()
        beaconJob?.cancel()
        beaconJob = null
        listenerJob?.cancel()
        listenerJob = null
        guestSyncJob?.cancel()
        guestSyncJob = null
        joinJob?.cancel()
        joinJob = null
        serverAcceptJob?.cancel()
        serverAcceptJob = null
        runCatching { activeBeaconSocket?.close() }
        activeBeaconSocket = null
        runCatching { activeListenerSocket?.close() }
        activeListenerSocket = null
        synchronized(serverLock) {
            runCatching { httpServerSocket?.close() }
            httpServerSocket = null
        }
        val clientsSnapshot = activeClientSockets.toList()
        activeClientSockets.clear()
        for (client in clientsSnapshot) {
            runCatching { client.close() }
        }
        if (_role.value == PartyLinkRole.GUEST) {
            runCatching { ObsidianApplication.getPlayerManagerOrNull()?.setPlaybackSpeed(1.0f) }
        }
        _role.value = PartyLinkRole.OFF
        _activeRoom.value = null
        _hostWebUrl.value = ""
        _driftMs.value = 0L
        _syncStatus.value = "Party Link Standby"
    }

    @Suppress("UNUSED_PARAMETER")
    private fun synchronizeGuestToHostFrame(context: Context, room: PartyLinkRoomInfo) {
        if (_role.value != PartyLinkRole.GUEST || _activeRoom.value?.hostId != room.hostId) return
        // Never play a beacon-supplied URL: only the locally constructed URL from a successful
        // PIN authorization against this exact hostId + IP:port in this session.
        val streamUrl = authorizedStreamUrlFor(room) ?: return
        val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return
        val cur = pm.getCurrentTrack()
        val networkTransitEstimateMs = 18L
        val targetPosMs = if (room.isPlaying) {
            val elapsedSinceBeacon = (System.currentTimeMillis() - room.serverEpochMs).coerceIn(0L, 1200L)
            room.positionMs + elapsedSinceBeacon + networkTransitEstimateMs
        } else {
            room.positionMs
        }

        if (cur == null || cur.localFilePath != streamUrl || cur.title != room.trackTitle) {
            val remoteTrack = DownloadedTrack(
                id = DownloadedTrack.generatePseudoId(room.trackTitle, room.trackArtist, room.hostId),
                title = room.trackTitle,
                artist = room.trackArtist,
                album = room.trackAlbum.ifBlank { "Party Link (${room.hostName})" },
                durationSeconds = room.durationSec.coerceAtLeast(1),
                format = "LAN SYNC",
                localFilePath = streamUrl,
                providerSource = "PartyLink"
            )
            guestSyncJob?.cancel()
            guestSyncJob = mainScope.launch {
                pm.playTrack(remoteTrack)
                delay(280L)
                if (_role.value != PartyLinkRole.GUEST || _activeRoom.value?.hostId != room.hostId ||
                    authorizedStreamUrlFor(room) != streamUrl
                ) return@launch
                pm.seekTo(targetPosMs / 1000f, isScrubbing = false)
                if (!room.isPlaying) pm.pause()
            }
            return
        }

        val localPosMs = pm.getCurrentPositionMs()
        val drift = targetPosMs - localPosMs
        _driftMs.value = drift

        guestSyncJob?.cancel()
        guestSyncJob = mainScope.launch {
            if (_role.value != PartyLinkRole.GUEST || _activeRoom.value?.hostId != room.hostId ||
                authorizedStreamUrlFor(room) != streamUrl
            ) return@launch
            if (room.isPlaying && !pm.isPlaying()) {
                pm.play()
            } else if (!room.isPlaying && pm.isPlaying()) {
                pm.pause()
            }

            val absDrift = abs(drift)
            when {
                absDrift > 220L -> {
                    pm.setPlaybackSpeed(1.0f)
                    pm.seekTo(targetPosMs / 1000f, isScrubbing = false)
                    _syncStatus.value = "Re-locked frame (${drift}ms)"
                }
                absDrift in 25L..220L && room.isPlaying -> {
                    val nudge = if (drift > 0) 1.015f else 0.985f
                    pm.setPlaybackSpeed(nudge)
                    _syncStatus.value = "Phase-locking (${drift}ms drift)"
                }
                else -> {
                    if (pm.getPlaybackSpeed() != 1.0f) {
                        pm.setPlaybackSpeed(1.0f)
                    }
                    _syncStatus.value = "SYNC LOCKED • ${absDrift}ms DRIFT"
                }
            }
        }
    }

    fun buildBeaconPayload(
        hostId: String,
        hostName: String,
        hostIp: String,
        httpPort: Int,
        track: DownloadedTrack,
        positionMs: Long,
        isPlaying: Boolean,
        serverEpochMs: Long
    ): String {
        // Broadcast to the whole LAN: routing/session metadata only, never credentials.
        return JSONObject().apply {
            put("protocol", "OBSIDIAN_PARTY_V1")
            put("hostId", hostId)
            put("hostName", hostName)
            put("hostIp", hostIp)
            put("httpPort", httpPort)
            put("trackTitle", track.title)
            put("trackArtist", track.artist)
            put("trackAlbum", track.album)
            put("durationSec", track.durationSeconds)
            put("positionMs", positionMs)
            put("isPlaying", isPlaying)
            put("serverEpochMs", serverEpochMs)
        }.toString()
    }

    private fun isSafeLanIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return false
            if (v !in 0..255) return false
            octets[i] = v
        }
        return when {
            octets[0] == 127 && octets[1] == 0 && octets[2] == 0 && octets[3] == 1 -> true
            octets[0] == 10 -> true
            octets[0] == 192 && octets[1] == 168 -> true
            octets[0] == 172 && octets[1] in 16..31 -> true
            else -> false
        }
    }

    fun parseBeaconPayload(rawJson: String): PartyLinkRoomInfo? {
        return runCatching {
            val obj = JSONObject(rawJson)
            if (obj.optString("protocol") != "OBSIDIAN_PARTY_V1") return null
            val hostIp = obj.optString("hostIp").trim()
            val httpPort = obj.optInt("httpPort", 49453).coerceIn(1024, 65535)
            if (!isSafeLanIpv4(hostIp)) return null
            // Any "streamUrl" a beacon carries (e.g. from an old build) is ignored outright:
            // the playable URL is built locally only after PIN authorization via /authorize.
            val hostId = obj.optString("hostId", "").trim().take(128)
            if (hostId.isBlank()) return null
            PartyLinkRoomInfo(
                hostId = hostId,
                hostName = obj.optString("hostName", "Auvelis Host").take(96),
                hostIp = hostIp,
                httpPort = httpPort,
                trackTitle = obj.optString("trackTitle", "Unknown Track").take(200),
                trackArtist = obj.optString("trackArtist", "Unknown Artist").take(160),
                trackAlbum = obj.optString("trackAlbum", "").take(160),
                durationSec = obj.optInt("durationSec", 0).coerceAtLeast(0),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                isPlaying = obj.optBoolean("isPlaying", false),
                serverEpochMs = obj.optLong("serverEpochMs", System.currentTimeMillis())
            )
        }.getOrNull()
    }

    private fun ensureHttpStreamServer(context: Context, bindLanIp: String): Int {
        synchronized(serverLock) {
            val existing = httpServerSocket
            if (serverRunning.get() && existing != null && !existing.isClosed) {
                return existing.localPort
            }
            val appCtx = context.applicationContext
            return try {
                val bindAddr = runCatching {
                    if (isSafeLanIpv4(bindLanIp)) InetAddress.getByName(bindLanIp) else InetAddress.getByName("127.0.0.1")
                }.getOrNull()
                val ss = if (bindAddr != null) ServerSocket(0, 16, bindAddr) else ServerSocket(0)
                httpServerSocket = ss
                serverRunning.set(true)
                val port = ss.localPort
                serverAcceptJob?.cancel()
                serverAcceptJob = scope.launch {
                    while (isActive && serverRunning.get() && !ss.isClosed) {
                        val client = runCatching { ss.accept() }.getOrNull() ?: break
                        if (!serverRunning.get()) {
                            runCatching { client.close() }
                            break
                        }
                        activeClientSockets.add(client)
                        scope.launch {
                            try {
                                handleHttpClient(appCtx, client)
                            } finally {
                                activeClientSockets.remove(client)
                                runCatching { client.close() }
                            }
                        }
                    }
                }
                port
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "ObsidianPartyLinkManager.ensureHttpStreamServer")
                49453
            }
        }
    }

    internal fun isAuthorizedPartyLinkRequest(
        requestLine: String,
        expectedToken: String = sessionStreamToken,
        requiredPin: String = _hostPin.value
    ): Boolean {
        val targetPath = requestLine.split(' ').getOrNull(1).orEmpty()
        if (targetPath.isBlank()) return false
        val query = targetPath.substringAfter('?', "")
        if (expectedToken.isNotBlank()) {
            val tokenMatch = query.split('&').any { it == "token=$expectedToken" }
            if (!tokenMatch) return false
        }
        if (requiredPin.isNotBlank()) {
            val pinMatch = query.split('&').any { it == "pin=$requiredPin" }
            if (!pinMatch) return false
        }
        return true
    }

    private fun handleHttpClient(context: Context, socket: java.net.Socket) {
        socket.use { client ->
            runCatching {
                val remoteIp = client.inetAddress?.hostAddress.orEmpty()
                if (remoteIp.isNotBlank() && !isSafeLanIpv4(remoteIp)) {
                    return
                }
                client.soTimeout = 10_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                // Bounded line reads: an unauthenticated peer must not be able to exhaust
                // memory with one endless line (the socket timeout bounds time, not size).
                fun readBoundedLine(maxChars: Int = 8192): String? {
                    val sb = StringBuilder()
                    while (true) {
                        val c = reader.read()
                        if (c == -1) return if (sb.isEmpty()) null else sb.toString()
                        if (c == '\n'.code) return sb.toString().trimEnd('\r')
                        sb.append(c.toChar())
                        if (sb.length > maxChars) return null
                    }
                }
                val reqLine = readBoundedLine() ?: return
                var rangeStart = 0L
                var headerCount = 0
                while (headerCount < 48) {
                    val h = readBoundedLine()
                    if (h.isNullOrBlank()) break
                    headerCount++
                    if (h.startsWith("Range:", ignoreCase = true) && h.contains("bytes=")) {
                        rangeStart = (h.substringAfter("bytes=").substringBefore("-").trim().toLongOrNull() ?: 0L).coerceAtLeast(0L)
                    }
                }
                val out = client.getOutputStream()
                // Join handshake: a guest presenting the correct host PIN receives the session
                // token (unicast, in response to its own request — never broadcast). /live-audio
                // and /status below still require token+PIN via isAuthorizedPartyLinkRequest.
                val targetPath = reqLine.split(' ').getOrNull(1).orEmpty()
                if (targetPath.substringBefore('?') == "/authorize") {
                    val attemptIp = remoteIp.ifBlank { "unknown" }
                    if (!isPinAttemptAllowed(attemptIp)) {
                        out.write("HTTP/1.1 429 Too Many Requests\r\nRetry-After: 60\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        return
                    }
                    val requiredPin = _hostPin.value
                    val query = targetPath.substringAfter('?', "")
                    val pinOk = requiredPin.isNotBlank() &&
                        query.split('&').any { it == "pin=$requiredPin" }
                    if (!pinOk) {
                        recordPinFailure(attemptIp)
                        out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        return
                    }
                    synchronized(pinAttemptsLock) { pinAttempts.remove(attemptIp) }
                    val json = JSONObject().apply { put("token", sessionStreamToken) }
                        .toString().toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray())
                    out.write(json)
                    out.flush()
                    return
                }
                if (!isAuthorizedPartyLinkRequest(reqLine)) {
                    val forbidden = "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    out.write(forbidden.toByteArray())
                    out.flush()
                    return
                }
                val pm = ObsidianApplication.getPlayerManagerOrNull()
                val cur = pm?.getCurrentTrack()
                if (reqLine.contains("/status")) {
                    val json = JSONObject().apply {
                        put("title", cur?.title ?: "Idle")
                        put("artist", cur?.artist ?: "")
                        put("positionMs", pm?.getCurrentPositionMs() ?: 0L)
                        put("isPlaying", pm?.isPlaying() == true)
                    }.toString().toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\n\r\n"
                    out.write(hdr.toByteArray())
                    out.write(json)
                    out.flush()
                    return
                }

                // Stream current track audio with byte-range support
                val path = cur?.localFilePath.orEmpty()
                if (path.startsWith("content://")) {
                    val uri = Uri.parse(path)
                    val totalLen = runCatching {
                        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                    }.getOrNull()?.takeIf { it > 0L } ?: -1L
                    val stream = context.contentResolver.openInputStream(uri)
                    if (stream == null) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        return
                    }
                    stream.use { ins ->
                        val hdr = if (totalLen > 0L) {
                            val safeStart = rangeStart.coerceIn(0L, totalLen - 1L)
                            if (safeStart > 0L) skipFully(ins, safeStart)
                            val rem = (totalLen - safeStart).coerceAtLeast(0L)
                            val isPartial = rangeStart > 0L
                            val status = if (isPartial) "206 Partial Content" else "200 OK"
                            buildString {
                                append("HTTP/1.1 $status\r\n")
                                append("Content-Type: audio/flac\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                if (isPartial) {
                                    append("Content-Range: bytes $safeStart-${totalLen - 1L}/$totalLen\r\n")
                                }
                                append("Content-Length: $rem\r\nConnection: close\r\n\r\n")
                            }
                        } else {
                            // Length unknown: serve unskipped full stream with 200 OK so byte offsets never mismatch
                            "HTTP/1.1 200 OK\r\nContent-Type: audio/flac\r\nAccept-Ranges: none\r\nConnection: close\r\n\r\n"
                        }
                        out.write(hdr.toByteArray())
                        val buf = ByteArray(16384)
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                        out.flush()
                    }
                } else {
                    val clean = path.removePrefix("file://")
                    val file = File(clean)
                    if (clean.isNotBlank() && file.exists() && file.isFile && file.length() > 0L) {
                        val total = file.length()
                        val safeStart = rangeStart.coerceIn(0L, total - 1L)
                        val rem = (total - safeStart).coerceAtLeast(0L)
                        val isPartial = rangeStart > 0L
                        val status = if (isPartial) "206 Partial Content" else "200 OK"
                        val hdr = buildString {
                            append("HTTP/1.1 $status\r\n")
                            append("Content-Type: audio/flac\r\n")
                            append("Accept-Ranges: bytes\r\n")
                            if (isPartial) {
                                append("Content-Range: bytes $safeStart-${total - 1L}/$total\r\n")
                            }
                            append("Content-Length: $rem\r\nConnection: close\r\n\r\n")
                        }
                        out.write(hdr.toByteArray())
                        FileInputStream(file).use { fis ->
                            if (safeStart > 0L) {
                                runCatching { fis.channel.position(safeStart) }.onFailure { skipFully(fis, safeStart) }
                            }
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = fis.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                            }
                        }
                        out.flush()
                    } else {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                    }
                }
            }
        }
    }

    private fun skipFully(input: java.io.InputStream, bytesToSkip: Long) {
        var skipped = 0L
        while (skipped < bytesToSkip) {
            val s = input.skip(bytesToSkip - skipped)
            if (s <= 0L) {
                if (input.read() == -1) break
                skipped++
            } else {
                skipped += s
            }
        }
    }

    fun resolveLanIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isSafeLanIpv4(ip)) {
                            return ip
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }
}
