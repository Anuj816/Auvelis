package com.anuj.obsidian.util

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.DeepLinkHandler.buildTrackDeepLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Builds Discord Rich Presence payloads from playback state.
 *
 * Android has no public Discord RPC SDK, so this manager does not talk to Discord itself: it
 * exposes [presence], the exact ACTIVITY payload a bridge/companion needs (details, state,
 * elapsed timer, album-art URL, Auvelis deep link). It emits only when the track, play/pause
 * state, or playback progress (5s buckets) changes, and clears when disabled or stopped.
 */
class DiscordRichPresenceManager(
    scope: CoroutineScope,
    enabledFlow: Flow<Boolean>,
    private val currentTrackProvider: () -> DownloadedTrack?,
    private val isPlayingProvider: () -> Boolean,
    private val positionSecondsProvider: () -> Float,
    private val durationSecondsProvider: () -> Int
) {
    private val _presence = MutableStateFlow<DiscordPresencePayload?>(null)
    val presence: StateFlow<DiscordPresencePayload?> = _presence.asStateFlow()

    private var lastKey: String? = null

    init {
        scope.launch {
            enabledFlow.distinctUntilChanged().collect { enabled ->
                if (enabled) refresh() else clear()
            }
        }
    }

    /** Recomputes the payload from the current playback state, if it changed meaningfully. */
    fun refresh() {
        val track = currentTrackProvider()
        if (track == null) {
            clear()
            return
        }
        val playing = isPlayingProvider()
        val position = positionSecondsProvider().coerceAtLeast(0f)
        val duration = durationSecondsProvider()

        val key = "${track.id}|$playing|${(position / 5f).toInt()}"
        if (key == lastKey) return
        lastKey = key

        val startMs = System.currentTimeMillis() - (position * 1000f).toLong()
        _presence.value = DiscordPresencePayload(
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
    }

    fun clear() {
        _presence.value = null
        lastKey = null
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
