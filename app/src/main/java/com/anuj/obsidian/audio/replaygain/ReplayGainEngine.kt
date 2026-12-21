package com.anuj.obsidian.audio.replaygain

import android.content.Context
import android.util.Log
import com.anuj.obsidian.data.local.JaudiotaggerHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * EBU R128 & ReplayGain 2.0 Dynamic Loudness Matching Engine.
 * 
 * Features:
 * - Computes exact linear amplitude multipliers based on ITU-R BS.1770 / EBU R128 loudness standards.
 * - Supports Track Gain, Album Gain, and Smart Auto-Context matching.
 * - Integrated true-peak ceiling limiter preventing digital clipping when applying positive gain.
 * - Configurable reference target loudness (-14 LUFS, -18 LUFS, -23 LUFS).
 */
enum class ReplayGainMode(val title: String, val description: String) {
    OFF("Disabled", "Play audio at raw recorded levels"),
    TRACK_GAIN("Track Gain", "Normalize each track independently for uniform volume"),
    ALBUM_GAIN("Album Gain", "Preserve artist-intended dynamic volume differences between album tracks"),
    SMART_AUTO("Smart Context", "Use Album Gain when playing continuous album tracks; use Track Gain for shuffled playlists")
}

data class ReplayGainInfo(
    val trackGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumGainDb: Float? = null,
    val albumPeak: Float? = null,
    val r128TrackGainDb: Float? = null,
    val r128AlbumGainDb: Float? = null
)

object ReplayGainEngine {
    private const val TAG = "ReplayGainEngine"
    
    // Default reference loudness: -18 LUFS (Audiophile standard, approx 89 dB SPL)
    var targetLufs: Float = -18.0f
    var preampDb: Float = 0.0f
    var preventClipping: Boolean = true
    var currentMode: ReplayGainMode = ReplayGainMode.SMART_AUTO

    private val cache = ConcurrentHashMap<Long, ReplayGainInfo>()

    /**
     * Extracts ReplayGain and R128 tags from metadata strings or tag fields.
     */
    fun parseReplayGainInfo(context: Context?, track: DownloadedTrack): ReplayGainInfo {
        cache[track.id]?.let { return it }

        val isMainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        if (isMainThread) {
            // Never block the main UI thread with Jaudiotagger file I/O; return default and let IO thread populate cache
            return ReplayGainInfo()
        }

        var tGain: Float? = null
        var tPeak: Float? = null
        var aGain: Float? = null
        var aPeak: Float? = null
        var r128TGain: Float? = null
        var r128AGain: Float? = null

        val path = track.localFilePath
        val alreadyHasLufs = track.loudnessLufs != null && track.loudnessLufs.isFinite()
        val isRemoteUrl = path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)

        if (context != null && path.isNotBlank() && !isRemoteUrl && !alreadyHasLufs) {
            try {
                val meta = JaudiotaggerHelper.readDetailedMetadata(
                    context = context,
                    filePathOrUri = path,
                    decodeArtworkBitmap = false,
                    extractArtworkBytes = false
                )
                tGain = meta.replayGainTrackGain
                aGain = meta.replayGainAlbumGain
                tPeak = meta.replayGainTrackPeak
                aPeak = meta.replayGainAlbumPeak
                r128TGain = meta.r128TrackGain
                r128AGain = meta.r128AlbumGain
            } catch (e: Throwable) {
                Log.w(TAG, "Error parsing ReplayGain for ${track.title}: ${e.message}")
            }
        }

        val info = ReplayGainInfo(
            trackGainDb = tGain,
            trackPeak = tPeak,
            albumGainDb = aGain,
            albumPeak = aPeak,
            r128TrackGainDb = r128TGain,
            r128AlbumGainDb = r128AGain
        )
        if (cache.size > 2000) {
            cache.clear()
        }
        cache[track.id] = info
        return info
    }

    const val MIN_GAIN_DB = -24.0f
    const val MAX_GAIN_DB = 12.0f
    private const val MIN_PREAMP_DB = -12.0f
    private const val MAX_PREAMP_DB = 12.0f

    internal fun sanitizeGainDb(rawDb: Float?): Float? {
        if (rawDb == null || !rawDb.isFinite()) return null
        return rawDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    internal fun sanitizePeak(rawPeak: Float?): Float? {
        if (rawPeak == null || !rawPeak.isFinite() || rawPeak <= 0.0f) return null
        return rawPeak.coerceIn(0.01f, 100.0f)
    }

    /**
     * Single album-context rule shared by the single-deck normalizer and dual-deck AutoMix:
     * continuous album playback (queue empty or all same album) only counts while shuffle is off.
     */
    fun isAlbumContext(
        track: DownloadedTrack?,
        queue: List<DownloadedTrack>,
        isShuffleEnabled: Boolean
    ): Boolean {
        if (track == null || isShuffleEnabled) return false
        if (queue.isEmpty()) return true
        return queue.all { it.album == track.album }
    }

    /**
     * Computes the linear volume multiplier (0.05 .. 3.0) for the given track.
     */
    fun calculateVolumeMultiplier(
        context: Context?,
        track: DownloadedTrack?,
        isAlbumContext: Boolean,
        mode: ReplayGainMode = currentMode,
        customPreampDb: Float = preampDb
    ): Float {
        if (track == null || mode == ReplayGainMode.OFF) return 1.0f

        val info = parseReplayGainInfo(context, track)

        // Select gain in dB (embedded tags first, then scanned EBU R128 DB telemetry)
        val rawTaggedGainDb: Float? = when (mode) {
            ReplayGainMode.OFF -> 0.0f
            ReplayGainMode.TRACK_GAIN -> sanitizeGainDb(info.r128TrackGainDb) ?: sanitizeGainDb(info.trackGainDb)
            ReplayGainMode.ALBUM_GAIN -> sanitizeGainDb(info.r128AlbumGainDb)
                ?: sanitizeGainDb(info.albumGainDb)
                ?: sanitizeGainDb(info.trackGainDb)
            ReplayGainMode.SMART_AUTO -> {
                if (isAlbumContext) {
                    sanitizeGainDb(info.r128AlbumGainDb)
                        ?: sanitizeGainDb(info.albumGainDb)
                        ?: sanitizeGainDb(info.trackGainDb)
                } else {
                    sanitizeGainDb(info.r128TrackGainDb) ?: sanitizeGainDb(info.trackGainDb)
                }
            }
        }

        val safeTargetLufs = if (targetLufs.isFinite()) targetLufs.coerceIn(-30.0f, -5.0f) else -18.0f
        val gainDb: Float? = rawTaggedGainDb ?: track.loudnessLufs?.takeIf { it.isFinite() }?.let { lufs ->
            sanitizeGainDb(safeTargetLufs - lufs)
        }

        val scannedPeakLinear = track.truePeakDb?.takeIf { it.isFinite() }?.let { peakDb ->
            val clampedPeakDb = peakDb.coerceIn(-60.0f, 20.0f)
            sanitizePeak(10.0.pow((clampedPeakDb / 20.0).toDouble()).toFloat())
        }
        val peak: Float = sanitizePeak(if (isAlbumContext) info.albumPeak else info.trackPeak)
            ?: sanitizePeak(info.trackPeak)
            ?: scannedPeakLinear
            ?: 1.0f

        if (gainDb == null || !gainDb.isFinite()) {
            return 1.0f
        }

        // Apply sanitized preamp and clamp total gain within [-24 dB, +12 dB]
        val safePreampDb = if (customPreampDb.isFinite()) {
            customPreampDb.coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)
        } else {
            0.0f
        }
        val totalGainDb = (gainDb + safePreampDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)

        // Convert dB to linear scale: 10^(dB / 20)
        var linearMultiplier = 10.0.pow((totalGainDb / 20.0).toDouble()).toFloat()
        if (!linearMultiplier.isFinite()) {
            return 1.0f
        }

        // Anti-Clipping Peak Limiter Ceiling (Limit to 0.999f full scale)
        if (preventClipping && peak.isFinite() && peak > 0.0f) {
            val maxAllowedMultiplier = 0.999f / peak
            if (maxAllowedMultiplier.isFinite() && linearMultiplier > maxAllowedMultiplier) {
                linearMultiplier = maxAllowedMultiplier
            }
        }

        if (!linearMultiplier.isFinite()) {
            return 1.0f
        }
        return linearMultiplier.coerceIn(0.05f, 3.0f)
    }
}

