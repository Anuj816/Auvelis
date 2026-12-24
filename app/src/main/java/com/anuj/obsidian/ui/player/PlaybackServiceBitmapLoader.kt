package com.anuj.obsidian.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
internal class PlaybackServiceBitmapLoader(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val artworkCoordinator: PlaybackServiceArtworkCoordinator,
    private val notificationProviderSupplier: () -> MediaNotificationManager?
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = true

    private fun ensureSafeArgb8888(bitmap: Bitmap): Bitmap {
        return SafeArtworkBitmapHelper.ensureBoundedArgb8888(
            source = bitmap,
            maxDimPx = SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
        ) ?: bitmap
    }

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        // Zero-latency synchronous hit: check pinned active-track artwork, MediaNotificationManager
        // artwork, and FastAlbumArtHelper RAM cache FIRST so Media3's MediaSessionLegacyStub
        // ALWAYS preserves METADATA_KEY_ALBUM_ART on the exact same frame when live synced
        // lyrics update the subtitle — never emitting an intermediate artworkBitmap = null frame.
        val activeTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
        if (activeTrack != null) {
            val trackIdentity = artworkCoordinator.buildTrackArtIdentity(activeTrack)
            val pinned = artworkCoordinator.getPinnedArtworkBitmap(activeTrack)
            if (pinned != null && !pinned.isRecycled && !artworkCoordinator.cachedArtIsFallback) {
                return SettableFuture.create<Bitmap>().apply {
                    set(ensureSafeArgb8888(pinned))
                }
            }
            val fromProvider = notificationProviderSupplier()?.getCurrentArtworkBitmap(activeTrack)?.takeIf { !it.isRecycled }
            if (fromProvider != null) {
                artworkCoordinator.pinTrackArtwork(trackIdentity, fromProvider, isFallback = false)
                return SettableFuture.create<Bitmap>().apply {
                    set(ensureSafeArgb8888(fromProvider))
                }
            }
            val cached = FastAlbumArtHelper.findWarmBitmapForNotification(context, activeTrack, 384)?.takeIf { !it.isRecycled }
            if (cached != null) {
                artworkCoordinator.pinTrackArtwork(trackIdentity, cached, isFallback = false)
                return SettableFuture.create<Bitmap>().apply {
                    set(ensureSafeArgb8888(cached))
                }
            }
        }

        val data = metadata.artworkData
        if (data != null && data.isNotEmpty()) {
            // Always downsample embedded metadata bytes (max 384px) so huge cover art never
            // triggers TransactionTooLargeException over MediaSession/Notification Binder.
            if (data.size <= 512 * 1024) {
                val decodedNow = SafeArtworkBitmapHelper.decodeDownsampledBytes(
                    data = data,
                    maxDimPx = SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
                )
                if (decodedNow != null) {
                    if (activeTrack != null && !artworkCoordinator.isOwnFallbackJpegBytes(activeTrack, data)) {
                        artworkCoordinator.pinTrackArtwork(
                            artworkCoordinator.buildTrackArtIdentity(activeTrack),
                            decodedNow,
                            isFallback = false
                        )
                    }
                    return SettableFuture.create<Bitmap>().apply {
                        set(decodedNow)
                    }
                }
            }
            return decodeBitmap(data)
        }

        if (activeTrack != null) {
            val pinnedFallback = artworkCoordinator.getPinnedArtworkBitmap(activeTrack)
            if (pinnedFallback != null && !pinnedFallback.isRecycled) {
                return SettableFuture.create<Bitmap>().apply {
                    set(ensureSafeArgb8888(pinnedFallback))
                }
            }
        }

        val uri = metadata.artworkUri
        if (uri != null) {
            return loadBitmap(uri)
        }
        return null
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                val bitmap = SafeArtworkBitmapHelper.decodeDownsampledBytes(
                    data = data,
                    maxDimPx = SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
                )
                if (bitmap != null && !bitmap.isRecycled) {
                    future.set(bitmap)
                } else {
                    // Embedded bytes failed to decode: fall back to the helper's
                    // file/online artwork (or placeholder) instead of dropping art entirely.
                    val activeTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    val helperBmp = activeTrack?.let {
                        FastAlbumArtHelper.getArtworkBitmap(context, it, targetSize = 384)
                    }?.takeIf { !it.isRecycled }
                    val fallbackBmp = helperBmp ?: FastAlbumArtHelper.getOrCreateFallbackNotificationBitmap(context)
                    if (fallbackBmp != null && !fallbackBmp.isRecycled) {
                        future.set(ensureSafeArgb8888(fallbackBmp))
                    } else {
                        future.setException(IllegalArgumentException("Decode failed"))
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (oom: OutOfMemoryError) {
                ObsidianCrashLogger.logException(oom, "PlaybackServiceBitmapLoader.decodeBitmap")
                future.setException(oom)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "PlaybackServiceBitmapLoader.decodeBitmap")
                future.setException(e)
            }
        }
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()

        serviceScope.launch(Dispatchers.IO) {
            try {
                val activeTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                val uriTrackId = runCatching { uri.getQueryParameter("trackId")?.toLongOrNull() }.getOrNull() ?: 0L
                val uriTitle = runCatching { uri.getQueryParameter("title") }.getOrNull().orEmpty()
                val uriArtist = runCatching { uri.getQueryParameter("artist") }.getOrNull().orEmpty()
                val uriArtUrl = runCatching { uri.getQueryParameter("art") }.getOrNull() ?: uri.toString()
                val uriFilePath = runCatching { uri.getQueryParameter("path") }.getOrNull().orEmpty()

                // Always prioritize the currently playing track so old or prebuffered next tracks never leak into MediaSession
                val dbTrack = if (activeTrack == null && uriTrackId > 0L) {
                    runCatching { ObsidianApplication.database.trackDao().getTrackById(uriTrackId) }.getOrNull()
                } else null
                val targetTrack = activeTrack ?: dbTrack ?: DownloadedTrack(
                    id = uriTrackId,
                    title = uriTitle,
                    artist = uriArtist,
                    album = "",
                    durationSeconds = 0,
                    albumArtUrl = uriArtUrl,
                    localFilePath = uriFilePath
                )
                val targetKey = "${targetTrack.id}_${targetTrack.localFilePath}_${targetTrack.title}_${targetTrack.artist}"

                val fastBmp = FastAlbumArtHelper.findWarmBitmapForNotification(context, targetTrack, 384)
                    ?.takeIf { !it.isRecycled }
                    ?: FastAlbumArtHelper.getArtworkBitmap(context, targetTrack, targetSize = 384)
                if (fastBmp != null && !fastBmp.isRecycled) {
                    val latest = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    val latestKey = latest?.let { "${it.id}_${it.localFilePath}_${it.title}_${it.artist}" }
                    if (latestKey == null || latestKey == targetKey) {
                        future.set(ensureSafeArgb8888(fastBmp))
                    } else {
                        val latestBmp = FastAlbumArtHelper.getArtworkBitmap(context, latest, targetSize = 384)
                        if (latestBmp != null && !latestBmp.isRecycled) {
                            future.set(ensureSafeArgb8888(latestBmp))
                        } else {
                            future.setException(Exception("Track changed during bitmap load"))
                        }
                    }
                    return@launch
                }

                val imageLoader = context.imageLoader
                val request = ImageRequest.Builder(context)
                    .data(targetTrack)
                    .memoryCacheKey("notif_art_${targetTrack.id}_${targetTrack.albumArtUrl.hashCode()}")
                    .size(384, 384)
                    .allowHardware(false)
                    .allowRgb565(false)
                    .precision(Precision.INEXACT)
                    .crossfade(false)
                    .build()

                val result = imageLoader.execute(request)
                var bitmap = (result.drawable as? BitmapDrawable)?.bitmap

                if ((bitmap == null || bitmap.isRecycled) && uriArtUrl.isNotBlank() && !uriArtUrl.startsWith("obsidian://")) {
                    val fallbackUrlReq = ImageRequest.Builder(context)
                        .data(FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(uriArtUrl))
                        .size(384, 384)
                        .allowHardware(false)
                        .allowRgb565(false)
                        .precision(Precision.INEXACT)
                        .crossfade(false)
                        .build()
                    val urlRes = imageLoader.execute(fallbackUrlReq)
                    bitmap = (urlRes.drawable as? BitmapDrawable)?.bitmap
                }

                val latest = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                val latestKey = latest?.let { "${it.id}_${it.localFilePath}_${it.title}_${it.artist}" }
                if (latestKey != null && latestKey != targetKey) {
                    val latestBmp = FastAlbumArtHelper.getArtworkBitmap(context, latest, targetSize = 384)
                    if (latestBmp != null && !latestBmp.isRecycled) {
                        future.set(ensureSafeArgb8888(latestBmp))
                        return@launch
                    }
                }

                if (bitmap != null && !bitmap.isRecycled) {
                    FastAlbumArtHelper.putMemoryCachedBitmap(
                        FastAlbumArtHelper.buildTrackCacheKey(targetTrack, "384"),
                        bitmap
                    )
                    future.set(ensureSafeArgb8888(bitmap))
                } else {
                    val fallbackBmp = FastAlbumArtHelper.getOrCreateFallbackNotificationBitmap(context)
                    if (fallbackBmp != null && !fallbackBmp.isRecycled) {
                        future.set(ensureSafeArgb8888(fallbackBmp))
                    } else {
                        future.setException(Exception("Artwork decode returned null"))
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (oom: OutOfMemoryError) {
                ObsidianCrashLogger.logException(oom, "PlaybackServiceBitmapLoader.loadBitmap")
                future.setException(oom)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "PlaybackServiceBitmapLoader.loadBitmap")
                future.setException(e)
            }
        }
        return future
    }
}
