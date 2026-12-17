package com.anuj.obsidian.util

import android.content.Context
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Mirrors Auvelis playback into Discord Rich Presence through the installed Discord app's own RPC
 * service, so no user token is needed.
 *
 * Connects only when the setting is enabled and a Discord Application ID is configured. Presence is
 * pushed on track / play-pause / 5-second progress bucket changes, cleared when playback stops, and
 * the connection is torn down when the setting is disabled or the ViewModel is cleared.
 */
class DiscordRichPresenceManager(
    context: Context,
    scope: CoroutineScope,
    enabledFlow: Flow<Boolean>,
    private val currentTrackProvider: () -> DownloadedTrack?,
    private val isPlayingProvider: () -> Boolean,
    private val positionSecondsProvider: () -> Float,
    private val durationSecondsProvider: () -> Int
) {
    private val rpc = DiscordRpcClient(context)
    val connectionState: StateFlow<DiscordRpcState> = rpc.state

    private val _presence = MutableStateFlow<DiscordPresencePayload?>(null)
    val presence: StateFlow<DiscordPresencePayload?> = _presence.asStateFlow()

    @Volatile
    private var active: Boolean = false
    private var hasPayload: Boolean = false
    private var lastTrackId: Long = Long.MIN_VALUE
    private var lastPlaying: Boolean = false
    private var lastBucket: Int = Int.MIN_VALUE

    init {
        scope.launch {
            try {
                enabledFlow.distinctUntilChanged().collect { enabled ->
                    resetCache()
                    val usable = enabled && DiscordRpcClient.APPLICATION_ID > 0L
                    active = usable
                    if (usable) {
                        refresh()
                    } else {
                        rpc.disconnect()
                        _presence.value = null
                    }
                }
            } finally {
                rpc.disconnect()
            }
        }
    }

    /** Recomputes the payload from the current playback state, if it changed meaningfully. */
    fun refresh() {
        if (!active) {
            clear()
            return
        }
        val track = currentTrackProvider()
        if (track == null) {
            clear()
            return
        }
        val playing = isPlayingProvider()
        val position = positionSecondsProvider().coerceAtLeast(0f)
        val duration = durationSecondsProvider()

        val bucket = (position / 5f).toInt()
        if (hasPayload && track.id == lastTrackId && playing == lastPlaying && bucket == lastBucket) return
        hasPayload = true
        lastTrackId = track.id
        lastPlaying = playing
        lastBucket = bucket

        val startMs = System.currentTimeMillis() - (position * 1000f).toLong()
        val payload = DiscordPresencePayload(
            state = if (playing) "Playing ${track.title}" else "Paused on ${track.title}",
            details = listOf(track.artist, track.album).filter { it.isNotBlank() }
                .joinToString(" • ").ifBlank { "Unknown Artist" },
            trackId = track.id,
            startTimestampMs = startMs,
            endTimestampMs = if (duration > 0) startMs + duration * 1000L else 0L,
            albumArtUrl = track.albumArtUrl.takeIf { it.startsWith("http") },
            deepLink = buildTrackDeepLink(track.id),
            isPlaying = playing
        )
        _presence.value = payload
        rpc.update(buildDiscordActivityJson(payload))
    }

    /** Clears the mirrored Discord activity while keeping the connection available. */
    fun clear() {
        val hadPresence = hasPayload || _presence.value != null
        resetCache()
        _presence.value = null
        if (active && hadPresence) rpc.update(null)
    }

    /** Ends the RPC session; called when the owning ViewModel is cleared. */
    fun shutdown() {
        active = false
        resetCache()
        _presence.value = null
        rpc.shutdown()
    }

    private fun resetCache() {
        hasPayload = false
        lastTrackId = Long.MIN_VALUE
        lastPlaying = false
        lastBucket = Int.MIN_VALUE
    }
}

/** Discord ACTIVITY payload fields needed to render a now-playing card. */
data class DiscordPresencePayload(
    val state: String,           // "Playing <title>"
    val details: String,         // "<artist> • <album>"
    val trackId: Long,
    val startTimestampMs: Long,
    val endTimestampMs: Long,    // 0 when duration is unknown
    val albumArtUrl: String?,    // large image
    val deepLink: String,        // auvelis://track/<id>
    val isPlaying: Boolean
)

/** Builds the RPC SET_ACTIVITY activity object for a listening presence. */
internal fun buildDiscordActivityJson(payload: DiscordPresencePayload): JSONObject {
    val details = payload.state.take(128)
    val state = payload.details.take(128)
    val activity = JSONObject()
        .put("name", "Auvelis")
        .put("type", 2)
        .put("details", details)
        .put("state", state)
    if (payload.isPlaying) {
        val timestamps = JSONObject().put("start", payload.startTimestampMs)
        if (payload.endTimestampMs > payload.startTimestampMs) {
            timestamps.put("end", payload.endTimestampMs)
        }
        activity.put("timestamps", timestamps)
    }
    // Raw https URLs are accepted in activities; Discord resolves them through its media proxy.
    payload.albumArtUrl?.let { url ->
        activity.put(
            "assets",
            JSONObject()
                .put("large_image", url)
                .put("large_text", state)
        )
    }
    return activity
}
