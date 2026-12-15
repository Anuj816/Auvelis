package com.anuj.obsidian.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import androidx.media3.common.MediaMetadata
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/**
 * Isolated active-track artwork pinning, software ARGB_8888 normalization, JPEG byte cache,
 * and Media3 MediaMetadata builder extracted from ObsidianPlaybackService.
 * Guarantees lockscreen/notification album art never flickers or disappears across synced lyric ticks.
 */
internal class PlaybackServiceArtworkCoordinator(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val notificationProviderSupplier: () -> MediaNotificationManager?,
    private val scheduleCoalescedNotificationUpdate: () -> Unit,
    private val forceUpdateNotification: () -> Unit
) {
    private val stateLock = Any()
    private var artworkLoadJob: Job? = null

    @Volatile var cachedLiveMetaKey: String? = null
    @Volatile private var cachedLiveMediaMetadata: MediaMetadata? = null
    @Volatile private var cachedArtTrackIdentity: String? = null
    @Volatile private var cachedArtTrack: DownloadedTrack? = null
    @Volatile private var cachedArtBitmap: Bitmap? = null
    @Volatile var cachedArtIsFallback: Boolean = false
        private set
    @Volatile private var cachedArtJpegKey: String? = null
    @Volatile private var cachedArtJpegBytes: ByteArray? = null
    @Volatile private var pendingArtJpegKey: String? = null
    @Volatile private var pendingArtLoadTrackKey: String? = null

    fun buildTrackArtIdentity(track: DownloadedTrack): String =
        "${track.id}_${track.localFilePath}_${track.albumArtUrl}_${track.title}_${track.artist}"

    fun isArtworkLoadingFor(track: DownloadedTrack): Boolean {
        val identity = buildTrackArtIdentity(track)
        return synchronized(stateLock) {
            pendingArtLoadTrackKey == identity && artworkLoadJob?.isActive == true
        }
    }

    fun invalidateLiveMetaCache() {
        synchronized(stateLock) {
            cachedLiveMetaKey = null
        }
    }

    fun clear() {
        val jobToCancel = synchronized(stateLock) {
            val j = artworkLoadJob
            artworkLoadJob = null
            cachedArtBitmap = null
            cachedArtTrack = null
            cachedArtTrackIdentity = null
            cachedArtIsFallback = false
            cachedArtJpegBytes = null
            cachedArtJpegKey = null
            cachedLiveMetaKey = null
            cachedLiveMediaMetadata = null
            pendingArtJpegKey = null
            pendingArtLoadTrackKey = null
            j
        }
        jobToCancel?.cancel()
    }

    private fun toSafeSoftwareArgb8888(bitmap: Bitmap): Bitmap {
        val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        return if (isHardware || bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.isMutable) {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: bitmap
        } else {
            bitmap
        }
    }

    fun pinTrackArtwork(trackIdentity: String, bitmap: Bitmap, isFallback: Boolean, track: DownloadedTrack? = null): Bitmap? {
        if (bitmap.isRecycled) return null
        val safeBmp = toSafeSoftwareArgb8888(bitmap)
        if (safeBmp.isRecycled) return null
        return synchronized(stateLock) {
            val sameTrack = cachedArtTrackIdentity == trackIdentity
            val existing = cachedArtBitmap
            if (sameTrack && isFallback && !cachedArtIsFallback && existing != null && !existing.isRecycled) {
                return@synchronized existing
            }
            cachedArtTrackIdentity = trackIdentity
            if (track != null) {
                cachedArtTrack = track
            }
            cachedArtBitmap = safeBmp
            cachedArtIsFallback = isFallback
            safeBmp
        }
    }

    fun getPinnedArtworkTrack(): DownloadedTrack? = synchronized(stateLock) { cachedArtTrack }

    fun getPinnedArtworkBitmap(track: DownloadedTrack?): Bitmap? {
        if (track == null) return null
        val identity = buildTrackArtIdentity(track)
        return synchronized(stateLock) {
            val bmp = cachedArtBitmap?.takeIf { !it.isRecycled } ?: return@synchronized null
            if (cachedArtTrackIdentity == identity) bmp else null
        }
    }

    fun hasReadyEncodedArtworkFor(track: DownloadedTrack?): Boolean {
        if (track == null) return false
        val identity = buildTrackArtIdentity(track)
        return synchronized(stateLock) {
            !cachedArtIsFallback &&
                cachedArtTrackIdentity == identity &&
                cachedArtJpegBytes?.isNotEmpty() == true &&
                (cachedArtJpegKey?.startsWith("${identity}_") == true)
        }
    }

    fun isOwnFallbackJpegBytes(track: DownloadedTrack?, bytes: ByteArray?): Boolean {
        if (track == null || bytes == null) return false
        val identity = buildTrackArtIdentity(track)
        val cached = synchronized(stateLock) {
            if (!cachedArtIsFallback || cachedArtTrackIdentity != identity) return@synchronized null
            cachedArtJpegBytes
        } ?: return false
        return cached === bytes || cached.contentEquals(bytes)
    }

    private fun encodeBitmapToJpegBytes(bitmap: Bitmap): ByteArray? {
        return runCatching {
            if (bitmap.isRecycled) return null
            val safeBmp = toSafeSoftwareArgb8888(bitmap)
            val baos = ByteArrayOutputStream()
            if (safeBmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)) {
                baos.toByteArray().takeIf { it.isNotEmpty() }
            } else null
        }.getOrNull()
    }

    fun onTrackArtworkLoaded(
        track: DownloadedTrack,
        bitmap: Bitmap,
        isFallback: Boolean = false,
        preEncodedJpegBytes: ByteArray? = null
    ) {
        if (bitmap.isRecycled) return
        val trackIdentity = buildTrackArtIdentity(track)
        val activeNow = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
        if (activeNow != null && buildTrackArtIdentity(activeNow) != trackIdentity && !isFallback) {
            return
        }
        if (isFallback && cachedArtTrackIdentity == trackIdentity && !cachedArtIsFallback && cachedArtBitmap?.isRecycled == false) {
            return
        }
        val pinned = pinTrackArtwork(trackIdentity, bitmap, isFallback, track) ?: return
        val artKey = "${trackIdentity}_${if (isFallback) "fb" else "real"}_${pinned.generationId}"
        var jobToCancel: Job? = null
        var handledEarly = false
        synchronized(stateLock) {
            if (!isFallback) {
                jobToCancel = artworkLoadJob
                artworkLoadJob = null
            }
            if (preEncodedJpegBytes != null && preEncodedJpegBytes.isNotEmpty()) {
                cachedArtTrackIdentity = trackIdentity
                cachedArtJpegKey = artKey
                cachedArtJpegBytes = preEncodedJpegBytes
                cachedLiveMetaKey = null
                handledEarly = true
            } else if (cachedArtTrackIdentity == trackIdentity && cachedArtJpegKey == artKey && cachedArtJpegBytes != null) {
                cachedLiveMetaKey = null
                handledEarly = true
            } else if (pendingArtJpegKey == artKey) {
                return
            } else {
                pendingArtJpegKey = artKey
            }
        }
        jobToCancel?.cancel()
        if (handledEarly) {
            scheduleCoalescedNotificationUpdate()
            return
        }

        serviceScope.launch(Dispatchers.IO) {
            try {
                val encoded = encodeBitmapToJpegBytes(pinned)
                if (encoded != null) {
                    if (!isFallback) {
                        val memKey = FastAlbumArtHelper.buildTrackCacheKey(track, "384")
                        FastAlbumArtHelper.putMemoryCachedBitmap(memKey, pinned)
                    }
                    val current = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    if (current != null && buildTrackArtIdentity(current) != trackIdentity) {
                        return@launch
                    }
                    val committed = synchronized(stateLock) {
                        val canCommit = cachedArtTrackIdentity != trackIdentity ||
                            !isFallback ||
                            cachedArtIsFallback ||
                            cachedArtJpegBytes == null
                        if (canCommit) {
                            cachedArtTrackIdentity = trackIdentity
                            cachedArtJpegKey = artKey
                            cachedArtJpegBytes = encoded
                            cachedLiveMetaKey = null
                        }
                        canCommit
                    }
                    if (committed) {
                        scheduleCoalescedNotificationUpdate()
                    }
                }
            } finally {
                synchronized(stateLock) {
                    if (pendingArtJpegKey == artKey) {
                        pendingArtJpegKey = null
                    }
                }
            }
        }
    }

    private fun ensureTrackArtworkLoadedAsync(cur: DownloadedTrack) {
        val trackIdentity = buildTrackArtIdentity(cur)
        val previousJob = synchronized(stateLock) {
            if (pendingArtLoadTrackKey == trackIdentity && artworkLoadJob?.isActive == true) {
                return
            }
            val prev = artworkLoadJob
            pendingArtLoadTrackKey = trackIdentity
            prev
        }
        previousJob?.cancel()
        val launched = serviceScope.launch(Dispatchers.IO) {
            try {
                var loadedBmp = FastAlbumArtHelper.findWarmBitmapForNotification(context, cur, 384)
                    ?.takeIf { !it.isRecycled }
                    ?: FastAlbumArtHelper.getArtworkBitmap(context, cur, targetSize = 384)
                    ?.takeIf { !it.isRecycled }
                if (loadedBmp == null) {
                    val req = ImageRequest.Builder(context)
                        .data(cur)
                        .memoryCacheKey("notif_art_${cur.id}_${cur.albumArtUrl.hashCode()}")
                        .size(384, 384)
                        .allowHardware(false)
                        .allowRgb565(false)
                        .precision(Precision.INEXACT)
                        .crossfade(false)
                        .build()
                    val res = context.imageLoader.execute(req)
                    loadedBmp = (res.drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
                }
                val isFallback = (loadedBmp == null)
                val finalBmp = loadedBmp ?: FastAlbumArtHelper.getOrCreateFallbackNotificationBitmap(context)
                if (finalBmp != null && !finalBmp.isRecycled) {
                    val latestBeforeCommit = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    if (latestBeforeCommit != null && buildTrackArtIdentity(latestBeforeCommit) != trackIdentity) {
                        return@launch
                    }
                    val skipFallback = synchronized(stateLock) {
                        isFallback && cachedArtTrackIdentity == trackIdentity && !cachedArtIsFallback && cachedArtBitmap?.isRecycled == false
                    }
                    if (skipFallback) {
                        return@launch
                    }
                    val safeBmp = toSafeSoftwareArgb8888(finalBmp)
                    val encoded = encodeBitmapToJpegBytes(safeBmp)
                    val latestAfterEncode = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    if (latestAfterEncode != null && buildTrackArtIdentity(latestAfterEncode) != trackIdentity) {
                        return@launch
                    }
                    val pinned = pinTrackArtwork(trackIdentity, safeBmp, isFallback) ?: return@launch
                    if (!isFallback) {
                        val memKey = FastAlbumArtHelper.buildTrackCacheKey(cur, "384")
                        FastAlbumArtHelper.putMemoryCachedBitmap(memKey, pinned)
                    }
                    if (encoded != null) {
                        val artKey = "${trackIdentity}_${if (isFallback) "fb" else "real"}_${pinned.generationId}"
                        synchronized(stateLock) {
                            cachedArtTrackIdentity = trackIdentity
                            cachedArtJpegKey = artKey
                            cachedArtJpegBytes = encoded
                            cachedLiveMetaKey = null
                        }
                    }
                    // Always refresh: even when JPEG encoding failed, the pinned bitmap
                    // must reach the notification via the provider path this frame.
                    notificationProviderSupplier()?.onTrackArtworkReady(cur, pinned, isFallback = isFallback)
                    scheduleCoalescedNotificationUpdate()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "PlaybackServiceArtworkCoordinator.ensureTrackArtworkLoadedAsync")
            } finally {
                synchronized(stateLock) {
                    if (pendingArtLoadTrackKey == trackIdentity) {
                        pendingArtLoadTrackKey = null
                    }
                }
            }
        }
        synchronized(stateLock) {
            artworkLoadJob = launched
        }
    }

    fun buildLiveSessionMediaMetadata(cur: DownloadedTrack): MediaMetadata {
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        val posMs = runCatching { pm?.getCurrentPositionMs()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
        val liveLyricsEnabled = runCatching {
            ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
        }.getOrDefault(true)
        val offsetMs = KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, cur.id)
        val shiftedPosMs = (posMs + offsetMs).coerceAtLeast(0L)
        val provider = notificationProviderSupplier()
        val preParsed = if (liveLyricsEnabled && cur.lyrics.isNotBlank()) {
            provider?.getParsedLyricsForTrack(cur)
        } else null
        val liveSubtitle = MediaNotificationManager.resolveNotificationSubtitle(
            track = cur,
            positionMs = shiftedPosMs,
            liveLyricsEnabled = liveLyricsEnabled,
            preParsedLines = preParsed
        )
        val trackIdentity = buildTrackArtIdentity(cur)

        val fastCachedReal = synchronized(stateLock) {
            val bytes = cachedArtJpegBytes?.takeIf { candidate ->
                candidate.isNotEmpty() &&
                    !cachedArtIsFallback &&
                    cachedArtTrackIdentity == trackIdentity &&
                    (cachedArtJpegKey?.startsWith("${trackIdentity}_") == true)
            }
            if (bytes != null) {
                bytes to cachedArtJpegKey.orEmpty()
            } else null
        }

        val bestRealBmp: Bitmap?
        val jpegBytes: ByteArray?
        val artGenTag: String
        val isFallbackNow: Boolean
        val shouldScheduleEncode: String?
        if (fastCachedReal != null) {
            bestRealBmp = null
            jpegBytes = fastCachedReal.first
            artGenTag = fastCachedReal.second
            isFallbackNow = false
            shouldScheduleEncode = null
        } else {
            val pinnedBmp = getPinnedArtworkBitmap(cur)
            val providerBmp = provider?.getCurrentArtworkBitmap(cur)?.takeIf { !it.isRecycled }
            val memBmp = FastAlbumArtHelper.findWarmBitmapForNotification(context, cur, 384)?.takeIf { !it.isRecycled }
            val isCurrentlyFallbackSnapshot = synchronized(stateLock) { cachedArtIsFallback }
            bestRealBmp = when {
                pinnedBmp != null && !isCurrentlyFallbackSnapshot -> pinnedBmp
                providerBmp != null -> pinTrackArtwork(trackIdentity, providerBmp, isFallback = false)
                memBmp != null -> pinTrackArtwork(trackIdentity, memBmp, isFallback = false)
                else -> pinnedBmp
            }

            val quad = synchronized(stateLock) {
                val bytes = cachedArtJpegBytes?.takeIf { candidate ->
                    candidate.isNotEmpty() &&
                        cachedArtTrackIdentity == trackIdentity &&
                        (cachedArtJpegKey?.startsWith("${trackIdentity}_") == true)
                }
                var encodeTag: String? = null
                if (bytes == null && bestRealBmp != null) {
                    val candidateTag = "${trackIdentity}_${if (cachedArtIsFallback) "fb" else "real"}_${bestRealBmp.generationId}"
                    if (pendingArtJpegKey != candidateTag) {
                        pendingArtJpegKey = candidateTag
                        encodeTag = candidateTag
                    }
                }
                val gen = if (bytes != null) cachedArtJpegKey.orEmpty() else "noart"
                QuadTuple(bytes, gen, cachedArtIsFallback, encodeTag)
            }
            jpegBytes = quad.first
            artGenTag = quad.second
            isFallbackNow = quad.third
            shouldScheduleEncode = quad.fourth
        }
        if (shouldScheduleEncode != null && bestRealBmp != null) {
            val bmpSnapshot = bestRealBmp
            val artTag = shouldScheduleEncode
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val encodedAsync = encodeBitmapToJpegBytes(bmpSnapshot)
                    if (encodedAsync != null) {
                        val committed = synchronized(stateLock) {
                            val canCommit = cachedArtTrackIdentity != trackIdentity ||
                                !cachedArtIsFallback ||
                                cachedArtJpegBytes == null
                            if (canCommit) {
                                cachedArtTrackIdentity = trackIdentity
                                cachedArtJpegKey = artTag
                                cachedArtJpegBytes = encodedAsync
                                cachedLiveMetaKey = null
                            }
                            canCommit
                        }
                        if (committed) {
                            val current = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                            if (current != null && buildTrackArtIdentity(current) == trackIdentity) {
                                scheduleCoalescedNotificationUpdate()
                            }
                        }
                    }
                } finally {
                    synchronized(stateLock) {
                        if (pendingArtJpegKey == artTag) {
                            pendingArtJpegKey = null
                        }
                    }
                }
            }
        }
        val metaKey = "${trackIdentity}_${cur.album}_${artGenTag}_$liveSubtitle"
        synchronized(stateLock) {
            val existing = cachedLiveMediaMetadata
            if (existing != null && metaKey == cachedLiveMetaKey) {
                return existing
            }
        }
        val durMs = runCatching {
            val sec = pm?.getDurationSeconds() ?: 0
            if (sec > 0) sec * 1000L else cur.durationSeconds.coerceAtLeast(0) * 1000L
        }.getOrDefault(0L)
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(cur.title)
            .setDisplayTitle(cur.title)
            .setArtist(liveSubtitle)
            .setSubtitle(liveSubtitle)
            .setAlbumTitle(cur.album)
            .setIsPlayable(true)
        if (durMs > 0L) {
            metaBuilder.setDurationMs(durMs)
        }
        if (jpegBytes != null) {
            metaBuilder.setArtworkData(jpegBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            if (isFallbackNow) {
                ensureTrackArtworkLoadedAsync(cur)
            }
        } else {
            val canonicalArtUri = Uri.parse(ObsidianMediaItemFactory.buildCanonicalArtworkUri(cur))
            metaBuilder.setArtworkUri(canonicalArtUri)
            if (bestRealBmp == null || isFallbackNow) {
                ensureTrackArtworkLoadedAsync(cur)
            }
        }
        val built = metaBuilder.build()
        synchronized(stateLock) {
            cachedLiveMetaKey = metaKey
            cachedLiveMediaMetadata = built
        }
        return built
    }

    private data class QuadTuple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
