package com.anuj.obsidian.util

import android.content.Context
import com.anuj.obsidian.audio.lyrics.SyncedLyricLine
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Mirrors Auvelis playback into Discord Rich Presence through the installed Discord app's own RPC
 * service, so no user token is needed.
 *
 * Connects only when the setting is enabled and a Discord Application ID is configured. Presence is
 * pushed on track / play-pause / seek / lyric-line changes, cleared when playback stops, and the
 * connection is torn down when the setting is disabled or the ViewModel is cleared.
 */
class DiscordRichPresenceManager(
    context: Context,
    private val scope: CoroutineScope,
    enabledFlow: Flow<Boolean>,
    private val currentTrackProvider: () -> DownloadedTrack?,
    private val isPlayingProvider: () -> Boolean,
    private val positionSecondsProvider: () -> Float,
    private val durationSecondsProvider: () -> Int,
    private val lyricsProvider: () -> String = { "" },
    private val onlineArtLookup: suspend (String, String) -> String = { title, artist ->
        withContext(Dispatchers.IO) {
            FastAlbumArtHelper.fetchOnlineCoverArtUrlQuick(title, artist, waitIfBusy = true)
        }
    }
) {
    private val rpc = DiscordRpcClient(context)
    val connectionState: StateFlow<DiscordRpcState> = rpc.state

    private val _presence = MutableStateFlow<DiscordPresencePayload?>(null)
    val presence: StateFlow<DiscordPresencePayload?> = _presence.asStateFlow()

    @Volatile
    private var active: Boolean = false

    /** Cheap gate for per-tick lyric resolution callers (avoids resolve work while disabled). */
    val isActiveForLyrics: Boolean get() = active
    private var hasPayload: Boolean = false
    private var lastTrackId: Long = Long.MIN_VALUE
    private var lastPlaying: Boolean = false
    private var lastStartMs: Long = 0L
    private var lastDuration: Int = -1
    private var lastAlbumArtUrl: String? = null
    private var lastStateLine: String = ""
    private var lastNextLyric: String = ""
    private var refreshSequence: Long = 0L
    private var queuedActivity: JSONObject? = null
    private var hasQueuedActivity: Boolean = false
    private var queuedClearBeforeUpdate: Boolean = false
    private var flushJob: Job? = null
    private val rateLimiter = DiscordActivityRateLimiter()

    private val artResolver = DiscordArtResolver(
        scope = scope,
        lookup = onlineArtLookup,
        onArtResolved = { if (active) refresh(force = true) }
    )

    init {
        scope.launch {
            try {
                enabledFlow.distinctUntilChanged().collect { enabled ->
                    resetCache()
                    artResolver.clear()
                    val usable = enabled && DiscordRpcClient.APPLICATION_ID > 0L
                    active = usable
                    if (usable) {
                        rpc.warmUp()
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
        // Heartbeat: the Discord app can silently drop/clear a presence while
        // the binder connection stays READY (app backgrounding, its own
        // service restart, gateway reconnect). Re-assert the current activity
        // periodically and immediately after the RPC state returns to
        // CONNECTED, so "sometimes it stops showing" self-heals.
        scope.launch {
            // StateFlow already replays distinct latest values; no
            // distinctUntilChanged (deprecated no-op on StateFlow).
            rpc.state.collect { state ->
                if (state == DiscordRpcState.CONNECTED && active) {
                    delay(1_200L)
                    if (active && hasPayload) refresh(force = true)
                }
            }
        }
        scope.launch {
            while (true) {
                delay(PRESENCE_HEARTBEAT_MS)
                if (active && hasPayload) refresh(force = true)
            }
        }
    }

    /** Recomputes the payload from the current playback state, if it changed meaningfully. */
    fun refresh() = refresh(force = false)

    /** [refresh] with an already-resolved lyric snapshot (avoids resolving twice per tick). */
    fun refreshWithLyricSnapshot(snapshot: DiscordLyricSnapshot) =
        refresh(force = false, precomputedLyricSnapshot = snapshot)

    private fun refresh(force: Boolean, precomputedLyricSnapshot: DiscordLyricSnapshot? = null) {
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
        val startMs = System.currentTimeMillis() - (position * 1000f).toLong()

        val lyricSnapshot = precomputedLyricSnapshot ?: resolveDiscordLyricSnapshot(
            rawLyrics = lyricsProvider(),
            positionMs = (position * 1000f).toLong()
        )
        val stateLine = lyricSnapshot.currentLyric.ifBlank {
            listOf(track.artist, track.album).filter { it.isNotBlank() }
                .joinToString(" • ").ifBlank { "Unknown Artist" }
        }
        val nextLyric = lyricSnapshot.nextLyric

        val samePlayback = hasPayload && track.id == lastTrackId && playing == lastPlaying &&
            duration == lastDuration && stateLine == lastStateLine && nextLyric == lastNextLyric
        // Discord advances elapsed time itself; resend only after a real seek while playing.
        val unchanged = !force && samePlayback &&
            (!playing || kotlin.math.abs(startMs - lastStartMs) < SEEK_RESEND_THRESHOLD_MS)
        val sequence = ++refreshSequence
        val albumArtUrl = artResolver.resolve(track)
        if (sequence != refreshSequence) return
        if (unchanged && albumArtUrl == lastAlbumArtUrl) return
        val clearBeforeUpdate = shouldClearDiscordPresenceBeforeUpdate(
            hadPresence = hasPayload,
            wasPlaying = lastPlaying,
            isPlaying = playing
        )
        hasPayload = true
        lastTrackId = track.id
        lastPlaying = playing
        lastStartMs = startMs
        lastDuration = duration
        lastAlbumArtUrl = albumArtUrl
        lastStateLine = stateLine
        lastNextLyric = nextLyric

        val payload = DiscordPresencePayload(
            state = if (playing) "Playing ${track.title}" else "Paused on ${track.title}",
            details = stateLine,
            trackId = track.id,
            startTimestampMs = startMs,
            endTimestampMs = if (duration > 0) startMs + duration * 1000L else 0L,
            albumArtUrl = albumArtUrl,
            deepLink = buildTrackDeepLink(track.id),
            isPlaying = playing,
            nextLyric = nextLyric.ifBlank { null }
        )
        _presence.value = payload
        val activity = buildDiscordActivityJson(payload)
        // Discord keeps the previous playing timestamps if a paused activity is sent bare;
        // explicitly clearing first resets the elapsed timer.
        dispatchActivity(activity, clearBeforeUpdate)
    }

    /** Clears the mirrored Discord activity while keeping the connection available. */
    fun clear() {
        val hadPresence = hasPayload || _presence.value != null
        resetCache()
        artResolver.cancelPending()
        _presence.value = null
        if (active && hadPresence) rpc.update(null)
    }

    /** Ends the RPC session; called when the owning ViewModel is cleared. */
    fun shutdown() {
        active = false
        resetCache()
        artResolver.clear()
        _presence.value = null
        rpc.shutdown()
    }

    private fun dispatchActivity(activity: JSONObject, clearBeforeUpdate: Boolean) {
        queuedActivity = activity
        hasQueuedActivity = true
        if (clearBeforeUpdate) queuedClearBeforeUpdate = true
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            // Discord allows ~5 SET_ACTIVITY frames per 20s; coalesce to the latest frame and
            // keep an explicit clear ordered ahead of the update that needs it.
            while (hasQueuedActivity) {
                if (queuedClearBeforeUpdate) {
                    if (!rateLimiter.tryAcquire()) {
                        delay(rateLimiter.delayUntilNextSlotMs().coerceAtLeast(1L))
                        continue
                    }
                    queuedClearBeforeUpdate = false
                    rpc.update(null)
                    continue
                }
                val activity = queuedActivity
                if (activity == null) {
                    hasQueuedActivity = false
                    break
                }
                if (!rateLimiter.tryAcquire()) {
                    delay(rateLimiter.delayUntilNextSlotMs().coerceAtLeast(1L))
                    continue
                }
                queuedActivity = null
                hasQueuedActivity = false
                rpc.update(activity)
            }
            flushJob = null
        }
    }

    private fun resetCache() {
        refreshSequence++
        flushJob?.cancel()
        flushJob = null
        queuedActivity = null
        hasQueuedActivity = false
        queuedClearBeforeUpdate = false
        rateLimiter.reset()
        hasPayload = false
        lastTrackId = Long.MIN_VALUE
        lastPlaying = false
        lastStartMs = 0L
        lastDuration = -1
        lastAlbumArtUrl = null
        lastStateLine = ""
        lastNextLyric = ""
    }
}

/** Discord ACTIVITY payload fields needed to render a now-playing card. */
data class DiscordPresencePayload(
    val state: String,           // "Playing <title>"
    val details: String,         // up to three combined synced lyric lines or "<artist> • <album>"
    val trackId: Long,
    val startTimestampMs: Long,
    val endTimestampMs: Long,    // 0 when duration is unknown
    val albumArtUrl: String?,    // large image
    val deepLink: String,        // auvelis://track/<id>
    val isPlaying: Boolean,
    val nextLyric: String? = null // "assets.large_text" when album art is available
)

/** Builds the RPC SET_ACTIVITY activity object for a listening presence. */
internal fun buildDiscordActivityJson(payload: DiscordPresencePayload): JSONObject {
    val details = truncateDiscordField(payload.state)
    val state = truncateDiscordField(payload.details)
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
    // large_text is only a bonus line when public art exists, so omit it otherwise.
    payload.albumArtUrl?.let { url ->
        val assets = JSONObject().put("large_image", url)
        val nextLyric = truncateDiscordField(payload.nextLyric.orEmpty())
        if (nextLyric.isNotBlank()) {
            assets.put("large_text", nextLyric)
        }
        activity.put("assets", assets)
    }
    return activity
}

internal const val DISCORD_FIELD_MAX_BYTES = 128
internal const val DISCORD_RATE_LIMIT_MAX_SENDS = 5
internal const val DISCORD_RATE_LIMIT_WINDOW_MS = 20_000L
private const val DISCORD_LYRIC_GAP_GRACE_MS = 2500L

/** Current and upcoming synced lyric lines for Discord's state/large_text fields. */
data class DiscordLyricSnapshot(
    val currentLyric: String = "",
    val nextLyric: String = ""
)

/** Truncates to Discord's 128-byte field limit without splitting UTF-8 code points. */
internal fun truncateDiscordField(
    value: String,
    maxBytes: Int = DISCORD_FIELD_MAX_BYTES
): String {
    if (value.isEmpty() || maxBytes <= 0) return ""
    val raw = value.toByteArray(Charsets.UTF_8)
    if (raw.size <= maxBytes) return value
    val encoder = Charsets.UTF_8.newEncoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    val out = ByteBuffer.allocate(maxBytes)
    encoder.encode(CharBuffer.wrap(value), out, true)
    out.flip()
    return Charsets.UTF_8.decode(out).toString()
}

/** Sanitizes a lyric line to a single Discord-safe line of text. */
private val discordSanitizeCache = LinkedHashMap<String, String>(64, 0.75f, true)
private val discordSanitizeCacheLock = Any()

internal fun sanitizeDiscordLyricText(raw: String): String {
    if (raw.isBlank()) return ""
    synchronized(discordSanitizeCacheLock) {
        discordSanitizeCache[raw]?.let { return it }
    }
    val cleaned = raw.replace(DISCORD_WHITESPACE_RUN, " ").trim()
    synchronized(discordSanitizeCacheLock) {
        discordSanitizeCache[raw] = cleaned
        if (discordSanitizeCache.size > 256) {
            discordSanitizeCache.remove(discordSanitizeCache.keys.first())
        }
    }
    return cleaned
}

private val DISCORD_WHITESPACE_RUN = Regex("\\s+")

// One line only: combining lines made Discord cut mid-line and show non-continuing text.
private const val DISCORD_LYRIC_COMBINE_LINES = 1
private const val DISCORD_LYRIC_JOINER = " • "

/**
 * Resolves the active synced lyric line plus up to two following nonblank lines at [positionMs],
 * combined into one line for Discord's state field, with the next nonblank line after that as the
 * bonus artwork tooltip line. Returns an empty snapshot before the first line, for unsynced/plain
 * lyrics, and inside instrumental gaps so callers fall back to track metadata.
 */
internal fun resolveDiscordLyricSnapshot(rawLyrics: String, positionMs: Long): DiscordLyricSnapshot {
    if (rawLyrics.isBlank()) return DiscordLyricSnapshot()
    return resolveDiscordLyricSnapshot(SyncedLyricsParser.parse(rawLyrics), positionMs)
}

internal fun resolveDiscordLyricSnapshot(
    lines: List<SyncedLyricLine>,
    positionMs: Long
): DiscordLyricSnapshot {
    if (lines.isEmpty()) return DiscordLyricSnapshot()
    val firstSyncedStart = lines[0].startMs
    if (firstSyncedStart < 0L || positionMs < firstSyncedStart) return DiscordLyricSnapshot()
    val activeIndex = SyncedLyricsParser.findActiveLineIndex(lines, positionMs)
    val activeLine = lines.getOrNull(activeIndex) ?: return DiscordLyricSnapshot()
    val immediateNext = lines.getOrNull(activeIndex + 1)
    if (activeLine.endMs > activeLine.startMs &&
        positionMs >= activeLine.endMs + DISCORD_LYRIC_GAP_GRACE_MS &&
        (immediateNext == null || positionMs < immediateNext.startMs)
    ) {
        return DiscordLyricSnapshot()
    }
    val currentLyric = sanitizeDiscordLyricText(activeLine.rawText)
    if (currentLyric.isBlank()) return DiscordLyricSnapshot()
    val combinedLyric = StringBuilder(currentLyric)
    var collected = 1
    var nextLyric = ""
    var nextIndex = activeIndex + 1
    while (nextIndex < lines.size) {
        val candidate = sanitizeDiscordLyricText(lines[nextIndex].rawText)
        nextIndex++
        if (candidate.isBlank()) continue
        if (collected < DISCORD_LYRIC_COMBINE_LINES) {
            combinedLyric.append(DISCORD_LYRIC_JOINER).append(candidate)
            collected++
        } else {
            nextLyric = candidate
            break
        }
    }
    return DiscordLyricSnapshot(currentLyric = combinedLyric.toString(), nextLyric = nextLyric)
}

/** Sliding-window limiter for Discord's ~5 SET_ACTIVITY updates per 20 seconds. */
internal class DiscordActivityRateLimiter(
    maxSends: Int = DISCORD_RATE_LIMIT_MAX_SENDS,
    private val windowMs: Long = DISCORD_RATE_LIMIT_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val maxSends = maxSends.coerceAtLeast(1)
    private val sendTimestamps = ArrayDeque<Long>()

    fun tryAcquire(): Boolean {
        val now = clockMs()
        pruneExpired(now)
        if (sendTimestamps.size >= maxSends) return false
        sendTimestamps.addLast(now)
        return true
    }

    fun delayUntilNextSlotMs(): Long {
        val now = clockMs()
        pruneExpired(now)
        if (sendTimestamps.size < maxSends) return 0L
        return (sendTimestamps.first() + windowMs - now).coerceAtLeast(0L)
    }

    fun reset() {
        sendTimestamps.clear()
    }

    private fun pruneExpired(now: Long) {
        while (sendTimestamps.isNotEmpty() && now - sendTimestamps.first() >= windowMs) {
            sendTimestamps.removeFirst()
        }
    }
}

internal const val MAX_DISCORD_ART_URL_LENGTH = 512

private const val DISCORD_ART_LOOKUP_ATTEMPTS = 3
private const val DISCORD_ART_LOOKUP_RETRY_DELAY_MS = 300L
internal const val DISCORD_ART_NEGATIVE_CACHE_TTL_MS = 60_000L
private const val MAX_DISCORD_ART_CACHE_ENTRIES = 64
private const val SEEK_RESEND_THRESHOLD_MS = 2_000L

/** Re-assert the activity even when playback state did not change (Discord may drop it). */
private const val PRESENCE_HEARTBEAT_MS = 45_000L

/**
 * Normalizes album art for Discord's external image proxy. Only short public HTTPS URLs are usable
 * there, so local files, content URIs and placeholder art return null.
 */
internal fun normalizeDiscordArtUrl(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.equals("NO_ART", ignoreCase = true)) return null
    if (trimmed.contains("picsum.photos", ignoreCase = true)) return null
    val isHttp = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    if (!isHttp || trimmed.any { it.isWhitespace() }) return null
    val upgraded = runCatching { FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(trimmed) }
        .getOrElse { trimmed }
    // Discord's proxy needs HTTPS: upgrade plain http instead of dropping
    // the art (rare-miss cause for http-only CDN URLs).
    val httpsUpgraded = when {
        upgraded.startsWith("https://", ignoreCase = true) -> upgraded
        upgraded.startsWith("http://", ignoreCase = true) -> "https://" + upgraded.substring(7)
        else -> return null
    }
    if (httpsUpgraded.length <= MAX_DISCORD_ART_URL_LENGTH) return httpsUpgraded
    // Max-quality upgrade overshot the length cap: fall back to the original
    // (shorter) URL form rather than losing the artwork entirely.
    val originalHttps = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
        else -> return null
    }
    return originalHttps.takeIf { it.length <= MAX_DISCORD_ART_URL_LENGTH }
}

internal fun discordArtCacheKey(track: DownloadedTrack): String =
    "${track.id}|${track.title.lowercase()}|${track.artist.lowercase()}|${track.albumArtUrl}"

internal fun shouldClearDiscordPresenceBeforeUpdate(
    hadPresence: Boolean,
    wasPlaying: Boolean,
    isPlaying: Boolean
): Boolean = hadPresence && wasPlaying && !isPlaying

/** Resolves online cover art with a few quick retries while the shared lookup slots are busy. */
internal suspend fun lookupDiscordOnlineArt(
    title: String,
    artist: String,
    lookup: suspend (String, String) -> String,
    maxAttempts: Int = DISCORD_ART_LOOKUP_ATTEMPTS,
    retryDelayMs: Long = DISCORD_ART_LOOKUP_RETRY_DELAY_MS
): String {
    if (title.isBlank() && artist.isBlank()) return ""
    val attempts = maxAttempts.coerceAtLeast(1)
    var lastResult = ""
    repeat(attempts) { index ->
        val raw = try {
            lookup(title, artist)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL
        }
        val result = raw.trim()
        if (result != FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL) return result
        lastResult = result
        if (index < attempts - 1 && retryDelayMs > 0L) delay(retryDelayMs * (index + 1))
    }
    return lastResult
}

/**
 * Resolves and caches external art per track. A missing/local/placeholder URL starts one online
 * lookup on [scope] (callers run it on the main dispatcher; the default lookup uses Dispatchers.IO),
 * stale lookups are cancelled on track change, busy retries do not poison the cache, and empty
 * results expire after [negativeCacheTtlMs] so a later network or metadata recovery can retry.
 */
internal class DiscordArtResolver(
    private val scope: CoroutineScope,
    private val lookup: suspend (String, String) -> String,
    private val onArtResolved: (String) -> Unit,
    private val maxAttempts: Int = DISCORD_ART_LOOKUP_ATTEMPTS,
    private val retryDelayMs: Long = DISCORD_ART_LOOKUP_RETRY_DELAY_MS,
    private val negativeCacheTtlMs: Long = DISCORD_ART_NEGATIVE_CACHE_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val cache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_DISCORD_ART_CACHE_ENTRIES
    }
    private val negativeCache = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_DISCORD_ART_CACHE_ENTRIES
    }
    private var pendingKey: String? = null
    private var pendingJob: Job? = null
    private var generation: Int = 0

    fun resolve(track: DownloadedTrack): String? {
        val key = discordArtCacheKey(track)
        normalizeDiscordArtUrl(track.albumArtUrl)?.let { url ->
            cancelPending()
            cache[key] = url
            negativeCache.remove(key)
            return url
        }
        // Discord only renders public HTTPS images, never embedded or local artwork. Offline tracks
        // therefore fall through to the same verified title/artist lookup as online ones.
        negativeCache[key]?.let { expiresAtMs ->
            if (clockMs() < expiresAtMs) {
                cancelPending()
                return null
            }
            negativeCache.remove(key)
        }
        cache[key]?.let { cached ->
            cancelPending()
            return cached
        }
        if (pendingKey != key) {
            cancelPending()
            pendingKey = key
            val jobGeneration = ++generation
            pendingJob = scope.launch {
                val result = lookupDiscordOnlineArt(
                    title = track.title,
                    artist = track.artist,
                    lookup = lookup,
                    maxAttempts = maxAttempts,
                    retryDelayMs = retryDelayMs
                )
                if (pendingKey != key || generation != jobGeneration) return@launch
                pendingKey = null
                pendingJob = null
                if (result == FastAlbumArtHelper.ONLINE_LOOKUP_BUSY_SENTINEL) return@launch
                val normalized = normalizeDiscordArtUrl(result)
                if (normalized != null) {
                    cache[key] = normalized
                    negativeCache.remove(key)
                    onArtResolved(normalized)
                } else {
                    negativeCache[key] = clockMs() + negativeCacheTtlMs
                }
            }
        }
        return null
    }

    fun cancelPending() {
        generation++
        pendingJob?.cancel()
        pendingJob = null
        pendingKey = null
    }

    fun clear() {
        cancelPending()
        cache.clear()
        negativeCache.clear()
    }
}
