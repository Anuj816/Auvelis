package com.anuj.obsidian.ui.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.collection.LruCache
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@androidx.compose.runtime.Immutable
data class ExtractedTrackColors(
    val primary: Color,
    val secondary: Color,
    val background: Color
)

object ArtworkPaletteCache {
    private val cache = LruCache<Long, ExtractedTrackColors>(96)
    private val inFlight = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<ExtractedTrackColors>>()

    private fun computeKey(track: DownloadedTrack): Long {
        var h = track.id * 31L + track.albumArtUrl.hashCode().toLong()
        h = h * 31L + track.localFilePath.hashCode().toLong()
        return h
    }

    fun trimMemory(evictAll: Boolean = false) {
        try {
            if (evictAll) {
                inFlight.clear()
                cache.evictAll()
            } else {
                cache.trimToSize((cache.maxSize() / 2).coerceAtLeast(16))
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logWarning("ArtworkPaletteCache", "Failed to trim cache: ${e.message}")
        }
    }

    fun clear() {
        trimMemory(evictAll = true)
    }

    fun getCachedColors(track: DownloadedTrack?): ExtractedTrackColors? {
        if (track == null) return null
        return try {
            cache.get(computeKey(track))
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logWarning("ArtworkPaletteCache", "Failed to get cached colors: ${e.message}")
            null
        }
    }

    suspend fun extractColors(
        context: Context,
        track: DownloadedTrack,
        fallbackPrimary: Color,
        fallbackSecondary: Color,
        fallbackBackground: Color = Color.Black
    ): ExtractedTrackColors {
        val key = computeKey(track)
        val existing = try {
            cache.get(key)
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logWarning("ArtworkPaletteCache", "Failed to get existing colors: ${e.message}")
            null
        }
        if (existing != null) {
            return existing
        }

        val existingDeferred = inFlight[key]
        if (existingDeferred != null) {
            return com.anuj.obsidian.util.runCatchingCancellable { existingDeferred.await() }
                .getOrElse { ExtractedTrackColors(fallbackPrimary, fallbackSecondary, fallbackBackground) }
        }

        val newDeferred = kotlinx.coroutines.CompletableDeferred<ExtractedTrackColors>()
        val prior = inFlight.putIfAbsent(key, newDeferred)
        if (prior != null) {
            return com.anuj.obsidian.util.runCatchingCancellable { prior.await() }
                .getOrElse { ExtractedTrackColors(fallbackPrimary, fallbackSecondary, fallbackBackground) }
        }

        return try {
            withContext(Dispatchers.Default) {
                try {
                    val tier = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.tier
                    val sampleEdge = when (tier) {
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO,
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> 32
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.BALANCED -> 48
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.HIGH -> 64
                    }
                    val colorCount = when (tier) {
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO -> 6
                        com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.LOW -> 8
                        else -> 12
                    }
                    val appCtx = context.applicationContext ?: context
                    val request = ImageRequest.Builder(appCtx)
                        .data(track)
                        .memoryCacheKey("palette_${track.id}_${sampleEdge}")
                        .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                        .allowHardware(false)
                        .allowRgb565(true)
                        .size(sampleEdge)
                        .precision(coil.size.Precision.INEXACT)
                        .crossfade(false)
                        .build()
                    val result = appCtx.imageLoader.execute(request)
                    if (result is SuccessResult) {
                        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
                        if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
                            val palette = Palette.from(bitmap).maximumColorCount(colorCount).generate()
                            val vibrant = palette.vibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb
                            val dark = palette.darkMutedSwatch?.rgb ?: palette.darkVibrantSwatch?.rgb

                            val prim = if (vibrant != null) Color(vibrant) else fallbackPrimary
                            val darkVibrantRgb = palette.darkVibrantSwatch?.rgb
                            val sec = if (darkVibrantRgb != null) {
                                Color(darkVibrantRgb)
                            } else if (vibrant != null) {
                                Color(vibrant)
                            } else fallbackSecondary
                            val bg = if (dark != null) Color(dark) else fallbackBackground

                            val extracted = ExtractedTrackColors(primary = prim, secondary = sec, background = bg)
                            cache.put(key, extracted)
                            newDeferred.complete(extracted)
                            return@withContext extracted
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ArtworkPaletteCache.extractColors - attempt")
                }
                val fallback = ExtractedTrackColors(fallbackPrimary, fallbackSecondary, fallbackBackground)
                try {
                    cache.put(key, fallback)
                } catch (e: Exception) {
                    com.anuj.obsidian.ObsidianCrashLogger.logWarning("ArtworkPaletteCache", "Failed to cache fallback colors: ${e.message}")
                }
                newDeferred.complete(fallback)
                fallback
            }
        } catch (t: Throwable) {
            newDeferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(key, newDeferred)
        }
    }
}
