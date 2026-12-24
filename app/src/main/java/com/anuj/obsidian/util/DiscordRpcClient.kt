package com.anuj.obsidian.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID

/** Connection state of the tokenless Discord Rich Presence bridge. */
enum class DiscordRpcState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    NOT_INSTALLED,
    UNAVAILABLE,
    ERROR
}

/**
 * Rich Presence through the installed Discord app's own RPC service, the binder interface Discord's
 * Social SDK uses on Android. No user token, account linking or SDK binary is involved: this binds
 * the Discord app, performs its handshake and sends Discord RPC frames to it.
 */
class DiscordRpcClient(
    context: Context,
    private val applicationId: Long = APPLICATION_ID
) {
    private val app = context.applicationContext
    private val _state = MutableStateFlow(DiscordRpcState.DISCONNECTED)
    val state: StateFlow<DiscordRpcState> = _state.asStateFlow()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile
    private var shutdown = false
    private var bound = false
    private var connection: IBinder? = null
    private var callback: Callback? = null
    private var ready = false
    private var wanted: JSONObject? = null
    private var failures = 0
    private var retry: Runnable? = null
    private var connectTimeout: Runnable? = null

    /** Opens the Discord connection ahead of the first activity so updates go out immediately. */
    fun warmUp() {
        post {
            if (!bound && !ready && retry == null) connect()
        }
    }

    /** Shows [activity] from now on, connecting when needed; null clears it. */
    fun update(activity: JSONObject?) {
        post {
            wanted = activity
            if (activity == null) {
                cancelRetry()
                if (ready) sendFrame(null)
                if (!bound && !ready) _state.value = DiscordRpcState.DISCONNECTED
                return@post
            }
            if (retry != null) {
                // Backoff is already scheduled and will pick up the latest `wanted`.
                // Cancelling it here would let lyric-driven updates defeat the backoff
                // entirely during an outage.
                return@post
            }
            connect()
            sendFrame(activity)
        }
    }

    /** Clears the presence and releases the Discord app; a later [update] may reconnect. */
    fun disconnect() {
        val h = handler ?: return
        h.post {
            wanted = null
            cancelRetry()
            if (ready) sendFrame(null)
            drop(disconnect = true)
            failures = 0
            _state.value = DiscordRpcState.DISCONNECTED
        }
    }

    /** Terminal teardown; no further work is scheduled after this call. */
    fun shutdown() {
        shutdown = true
        val h = handler ?: return
        h.post {
            wanted = null
            cancelRetry()
            if (ready) sendFrame(null)
            drop(disconnect = true)
            thread?.quitSafely()
        }
    }

    private fun ensureHandler(): Handler {
        handler?.let { return it }
        val t = HandlerThread("discord-rpc").apply { start() }
        thread = t
        return Handler(t.looper).also { handler = it }
    }

    private fun post(block: () -> Unit) {
        if (shutdown) return
        ensureHandler().post {
            if (shutdown) return@post
            runCatching(block).onFailure { Log.w(TAG, "Discord RPC step failed", it) }
        }
    }

    private fun connect() {
        if (bound) return
        _state.value = DiscordRpcState.CONNECTING
        val implicitIntent = Intent(SERVICE_DESCRIPTOR).setPackage(DISCORD_PACKAGE)
        // Explicit binding resolves on every Android version; some ROMs fail to match the
        // package-scoped implicit service intent even though the service is exported.
        val explicitIntent = runCatching {
            app.packageManager.queryIntentServices(implicitIntent, 0)
                .firstOrNull()?.serviceInfo
                ?.let { Intent(SERVICE_DESCRIPTOR).setComponent(ComponentName(it.packageName, it.name)) }
        }.getOrNull()
        val intents = if (explicitIntent != null) listOf(explicitIntent, implicitIntent) else listOf(implicitIntent)
        bound = intents.any { intent ->
            runCatching { app.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE) }
                .onFailure { Log.w(TAG, "Binding Discord failed", it) }
                .getOrDefault(false)
        }
        if (!bound) {
            val installed = runCatching { app.packageManager.getPackageInfo(DISCORD_PACKAGE, 0) }.isSuccess
            fail(if (installed) DiscordRpcState.UNAVAILABLE else DiscordRpcState.NOT_INSTALLED, persistent = true)
            return
        }
        armConnectTimeout()
    }

    /**
     * A bind can be accepted while the Discord process is only started later (background
     * service-start throttling on older Android), leaving the client waiting forever.
     * Time out and retry instead of staying stuck in CONNECTING.
     */
    private fun armConnectTimeout() {
        cancelConnectTimeout()
        val timeout = Runnable {
            connectTimeout = null
            if (bound && !ready) {
                Log.w(TAG, "Discord RPC connect timed out")
                fail(DiscordRpcState.ERROR, persistent = false)
            }
        }
        connectTimeout = timeout
        ensureHandler().postDelayed(timeout, CONNECT_TIMEOUT_MS)
    }

    private fun cancelConnectTimeout() {
        connectTimeout?.let { handler?.removeCallbacks(it) }
        connectTimeout = null
    }

    private fun handshake(service: IBinder) {
        val cb = Callback()
        callback = cb
        ready = false
        val conn = runCatching {
            transact(service, SERVICE_DESCRIPTOR, TRANSACT_CONNECT, read = { readStrongBinder() }) {
                writeLong(applicationId)
                writeString(RPC_VERSION)
                writeStrongBinder(cb)
            }
        }.onFailure { Log.w(TAG, "Discord handshake failed", it) }.getOrNull()
        if (conn == null) {
            Log.w(TAG, "Discord rejected the handshake")
            fail(DiscordRpcState.UNAVAILABLE, persistent = true)
            return
        }
        connection = conn
    }

    private fun sendFrame(activity: JSONObject?) {
        if (!ready) return
        val conn = connection ?: return
        runCatching {
            transact<Unit>(conn, CONNECTION_DESCRIPTOR, TRANSACT_SEND_FRAME, read = {}) {
                writeString(buildDiscordRpcFrame(activity))
            }
        }.onFailure {
            Log.w(TAG, "Sending to Discord failed", it)
            fail(DiscordRpcState.ERROR, persistent = false)
        }
    }

    private fun onFrame(cb: Callback, raw: String) {
        if (cb !== callback) return
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when {
            message.optString("evt") == "READY" -> {
                Log.i(TAG, "Connected to the Discord app")
                ready = true
                failures = 0
                cancelConnectTimeout()
                _state.value = DiscordRpcState.CONNECTED
                wanted?.let { sendFrame(it) }
            }
            message.optString("evt") == "ERROR" -> {
                val data = message.optJSONObject("data")
                Log.w(TAG, "Discord refused presence: ${data?.optInt("code")} ${data?.optString("message")}")
            }
            message.optString("cmd") == "SET_ACTIVITY" -> Log.i(TAG, "Discord presence set")
            else -> Log.d(TAG, "Discord sent $raw")
        }
    }

    private fun onClose(cb: Callback, code: Int, reason: String?) {
        if (cb !== callback) return
        Log.i(TAG, "Discord closed presence: $code $reason")
        fail(DiscordRpcState.ERROR, persistent = isRejectedDiscordCloseCode(code))
    }

    /** Lets go of the connection and, while there is still a status to show, tries again later. */
    private fun fail(state: DiscordRpcState, persistent: Boolean) {
        drop(disconnect = false)
        _state.value = state
        if (shutdown || wanted == null || retry != null) return
        failures++
        val base = if (persistent) PERSISTENT_RETRY_MS else RETRY_MS
        val delay = (base shl (failures - 1).coerceAtMost(5)).coerceAtMost(MAX_RETRY_MS)
        val r = Runnable {
            retry = null
            if (!shutdown && wanted != null) connect()
        }
        retry = r
        ensureHandler().postDelayed(r, delay)
    }

    private fun drop(disconnect: Boolean) {
        cancelConnectTimeout()
        val conn = connection
        connection = null
        callback = null
        ready = false
        if (disconnect && conn != null) {
            runCatching { transact<Unit>(conn, CONNECTION_DESCRIPTOR, TRANSACT_DISCONNECT, read = {}) {} }
                .onFailure { Log.w(TAG, "Discord disconnect failed", it) }
        }
        if (bound) {
            runCatching { app.unbindService(serviceConnection) }
            bound = false
        }
    }

    private fun cancelRetry() {
        retry?.let { handler?.removeCallbacks(it) }
        retry = null
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) =
            post {
                Log.i(TAG, "Discord service connected: $name (${runCatching { service.interfaceDescriptor }.getOrNull()})")
                if (bound && connection == null) handshake(service)
            }

        override fun onServiceDisconnected(name: ComponentName) =
            post { if (bound) fail(DiscordRpcState.ERROR, persistent = false) }

        override fun onBindingDied(name: ComponentName) =
            post { if (bound) fail(DiscordRpcState.ERROR, persistent = false) }

        override fun onNullBinding(name: ComponentName) =
            post { if (bound) fail(DiscordRpcState.UNAVAILABLE, persistent = true) }
    }

    private inner class Callback : Binder() {
        init {
            attachInterface(null, CALLBACK_DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            TRANSACT_ON_FRAME -> {
                data.enforceInterface(CALLBACK_DESCRIPTOR)
                val frame = data.readString()
                reply?.writeNoException()
                if (frame != null) post { onFrame(this, frame) }
                true
            }
            TRANSACT_ON_CLOSE -> {
                data.enforceInterface(CALLBACK_DESCRIPTOR)
                val closeCode = data.readInt()
                val reason = data.readString()
                reply?.writeNoException()
                post { onClose(this, closeCode, reason) }
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    private fun <T> transact(
        binder: IBinder,
        descriptor: String,
        code: Int,
        read: Parcel.() -> T,
        write: Parcel.() -> Unit
    ): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            write(data)
            check(binder.transact(code, data, reply, 0)) { "Discord binder rejected transaction $code" }
            reply.readException()
            return read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    companion object {
        /**
         * Discord Application ID of Auvelis. The Developer Portal must have the Social SDK enabled
         * for this application. Presence stays hidden while this is 0.
         */
        val APPLICATION_ID: Long = 1583064206037749843L

        private const val TAG = "DiscordPresence"
        private const val DISCORD_PACKAGE = "com.discord"
        private const val SERVICE_DESCRIPTOR = "com.discord.socialsdk.rpc.IDiscordRpcService"
        private const val CONNECTION_DESCRIPTOR = "com.discord.socialsdk.rpc.IDiscordRpcConnection"
        private const val CALLBACK_DESCRIPTOR = "com.discord.socialsdk.rpc.IDiscordRpcCallback"
        private const val RPC_VERSION = "1"
        private const val TRANSACT_CONNECT = IBinder.FIRST_CALL_TRANSACTION
        private const val TRANSACT_SEND_FRAME = IBinder.FIRST_CALL_TRANSACTION
        private const val TRANSACT_DISCONNECT = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val TRANSACT_ON_FRAME = IBinder.FIRST_CALL_TRANSACTION
        private const val TRANSACT_ON_CLOSE = IBinder.FIRST_CALL_TRANSACTION + 1

        // RPC close codes for a bad client id, origin, token, version or encoding, and rate limiting
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val RETRY_MS = 15_000L
        private const val PERSISTENT_RETRY_MS = 60_000L
        private const val MAX_RETRY_MS = 2 * 60_000L
    }
}

/** A Discord RPC SET_ACTIVITY command; Android apps send pid 0, as the Social SDK does. */
internal fun buildDiscordRpcFrame(activity: JSONObject?): String = JSONObject()
    .put("cmd", "SET_ACTIVITY")
    .put("args", JSONObject().put("pid", 0).put("activity", activity ?: JSONObject.NULL))
    .put("nonce", UUID.randomUUID().toString())
    .toString()

/** Close codes Discord uses to refuse this client outright; retrying those needs a longer backoff. */
internal fun isRejectedDiscordCloseCode(code: Int): Boolean = code == 1003 || code in 4000..4005
