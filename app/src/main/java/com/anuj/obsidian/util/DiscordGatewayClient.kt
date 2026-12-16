package com.anuj.obsidian.util

import com.anuj.obsidian.data.remote.ObsidianHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

enum class DiscordGatewayState { DISCONNECTED, CONNECTING, CONNECTED, INVALID_TOKEN, ERROR }

/**
 * Minimal Discord Gateway client that mirrors Rich Presence directly using a user-supplied
 * token (op 3 PRESENCE_UPDATE). IDENTIFY requests no intents, so no guild events are received.
 */
class DiscordGatewayClient(
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(DiscordGatewayState.DISCONNECTED)
    val state: StateFlow<DiscordGatewayState> = _state.asStateFlow()

    private val httpClient: OkHttpClient by lazy {
        ObsidianHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private var activeToken: String = ""
    private var activeActivity: JSONObject? = null
    private var socket: WebSocket? = null
    private var open: Boolean = false
    private var ready: Boolean = false
    private var heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_MS
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var lastSequence: Int? = null
    private var awaitingAck: Boolean = false
    private var reconnectAttempts: Int = 0
    private var generation: Int = 0
    private var stopped: Boolean = true

    fun connect(token: String) {
        activeToken = token.trim()
        if (activeToken.isEmpty()) {
            disconnect()
            return
        }
        stopped = false
        reconnectAttempts = 0
        activeActivity = null
        openConnection()
    }

    fun disconnect() {
        stopped = true
        activeToken = ""
        activeActivity = null
        reconnectJob?.cancel()
        reconnectJob = null
        stopHeartbeat()
        generation++
        val ws = socket
        socket = null
        open = false
        ready = false
        if (ws != null) runCatching { ws.close(1000, "presence disabled") }
        _state.value = DiscordGatewayState.DISCONNECTED
    }

    /** Sets the current activity, or null to clear presence. Sent as soon as the gateway is ready. */
    fun updateActivity(activity: JSONObject?) {
        activeActivity = activity
        if (ready && open && !stopped) {
            send(buildPresenceFrame(activity))
        }
    }

    private fun openConnection() {
        if (stopped || activeToken.isEmpty()) return
        reconnectJob?.cancel()
        reconnectJob = null
        stopHeartbeat()
        generation++
        val myGeneration = generation
        val previous = socket
        socket = null
        open = false
        ready = false
        awaitingAck = false
        lastSequence = null
        if (previous != null) runCatching { previous.cancel() }
        _state.value = DiscordGatewayState.CONNECTING

        val request = Request.Builder().url(GATEWAY_URL).build()
        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (myGeneration != generation) return@launch
                    socket = webSocket
                    open = true
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch {
                    if (myGeneration == generation) handleFrame(text)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch {
                    if (myGeneration == generation) handleDisconnect(code)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    if (myGeneration == generation) handleDisconnect(response?.code ?: 0)
                }
            }
        })
        socket = ws
    }

    private fun handleFrame(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (json.has("s") && !json.isNull("s")) {
            val seq = json.optInt("s", -1)
            if (seq >= 0) lastSequence = seq
        }
        when (json.optInt("op", -1)) {
            OP_HELLO -> {
                heartbeatIntervalMs = json.optJSONObject("d")
                    ?.optLong("heartbeat_interval", DEFAULT_HEARTBEAT_MS)
                    ?.coerceAtLeast(10_000L) ?: DEFAULT_HEARTBEAT_MS
                startHeartbeat()
                sendIdentify()
            }
            OP_HEARTBEAT_ACK -> awaitingAck = false
            OP_HEARTBEAT -> sendHeartbeat()
            OP_RECONNECT -> handleDisconnect(4000)
            OP_INVALID_SESSION -> handleDisconnect(4000)
            OP_DISPATCH -> if (json.optString("t") == "READY") {
                ready = true
                reconnectAttempts = 0
                _state.value = DiscordGatewayState.CONNECTED
                send(buildPresenceFrame(activeActivity))
            }
        }
    }

    private fun handleDisconnect(code: Int) {
        stopHeartbeat()
        generation++
        val ws = socket
        socket = null
        open = false
        ready = false
        awaitingAck = false
        if (ws != null && code != 4004 && code !in 4010..4014) {
            runCatching { ws.close(1000, null) }
        }
        if (stopped) return
        when {
            code == 4004 -> {
                stopped = true
                _state.value = DiscordGatewayState.INVALID_TOKEN
                return
            }
            code in 4010..4014 -> {
                stopped = true
                _state.value = DiscordGatewayState.ERROR
                return
            }
        }
        _state.value = DiscordGatewayState.ERROR
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (stopped || reconnectJob?.isActive == true) return
        reconnectAttempts++
        val exp = min(reconnectAttempts - 1, 8)
        val base = min(MAX_RECONNECT_DELAY_MS, 1000L shl exp)
        val delayMs = base + (base * 0.2 * Random.nextDouble()).toLong()
        reconnectJob = scope.launch {
            delay(delayMs)
            reconnectJob = null
            if (!stopped) openConnection()
        }
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        val interval = heartbeatIntervalMs
        heartbeatJob = scope.launch {
            delay((interval * Random.nextDouble()).toLong().coerceAtLeast(500L))
            while (isActive && open && !stopped) {
                if (awaitingAck) {
                    handleDisconnect(4000)
                    return@launch
                }
                sendHeartbeat()
                delay(interval)
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun sendHeartbeat() {
        val frame = JSONObject().put("op", OP_HEARTBEAT).apply {
            val seq = lastSequence
            if (seq != null) put("d", seq) else put("d", JSONObject.NULL)
        }.toString()
        if (send(frame)) awaitingAck = true
    }

    private fun sendIdentify() {
        val properties = JSONObject()
            .put("os", "android")
            .put("browser", "Auvelis")
            .put("device", "Auvelis")
        val data = JSONObject()
            .put("token", activeToken)
            .put("intents", 0)
            .put("properties", properties)
            .put("compress", false)
        send(JSONObject().put("op", OP_IDENTIFY).put("d", data).toString())
    }

    private fun buildPresenceFrame(activity: JSONObject?): String {
        val activities = JSONArray()
        if (activity != null) activities.put(activity)
        val data = JSONObject()
            .put("since", 0)
            .put("activities", activities)
            .put("status", "online")
            .put("afk", false)
        return JSONObject().put("op", OP_PRESENCE_UPDATE).put("d", data).toString()
    }

    private fun send(frame: String): Boolean {
        val ws = socket ?: return false
        if (!open || stopped) return false
        return runCatching { ws.send(frame) }.getOrDefault(false)
    }

    companion object {
        private const val GATEWAY_URL = "wss://gateway.discord.gg/?v=10&encoding=json"
        private const val DEFAULT_HEARTBEAT_MS = 41_250L
        private const val MAX_RECONNECT_DELAY_MS = 300_000L
        private const val OP_DISPATCH = 0
        private const val OP_HEARTBEAT = 1
        private const val OP_IDENTIFY = 2
        private const val OP_PRESENCE_UPDATE = 3
        private const val OP_RECONNECT = 7
        private const val OP_INVALID_SESSION = 9
        private const val OP_HELLO = 10
        private const val OP_HEARTBEAT_ACK = 11
    }
}
