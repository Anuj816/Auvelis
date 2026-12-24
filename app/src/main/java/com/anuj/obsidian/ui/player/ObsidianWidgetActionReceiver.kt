package com.anuj.obsidian.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.anuj.obsidian.ObsidianApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Non-exported internal receiver for home-screen widget transport & seek taps.
 *
 * Why broadcast instead of PendingIntent.getForegroundService:
 * 1. Zero-latency (<2ms) main-thread dispatch directly to AudioPlayerManager + immediate 0ms
 *    partial RemoteViews feedback (play/pause, seek progress, chronometer, lyrics, shuffle, favorite).
 * 2. Eliminates Android 12-15 ForegroundServiceStartNotAllowedException when tapping Pause, Seek,
 *    Rewind, Fast-Forward, Shuffle, or Favorite while paused or backgrounded.
 * 3. Strictly non-exported (`android:exported="false"`), so external apps cannot forge commands.
 */
class ObsidianWidgetActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "ObsidianWidgetAction"
        private const val SKIP_DELTA_MS = 10_000L
        private const val END_SEEK_GUARD_MS = 1_500L

        internal fun computeSeekTargetMs(
            durationMs: Long,
            seekPercent: Float,
            explicitPositionMs: Long
        ): Long {
            val safeDur = durationMs.coerceAtLeast(0L)
            if (explicitPositionMs >= 0L) {
                return if (safeDur > 0L) explicitPositionMs.coerceIn(0L, safeDur) else explicitPositionMs
            }
            if (seekPercent < 0f || !seekPercent.isFinite() || safeDur <= 0L) return -1L
            val clampedPct = seekPercent.coerceIn(0f, 1f)
            val rawMs = (safeDur * clampedPct.toDouble()).roundToLong()
            val maxSafeMs = if (clampedPct >= 0.95f && safeDur > END_SEEK_GUARD_MS) {
                (safeDur - END_SEEK_GUARD_MS).coerceAtLeast(0L)
            } else {
                safeDur
            }
            return rawMs.coerceIn(0L, maxSafeMs)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext
        val pm = ObsidianApplication.getPlayerManagerOrNull()

        if (pm == null) {
            Log.w(TAG, "Ignoring widget action=$action: AudioPlayerManager unavailable")
            return
        }

        val currentTrack = pm.getCurrentTrack()
        if (currentTrack == null) {
            recoverColdSessionAndExecute(appCtx, pm, intent)
            return
        }

        val durMs = resolveDurationMs(pm, currentTrack.durationSeconds)
        val curPosMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L)

        when (action) {
            ObsidianPlaybackService.ACTION_PLAY_PAUSE -> {
                pm.togglePlayPause()
                val playingNow = pm.isPlaying() || pm.playWhenReady()
                val liveTrack = pm.getCurrentTrack() ?: currentTrack
                val livePosMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(curPosMs)
                ObsidianWidgetProvider.updateProgressTickIfNeeded(
                    context = appCtx,
                    track = liveTrack,
                    positionMs = livePosMs,
                    durationMs = resolveDurationMs(pm, liveTrack.durationSeconds),
                    isPlaying = playingNow,
                    force = true
                )
                ObsidianPlaybackService.updateNotification()
                ObsidianPlaybackTileService.requestTileUpdate(appCtx)
            }

            ObsidianPlaybackService.ACTION_PREVIOUS -> {
                pm.skipToPrevious()
                ObsidianPlaybackService.updateNotification()
                ObsidianPlaybackTileService.requestTileUpdate(appCtx)
            }

            ObsidianPlaybackService.ACTION_NEXT -> {
                pm.skipToNext()
                ObsidianPlaybackService.updateNotification()
                ObsidianPlaybackTileService.requestTileUpdate(appCtx)
            }

            ObsidianPlaybackService.ACTION_SHUFFLE -> {
                pm.toggleShuffle()
                val shuffleNow = runCatching { pm.isShuffleEnabled() }.getOrDefault(false)
                ObsidianWidgetProvider.updateToggleControlsImmediate(
                    context = appCtx,
                    isShuffle = shuffleNow,
                    isFavorite = currentTrack.isFavorite
                )
                ObsidianPlaybackService.instance?.refreshCustomButtonPreferences()
                ObsidianPlaybackService.updateNotification()
            }

            ObsidianPlaybackService.ACTION_REPEAT -> {
                pm.cycleAutoplayMode()
                ObsidianPlaybackService.instance?.refreshCustomButtonPreferences()
                ObsidianPlaybackService.updateNotification()
            }

            ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE -> {
                val optimistic = currentTrack.copy(isFavorite = !currentTrack.isFavorite)
                pm.updateTrackMetadataOnly(optimistic)
                ObsidianWidgetProvider.updateToggleControlsImmediate(
                    context = appCtx,
                    isShuffle = runCatching { pm.isShuffleEnabled() }.getOrDefault(false),
                    isFavorite = optimistic.isFavorite
                )
                val pendingResult = runCatching { goAsync() }.getOrNull()
                ObsidianWidgetProvider.widgetIoScope.launch {
                    try {
                        val saved = runCatching {
                            ObsidianApplication.getRepositoryOrNull()?.toggleFavorite(currentTrack)
                        }.getOrNull()
                        if (saved != null) {
                            withContext(Dispatchers.Main) {
                                pm.updateTrackMetadataOnly(saved)
                            }
                            if (pm.getCurrentTrack()?.id == saved.id) {
                                // Persisted state is authoritative: re-apply it so a periodic sync
                                // that captured the pre-save snapshot can't flip the icon back.
                                ObsidianWidgetProvider.updateToggleControlsImmediate(
                                    context = appCtx,
                                    isShuffle = runCatching { pm.isShuffleEnabled() }.getOrDefault(false),
                                    isFavorite = saved.isFavorite
                                )
                            }
                        } else {
                            // Save failed: drop the optimistic icon instead of leaving it stuck.
                            ObsidianWidgetProvider.updateToggleControlsImmediate(
                                context = appCtx,
                                isShuffle = runCatching { pm.isShuffleEnabled() }.getOrDefault(false),
                                isFavorite = currentTrack.isFavorite
                            )
                        }
                    } finally {
                        runCatching { pendingResult?.finish() }
                    }
                }
            }

            ObsidianPlaybackService.ACTION_SEEK_TO -> {
                val seekPercent = intent.getFloatExtra(ObsidianPlaybackService.EXTRA_SEEK_PERCENT, -1f)
                val seekPositionMs = intent.getLongExtra(ObsidianPlaybackService.EXTRA_SEEK_POSITION_MS, -1L)
                val targetMs = computeSeekTargetMs(durMs, seekPercent, seekPositionMs)
                if (targetMs >= 0L) {
                    pm.seekTo(targetMs / 1000f, isScrubbing = false)
                    ObsidianPlaybackService.updateNotification()
                }
            }

            ObsidianPlaybackService.ACTION_REWIND -> {
                val targetMs = (curPosMs - SKIP_DELTA_MS).coerceAtLeast(0L)
                pm.seekTo(targetMs / 1000f, isScrubbing = false)
                ObsidianPlaybackService.updateNotification()
            }

            ObsidianPlaybackService.ACTION_FAST_FORWARD -> {
                val maxSafeMs = if (durMs > END_SEEK_GUARD_MS) durMs - END_SEEK_GUARD_MS else durMs
                val targetMs = if (maxSafeMs > 0L) {
                    (curPosMs + SKIP_DELTA_MS).coerceAtMost(maxSafeMs)
                } else {
                    curPosMs + SKIP_DELTA_MS
                }
                pm.seekTo(targetMs / 1000f, isScrubbing = false)
                ObsidianPlaybackService.updateNotification()
            }
        }
    }

    private fun resolveDurationMs(pm: AudioPlayerManager, fallbackSec: Int): Long {
        val liveSec = runCatching { pm.getDurationSeconds() }.getOrDefault(0)
        return if (liveSec > 0) liveSec * 1000L else fallbackSec.coerceAtLeast(1) * 1000L
    }

    private fun recoverColdSessionAndExecute(
        appCtx: Context,
        pm: AudioPlayerManager,
        intent: Intent
    ) {
        val action = intent.action ?: return
        val seekPercent = intent.getFloatExtra(ObsidianPlaybackService.EXTRA_SEEK_PERCENT, -1f)
        val seekPositionMs = intent.getLongExtra(ObsidianPlaybackService.EXTRA_SEEK_POSITION_MS, -1L)
        val pendingResult = runCatching { goAsync() }.getOrNull()
        ObsidianWidgetProvider.widgetIoScope.launch {
            try {
                val snap = runCatching {
                    ObsidianApplication.getRepositoryOrNull()?.restorePlaybackSessionSnapshot()
                }.getOrNull()
                if (snap?.currentTrack != null) {
                    val autoPlay = action == ObsidianPlaybackService.ACTION_PLAY_PAUSE ||
                        action == ObsidianPlaybackService.ACTION_NEXT ||
                        action == ObsidianPlaybackService.ACTION_PREVIOUS
                    var trackToPersistFavorite: com.anuj.obsidian.data.model.DownloadedTrack? = null
                    withContext(Dispatchers.Main) {
                        pm.restoreSessionSnapshot(snap, autoPlay = autoPlay)
                        val restoredTrack = pm.getCurrentTrack() ?: snap.currentTrack
                        val durMs = resolveDurationMs(pm, restoredTrack.durationSeconds)
                        val curPosMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }
                            .getOrDefault((snap.positionSec * 1000f).toLong().coerceAtLeast(0L))
                        when (action) {
                            ObsidianPlaybackService.ACTION_NEXT -> pm.skipToNext()
                            ObsidianPlaybackService.ACTION_PREVIOUS -> pm.skipToPrevious(forceSkip = true)
                            ObsidianPlaybackService.ACTION_SHUFFLE -> {
                                pm.toggleShuffle()
                                ObsidianWidgetProvider.updateToggleControlsImmediate(
                                    context = appCtx,
                                    isShuffle = pm.isShuffleEnabled(),
                                    isFavorite = restoredTrack.isFavorite
                                )
                            }
                            ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE -> {
                                val optimistic = restoredTrack.copy(isFavorite = !restoredTrack.isFavorite)
                                pm.updateTrackMetadataOnly(optimistic)
                                ObsidianWidgetProvider.updateToggleControlsImmediate(
                                    context = appCtx,
                                    isShuffle = pm.isShuffleEnabled(),
                                    isFavorite = optimistic.isFavorite
                                )
                                trackToPersistFavorite = restoredTrack
                            }
                            ObsidianPlaybackService.ACTION_SEEK_TO -> {
                                val targetMs = computeSeekTargetMs(durMs, seekPercent, seekPositionMs)
                                if (targetMs >= 0L) {
                                    pm.seekTo(targetMs / 1000f, isScrubbing = false)
                                }
                            }
                            ObsidianPlaybackService.ACTION_REWIND -> {
                                pm.seekTo(((curPosMs - SKIP_DELTA_MS).coerceAtLeast(0L)) / 1000f, isScrubbing = false)
                            }
                            ObsidianPlaybackService.ACTION_FAST_FORWARD -> {
                                val maxSafeMs = if (durMs > END_SEEK_GUARD_MS) durMs - END_SEEK_GUARD_MS else durMs
                                val targetMs = if (maxSafeMs > 0L) (curPosMs + SKIP_DELTA_MS).coerceAtMost(maxSafeMs) else curPosMs + SKIP_DELTA_MS
                                pm.seekTo(targetMs / 1000f, isScrubbing = false)
                            }
                        }
                        ObsidianWidgetProvider.updateAllProviderInstances(appCtx, immediate = true)
                        ObsidianPlaybackService.updateNotification()
                        ObsidianPlaybackTileService.requestTileUpdate(appCtx)
                    }
                    val favTrack = trackToPersistFavorite
                    if (favTrack != null) {
                        val saved = runCatching {
                            ObsidianApplication.getRepositoryOrNull()?.toggleFavorite(favTrack)
                        }.getOrNull()
                        if (saved != null) {
                            withContext(Dispatchers.Main) {
                                pm.updateTrackMetadataOnly(saved)
                            }
                        }
                    }
                }
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }
}
