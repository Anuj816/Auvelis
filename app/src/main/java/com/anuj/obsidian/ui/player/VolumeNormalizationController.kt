package com.anuj.obsidian.ui.player

import android.content.Context
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.replaygain.ReplayGainEngine
import com.anuj.obsidian.data.local.JaudiotaggerHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Manages ReplayGain tag caching, album-vs-track loudness normalization multipliers,
 * and click-free software volume ramping across playback sessions.
 *
 * NOTE: We intentionally avoid attaching Android's legacy 16-bit fixed-point
 * `android.media.audiofx.LoudnessEnhancer` to our 32-bit float (`ENCODING_PCM_FLOAT`)
 * AudioTrack sessions. Attaching or toggling `LoudnessEnhancer.setTargetGain` mid-song
 * forces AudioFlinger to insert a fixed-point effect adapter into the float mixer track,
 * which causes audible mid-song digital cracks/pops and fixed-point clipping.
 */
class VolumeNormalizationController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val replayGainCache = ConcurrentHashMap<Long, Float>()
    private var activeEnhancerSessionId: Int = 0
    private var normalizationJob: Job? = null

    @Volatile
    private var lastAppliedVolume: Float = 1.0f

    @Volatile
    var isEnabled: Boolean = false
        private set

    fun clampPlaybackVolume(multiplier: Float): Float = multiplier.coerceIn(0.05f, 2.0f)

    fun computeTargetGainMillibels(gainDb: Float): Int = (gainDb * 100f).toInt().coerceIn(0, 1500)

    fun setEnabled(
        enabled: Boolean,
        currentTrackProvider: () -> DownloadedTrack?,
        explicitQueueProvider: () -> List<DownloadedTrack>,
        isShuffleEnabledProvider: () -> Boolean,
        onBaseVolumeUpdated: (Float) -> Unit
    ) {
        isEnabled = enabled
        if (!enabled) {
            releaseEnhancer()
        }
        applyNormalization(
            currentTrackProvider = currentTrackProvider,
            explicitQueueProvider = explicitQueueProvider,
            isShuffleEnabledProvider = isShuffleEnabledProvider,
            onBaseVolumeUpdated = onBaseVolumeUpdated
        )
    }

    fun onAudioSessionIdChanged(
        sessionId: Int,
        currentTrackProvider: () -> DownloadedTrack?,
        explicitQueueProvider: () -> List<DownloadedTrack>,
        isShuffleEnabledProvider: () -> Boolean,
        onBaseVolumeUpdated: (Float) -> Unit
    ) {
        if (sessionId <= 0) return
        if (activeEnhancerSessionId == sessionId) {
            return
        }
        activeEnhancerSessionId = sessionId

        if (isEnabled) {
            applyNormalization(
                currentTrackProvider = currentTrackProvider,
                explicitQueueProvider = explicitQueueProvider,
                isShuffleEnabledProvider = isShuffleEnabledProvider,
                onBaseVolumeUpdated = onBaseVolumeUpdated
            )
        } else {
            releaseEnhancer()
        }
    }

    fun applyNormalization(
        currentTrackProvider: () -> DownloadedTrack?,
        explicitQueueProvider: () -> List<DownloadedTrack>,
        isShuffleEnabledProvider: () -> Boolean,
        onBaseVolumeUpdated: (Float) -> Unit
    ) {
        normalizationJob?.cancel()
        if (!isEnabled) {
            lastAppliedVolume = 1.0f
            onBaseVolumeUpdated(1.0f)
            return
        }

        val track = currentTrackProvider()
        val queue = explicitQueueProvider()
        val isAlbumContext = ReplayGainEngine.isAlbumContext(
            track = track,
            queue = queue,
            isShuffleEnabled = isShuffleEnabledProvider()
        )

        normalizationJob = scope.safeLaunch("ApplyVolumeNormalization", Dispatchers.IO) {
            val multiplier = ReplayGainEngine.calculateVolumeMultiplier(
                context = context,
                track = track,
                isAlbumContext = isAlbumContext
            )
            if (track != null && !replayGainCache.containsKey(track.id)) {
                readTrackReplayGainDb(track)?.let { replayGainCache[track.id] = it }
            }

            val targetVolume = clampPlaybackVolume(multiplier).coerceIn(0.05f, 1.0f)
            withContext(Dispatchers.Main) {
                if (!isEnabled || currentTrackProvider()?.id != track?.id) return@withContext
                val startVolume = lastAppliedVolume
                val delta = targetVolume - startVolume
                if (abs(delta) > 0.015f) {
                    val steps = 10
                    for (step in 1..steps) {
                        if (!isEnabled || currentTrackProvider()?.id != track?.id) return@withContext
                        val interpolated = startVolume + delta * (step.toFloat() / steps.toFloat())
                        lastAppliedVolume = interpolated
                        onBaseVolumeUpdated(interpolated)
                        if (step < steps) {
                            delay(20L)
                        }
                    }
                } else {
                    lastAppliedVolume = targetVolume
                    onBaseVolumeUpdated(targetVolume)
                }
            }
        }
    }

    private fun readTrackReplayGainDb(track: DownloadedTrack): Float? {
        val path = track.localFilePath
        if (path.isBlank() ||
            path.startsWith("http://", ignoreCase = true) ||
            path.startsWith("https://", ignoreCase = true) ||
            path.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true) ||
            (track.loudnessLufs != null && track.loudnessLufs.isFinite())
        ) {
            return null
        }
        return try {
            val meta = JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = path,
                decodeArtworkBitmap = false,
                extractArtworkBytes = false
            )
            meta.replayGainTrackGain ?: meta.replayGainAlbumGain
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "VolumeNormalizationController.readTrackReplayGainDb")
            null
        }
    }

    fun releaseEnhancer() {
        normalizationJob?.cancel()
        normalizationJob = null
    }

    fun release() {
        releaseEnhancer()
        replayGainCache.clear()
    }
}
