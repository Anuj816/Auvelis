package com.anuj.obsidian.ui.player

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Holds stream URL caching, local/buffer checks, seek-settling position tracking,
 * and [AudioFocusCoordinator] construction for [AudioPlayerManager].
 */
@OptIn(UnstableApi::class)
internal class PlayerStreamAndPositionHelper(
    private val context: Context,
    private val playerLock: Any,
    private val resolvedStreamUrls: ConcurrentHashMap<String, String>,
    private val exoPlayerProvider: () -> ExoPlayer?,
    private val queuePrefetchManager: QueuePrefetchCacheManager,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentPlaybackStateProvider: () -> Int,
    private val isPlayingStateProvider: () -> Boolean,
    private val isUserSeekingProvider: () -> Boolean,
    private val lastSeekCommitTimeMsProvider: () -> Long,
    private val lastSeekTargetPositionMsProvider: () -> Long
) {
    @Volatile var lastObservedBufferedAheadMs: Long = 0L
    @Volatile var lastObservedPlayerPosMs: Long = 0L
    @Volatile var lastKnownDurationSec: Int = 0
    @Volatile var seekBasePositionMs: Long = 0L
    @Volatile var seekSettledByDiscontinuity: Boolean = true

    fun cacheResolvedStreamUrl(key: String, url: String) {
        if (url.isBlank()) return
        val cur = currentPlayingTrackProvider()
        if (resolvedStreamUrls.size >= MAX_RESOLVED_STREAM_URL_CACHE_ENTRIES && !resolvedStreamUrls.containsKey(key)) {
            val activeKey = cur?.let { getStreamCacheKey(it) }
            val activeIdKey = cur?.takeIf { it.id > 0L }?.let { "id_${it.id}" }
            val iterator = resolvedStreamUrls.keys.iterator()
            var removed = 0
            val targetRemovals = MAX_RESOLVED_STREAM_URL_CACHE_ENTRIES / 4
            while (iterator.hasNext() && removed < targetRemovals) {
                val candidate = iterator.next()
                if (candidate != activeKey && candidate != activeIdKey) {
                    iterator.remove()
                    removed++
                }
            }
        }
        resolvedStreamUrls[key] = url
    }

    fun getStreamCacheKey(track: DownloadedTrack): String {
        return if (track.id > 0L) "id_${track.id}" else "meta_${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}_${track.durationSeconds}_${track.localFilePath.hashCode()}"
    }

    fun isSameTrack(a: DownloadedTrack?, b: DownloadedTrack?): Boolean {
        if (a == null || b == null) return false
        if (a.id > 0L && b.id > 0L) return a.id == b.id
        if (a.localFilePath.isNotBlank() && b.localFilePath.isNotBlank()) return a.localFilePath == b.localFilePath
        return a.title.equals(b.title, ignoreCase = true) && a.artist.equals(b.artist, ignoreCase = true)
    }

    fun isLikelyLocalTrack(track: DownloadedTrack?): Boolean {
        if (track == null) return false
        val path = track.localFilePath
        if (path.isNotBlank() && (path.startsWith("content://") || path.startsWith("file://") || path.startsWith("/"))) return true
        if (path.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)) return false
        if (track.id > 0L && !path.startsWith("http")) return true
        if (queuePrefetchManager.isTrackCached(track)) return true
        if (ObsidianCacheDataSourceFactory.isTrackCachedInSimpleCache(context, track)) return true
        return false
    }

    fun hasHealthyPlaybackBufferHeadroom(): Boolean {
        if (!isPlayingStateProvider()) return true
        if (currentPlaybackStateProvider() == Player.STATE_BUFFERING) return false
        // Buffered-ahead check first: it short-circuits the cache-directory probes in
        // isLikelyLocalTrack(), which run on every prefetch pacing decision.
        if (lastObservedBufferedAheadMs >= 12_000L) return true
        val cur = currentPlayingTrackProvider()
        return cur != null && isLikelyLocalTrack(cur)
    }

    fun clampSeekTargetMs(requestedMs: Long, playerDurationMs: Long, trackDurationSec: Int): Long {
        val safeRequested = requestedMs.coerceAtLeast(0L)
        val effectiveDurMs = when {
            playerDurationMs > 0L && playerDurationMs != C.TIME_UNSET -> playerDurationMs
            trackDurationSec > 0 -> trackDurationSec * 1000L
            else -> 0L
        }
        if (effectiveDurMs <= 0L) return safeRequested
        val maxSeekMs = (effectiveDurMs - 500L).coerceAtLeast(0L)
        return safeRequested.coerceIn(0L, maxSeekMs)
    }

    fun getDurationSeconds(): Int {
        val k = lastKnownDurationSec
        if (k > 0) return k
        return currentPlayingTrackProvider()?.durationSeconds?.coerceAtLeast(0) ?: 0
    }

    fun isSettlingSeek(): Boolean {
        if (isUserSeekingProvider()) return true
        val commitMs = lastSeekCommitTimeMsProvider()
        if (commitMs <= 0L) return false
        val elapsedSinceCommit = System.currentTimeMillis() - commitMs
        if (elapsedSinceCommit !in 0L..1800L) return false
        val player = exoPlayerProvider()
        val rawPos = if (Looper.myLooper() == Looper.getMainLooper()) {
            synchronized(playerLock) { player?.currentPosition ?: lastObservedPlayerPosMs }
        } else {
            lastObservedPlayerPosMs
        }
        val target = lastSeekTargetPositionMsProvider()
        if (abs(rawPos - target) > 600L) {
            return true
        }
        // Catch short seeks (<600ms) before ExoPlayer emits DISCONTINUITY_REASON_SEEK.
        // Never touch ExoPlayer.playbackState from background threads (Media3 throws IllegalStateException).
        val isReady = (currentPlaybackStateProvider() == Player.STATE_READY)
        if (isReady && !seekSettledByDiscontinuity &&
            abs(target - seekBasePositionMs) > 150L &&
            abs(rawPos - seekBasePositionMs) <= 250L &&
            elapsedSinceCommit <= 1200L
        ) {
            return true
        }
        return false
    }

    fun getCurrentPositionMs(): Long {
        if (isUserSeekingProvider()) {
            return lastSeekTargetPositionMsProvider()
        }
        val rawPos = if (Looper.myLooper() == Looper.getMainLooper()) {
            synchronized(playerLock) {
                (exoPlayerProvider()?.currentPosition ?: lastObservedPlayerPosMs).also {
                    lastObservedPlayerPosMs = it
                }
            }
        } else {
            lastObservedPlayerPosMs
        }
        if (isSettlingSeek()) {
            return lastSeekTargetPositionMsProvider()
        }
        return rawPos
    }

    fun buildAudioFocusCoordinator(
        dualDeckEngine: ObsidianDualDeckEngine,
        playWhenReadyStateProvider: () -> Boolean,
        setPlayingFalse: () -> Unit,
        withPlayer: (ExoPlayer.() -> Unit) -> Unit,
        setupPrimaryEnhancer: (Int, Boolean) -> Unit,
        isSleepFadeActive: () -> Boolean,
        play: () -> Unit,
        fadeOutAndPause: (Long, () -> Unit) -> Unit
    ): AudioFocusCoordinator = AudioFocusCoordinator(
        context = context,
        dualDeckEngine = dualDeckEngine,
        onPrimaryFocusLost = {
            setPlayingFalse()
            HardwareVisualizerBuffer.onPlaybackStateChanged(AudioPlaybackState.PAUSED)
            AudioAnalysisEngine.onPlaybackStateChanged(AudioPlaybackState.PAUSED)
            ObsidianPlaybackService.updateNotification()
            ObsidianPlaybackTileService.requestTileUpdate(context)
            currentPlayingTrackProvider()?.let { tr ->
                ObsidianWidgetProvider.updateWidgetsFromSnapshot(context, tr, isPlaying = false)
            }
        },
        onTransientFocusRegained = {
            withPlayer {
                val sid = audioSessionId
                if (sid > 0) setupPrimaryEnhancer(sid, true)
            }
        },
        onHeadsetAutoResumeRequested = {
            if (currentPlayingTrackProvider() != null && (!isPlayingStateProvider() || isSleepFadeActive())) {
                play()
            }
        },
        onAudioRouteChangedReattachDsp = {
            withPlayer {
                val sid = audioSessionId
                if (sid > 0) setupPrimaryEnhancer(sid, true)
            }
        },
        onHeadsetDisconnectFadeOutRequested = { durationMs ->
            fadeOutAndPause(durationMs) {
                ObsidianPlaybackService.updateNotification()
                ObsidianPlaybackTileService.requestTileUpdate(context)
                currentPlayingTrackProvider()?.let { tr ->
                    ObsidianWidgetProvider.updateWidgetsFromSnapshot(context, tr, isPlaying = false)
                }
            }
        },
        isPrimaryPlayingProvider = {
            isPlayingStateProvider() || playWhenReadyStateProvider()
        }
    )

    companion object {
        private const val MAX_RESOLVED_STREAM_URL_CACHE_ENTRIES = 256
    }
}
