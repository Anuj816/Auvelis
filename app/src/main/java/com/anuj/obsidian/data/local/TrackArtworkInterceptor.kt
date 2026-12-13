package com.anuj.obsidian.data.local

import android.content.Context
import android.net.Uri
import coil.intercept.Interceptor
import coil.request.ImageResult
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import java.io.File
import kotlinx.coroutines.launch

class TrackArtworkInterceptor(private val context: Context) : Interceptor {

    companion object {
        private val requestCounter = java.util.concurrent.atomic.AtomicInteger(0)
        private val lastCleanupCheckMs = java.util.concurrent.atomic.AtomicLong(0L)
        private const val CLEANUP_COOLDOWN_MS = 180_000L
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        // Enforce 500 MB auto reset guard periodically without contending with active list scrolling
        if (requestCounter.incrementAndGet() % 120 == 0 &&
            !com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isListScrollingActive
        ) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val prevMs = lastCleanupCheckMs.get()
            if (nowMs - prevMs >= CLEANUP_COOLDOWN_MS && lastCleanupCheckMs.compareAndSet(prevMs, nowMs)) {
                com.anuj.obsidian.ObsidianApplication.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        com.anuj.obsidian.util.ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context)
                    } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        android.util.Log.e("TrackArtworkInterceptor", "Storage cleanup failed: ${e.message}")
                    }
                }
            }
        }

        val request = chain.request
        val data = request.data

        val isOffline = com.anuj.obsidian.data.remote.ObsidianHttpClient.isAppOfflineMode ||
            !com.anuj.obsidian.util.NetworkReachabilityObserver.isNetworkAvailable

        suspend fun proceedOptimized(resolvedData: Any, isThumbnailRequest: Boolean = false): ImageResult {
            val isHttpData = (resolvedData is String && (resolvedData.startsWith("http://") || resolvedData.startsWith("https://"))) ||
                (resolvedData is Uri && (resolvedData.scheme == "http" || resolvedData.scheme == "https"))
            val budget = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
            // Never call builder.size(...) inside a Coil Interceptor: modifying request.sizeResolver
            // triggers IllegalStateException in RealInterceptorChain.checkRequest. Always use chain.withSize(...).
            val newRequest = request.newBuilder()
                .data(resolvedData)
                .allowRgb565(true)
                .memoryCachePolicy(request.memoryCachePolicy)
                .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                .networkCachePolicy(
                    if (isOffline && isHttpData) coil.request.CachePolicy.DISABLED else request.networkCachePolicy
                )
                .precision(coil.size.Precision.INEXACT)
                .crossfade(false)
                .build()

            val tierMaxEdgePx = if (isThumbnailRequest) {
                budget.coilThumbBitmapPx.coerceIn(160, 320)
            } else {
                budget.coilMaxBitmapPx.coerceIn(512, 1024)
            }
            val effectiveChain = if (chain.size == coil.size.Size.ORIGINAL) {
                chain.withSize(coil.size.Size(tierMaxEdgePx, tierMaxEdgePx))
            } else {
                val reqW = (chain.size.width as? coil.size.Dimension.Pixels)?.px
                val reqH = (chain.size.height as? coil.size.Dimension.Pixels)?.px
                if ((reqW != null && reqW > tierMaxEdgePx) || (reqH != null && reqH > tierMaxEdgePx)) {
                    chain.withSize(
                        coil.size.Size(
                            (reqW ?: tierMaxEdgePx).coerceAtMost(tierMaxEdgePx),
                            (reqH ?: tierMaxEdgePx).coerceAtMost(tierMaxEdgePx)
                        )
                    )
                } else {
                    chain
                }
            }
            return effectiveChain.proceed(newRequest)
        }

        suspend fun proceedWithFallbackUrls(
            primaryUrl: String,
            isThumbnailRequest: Boolean
        ): ImageResult {
            val primaryResult = proceedOptimized(primaryUrl, isThumbnailRequest)
            if (primaryResult !is coil.request.ErrorResult || isOffline) {
                return primaryResult
            }
            val fallbacks = FastAlbumArtOnlineAndFallbackHelper.buildArtworkFallbackUrls(primaryUrl)
            for (candidate in fallbacks) {
                if (candidate == primaryUrl) continue
                val retryResult = proceedOptimized(candidate, isThumbnailRequest)
                if (retryResult !is coil.request.ErrorResult) {
                    return retryResult
                }
            }
            return primaryResult
        }

        if (data is DownloadedTrack) {
            val memKey = request.memoryCacheKey?.key.orEmpty()
            // Current, previous, next player artwork, palette, and notification requests (memKey empty or notif_art_)
            // must ALWAYS resolve full tags/covers even if the song is far down in the library or a list is scrolling.
            val isPlaybackWindowKey = memKey.isEmpty() ||
                memKey.startsWith("hero_art_") ||
                memKey.startsWith("peek_art_") ||
                memKey.startsWith("mini_art_") ||
                memKey.startsWith("mini_peek_") ||
                memKey.startsWith("upnext_thumb_") ||
                memKey.startsWith("vinyl_art_") ||
                memKey.startsWith("notif_art_") ||
                memKey.startsWith("palette_")
            val isCompactThumbSize = memKey.startsWith("thumb_") ||
                memKey.startsWith("artist_row_") ||
                memKey.startsWith("album_card_") ||
                memKey.startsWith("queue_thumb_") ||
                memKey.startsWith("foryou_thumb_") ||
                memKey.startsWith("carousel_thumb_") ||
                memKey.startsWith("peek_art_") ||
                memKey.startsWith("upnext_thumb_") ||
                memKey.startsWith("search_thumb_") ||
                memKey.startsWith("search_track_") ||
                memKey.startsWith("search_album_") ||
                memKey.startsWith("task_thumb_") ||
                memKey.startsWith("vinyl_art_") ||
                memKey.startsWith("analytics_") ||
                memKey.startsWith("mini_peek_") ||
                memKey.startsWith("mini_art_") ||
                memKey.startsWith("palette_")
            val isScrollSuppressedThumb = !isPlaybackWindowKey &&
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isListScrollingActive
            val allowNetLookup = (!isScrollSuppressedThumb || isPlaybackWindowKey) && !isOffline

            val cachedResolved = FastAlbumArtHelper.peekCachedArtworkPath(
                track = data,
                allowNetworkLookup = allowNetLookup,
                requireFullLocalScan = isPlaybackWindowKey
            )
            if (cachedResolved != null) {
                if (cachedResolved.isBlank()) {
                    return proceedOptimized("", isCompactThumbSize)
                }
                val fastData: Any? = when {
                    cachedResolved.contains("picsum.photos") -> ""
                    cachedResolved.startsWith("http://", ignoreCase = true) || cachedResolved.startsWith("https://", ignoreCase = true) ->
                        if (isCompactThumbSize) FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(cachedResolved) else FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(cachedResolved)
                    cachedResolved.startsWith("content://") -> Uri.parse(cachedResolved)
                    cachedResolved.startsWith("file://") -> File(Uri.parse(cachedResolved).path ?: "").takeIf { it.exists() && it.length() > 64L }
                    else -> File(cachedResolved).takeIf { it.exists() && it.length() > 64L }
                }
                if (fastData != null) {
                    val fastResult = proceedOptimized(fastData, isCompactThumbSize)
                    if (fastResult !is coil.request.ErrorResult) {
                        return fastResult
                    }
                }
                FastAlbumArtHelper.clearNegativeCacheForTrack(data, clearFullNegative = true)
            }

            val artUrl = data.albumArtUrl.trim()
            val isPicsum = artUrl.contains("picsum.photos") || artUrl == "NO_ART"
            val effectiveArt = when {
                isPicsum -> ""
                isCompactThumbSize -> FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(artUrl)
                else -> FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(artUrl)
            }

            // Cold miss: resolve and stat local files strictly on Dispatchers.IO without blocking scroll threads
            val finalData: Any = if (
                data.localFilePath.isBlank() &&
                (effectiveArt.startsWith("http://", ignoreCase = true) || effectiveArt.startsWith("https://", ignoreCase = true))
            ) {
                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                effectiveArt
            } else if (data.localFilePath.isNotBlank() || data.id > 0L || effectiveArt.isNotBlank() || data.title.isNotBlank()) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val localResolved = FastAlbumArtHelper.resolveArtworkPathSync(
                        context = context,
                        track = data,
                        allowNetworkLookup = allowNetLookup,
                        skipHeavyTagParser = isScrollSuppressedThumb,
                        isPlaybackPriority = isPlaybackWindowKey
                    )
                    when {
                        localResolved.isNotBlank() && !localResolved.contains("picsum.photos") && !localResolved.startsWith("http", ignoreCase = true) -> {
                            if (localResolved.startsWith("content://")) {
                                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                                Uri.parse(localResolved)
                            } else {
                                val path = if (localResolved.startsWith("file://")) Uri.parse(localResolved).path ?: "" else localResolved
                                val f = File(path)
                                if (f.exists() && f.length() > 64L) {
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearMissing(path)
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                                    f
                                } else {
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.markMissing(path)
                                    ""
                                }
                            }
                        }
                        localResolved.isNotBlank() && !localResolved.contains("picsum.photos") &&
                            (localResolved.startsWith("http://", ignoreCase = true) || localResolved.startsWith("https://", ignoreCase = true)) -> {
                            com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                            if (isCompactThumbSize) {
                                FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(localResolved)
                            } else {
                                FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(localResolved)
                            }
                        }
                        effectiveArt.isNotBlank() -> {
                            if (effectiveArt.startsWith("/") || effectiveArt.startsWith("file://")) {
                                val path = if (effectiveArt.startsWith("file://")) Uri.parse(effectiveArt).path ?: "" else effectiveArt
                                val f = File(path)
                                if (f.exists() && f.length() > 64L) {
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearMissing(path)
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                                    f
                                } else {
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.markMissing(path)
                                    ""
                                }
                            } else if (effectiveArt.startsWith("content://")) {
                                if (effectiveArt.contains("/albumart")) {
                                    // resolveArtworkPathSync already tested MediaStore /albumart and found no image
                                    ""
                                } else {
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                                    Uri.parse(effectiveArt)
                                }
                            } else {
                                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(data)
                                effectiveArt
                            }
                        }
                        else -> ""
                    }
                }
            } else {
                ""
            }

            val primaryResult = if (finalData is String && (finalData.startsWith("http://", ignoreCase = true) || finalData.startsWith("https://", ignoreCase = true))) {
                proceedWithFallbackUrls(finalData, isCompactThumbSize)
            } else {
                proceedOptimized(finalData, isCompactThumbSize)
            }
            return primaryResult
        } else if (data is SearchResultItem) {
            val memKey = request.memoryCacheKey?.key.orEmpty()
            val isThumb = memKey.startsWith("thumb_") ||
                memKey.startsWith("queue_thumb_") ||
                memKey.startsWith("foryou_thumb_") ||
                memKey.startsWith("search_thumb_") ||
                memKey.startsWith("task_thumb_") ||
                memKey.startsWith("carousel_thumb_")
            val rawCover = data.coverUrl.trim()
            var finalCover = if (rawCover.isBlank() || rawCover.contains("picsum.photos") || rawCover == "NO_ART") {
                ""
            } else if (isThumb) {
                FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(rawCover)
            } else {
                FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(rawCover)
            }
            if (finalCover.isBlank() && !isOffline && data.title.isNotBlank()) {
                val resolvedOnline = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val url = FastAlbumArtHelper.fetchOnlineCoverArtUrlQuick(
                        title = data.title,
                        artist = data.artist.takeUnless { it.equals("Unknown Artist", ignoreCase = true) }.orEmpty(),
                        waitIfBusy = true
                    )
                    if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                        if (isThumb) FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(url)
                        else FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(url)
                    } else ""
                }
                if (resolvedOnline.isNotBlank()) {
                    finalCover = resolvedOnline
                }
            }
            val result = if (finalCover.startsWith("http://", ignoreCase = true) || finalCover.startsWith("https://", ignoreCase = true)) {
                proceedWithFallbackUrls(finalCover, isThumb)
            } else {
                proceedOptimized(finalCover, isThumb)
            }
            if (result is coil.request.ErrorResult && !isOffline && data.title.isNotBlank()) {
                val fallbackOnline = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val url = FastAlbumArtHelper.fetchOnlineCoverArtUrlQuick(
                        title = data.title,
                        artist = data.artist.takeUnless { it.equals("Unknown Artist", ignoreCase = true) }.orEmpty(),
                        waitIfBusy = true
                    )
                    if ((url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) &&
                        !url.equals(finalCover, ignoreCase = true)
                    ) {
                        if (isThumb) FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(url)
                        else FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(url)
                    } else ""
                }
                if (fallbackOnline.isNotBlank()) {
                    return proceedWithFallbackUrls(fallbackOnline, isThumb)
                }
            }
            return result
        } else if (data is String && (data.isBlank() || data.contains("picsum.photos") || data == "NO_ART")) {
            return proceedOptimized("")
        } else if (data is String && data.startsWith("/")) {
            val finalData: Any = if (com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isKnownMissing(data)) {
                ""
            } else {
                File(data)
            }
            return proceedOptimized(finalData)
        } else if (data is String && (data.startsWith("http://", ignoreCase = true) || data.startsWith("https://", ignoreCase = true))) {
            val memKey = request.memoryCacheKey?.key.orEmpty()
            val isThumb = memKey.startsWith("thumb_") ||
                memKey.startsWith("queue_thumb_") ||
                memKey.startsWith("album_card_") ||
                memKey.startsWith("artist_row_") ||
                memKey.startsWith("foryou_thumb_") ||
                memKey.startsWith("carousel_thumb_") ||
                memKey.startsWith("peek_art_") ||
                memKey.startsWith("search_thumb_") ||
                memKey.startsWith("search_track_") ||
                memKey.startsWith("search_album_") ||
                memKey.startsWith("task_thumb_") ||
                memKey.startsWith("vinyl_art_") ||
                memKey.startsWith("analytics_") ||
                memKey.startsWith("mini_peek_") ||
                memKey.startsWith("mini_art_") ||
                memKey.startsWith("palette_")
            val upgraded = if (isThumb) {
                FastAlbumArtHelper.upgradeArtworkUrlForThumbnail(data)
            } else {
                FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(data)
            }
            return proceedWithFallbackUrls(upgraded, isThumb)
        } else if (data is Uri && (data.scheme.equals("http", ignoreCase = true) || data.scheme.equals("https", ignoreCase = true))) {
            val upgraded = FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(data.toString())
            return proceedOptimized(upgraded)
        }

        return proceedOptimized(data)
    }
}
