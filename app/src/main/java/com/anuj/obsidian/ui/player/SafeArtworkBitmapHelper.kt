package com.anuj.obsidian.ui.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bounded album-art decode and downsampling helper for RemoteViews widgets,
 * MediaNotifications, and MediaSession metadata bitmaps.
 *
 * Guarantees that no full-resolution artwork bitmap is ever pushed across Android Binder
 * (preventing [android.os.TransactionTooLargeException] and OOM crashes). Always returns
 * an immutable software [Bitmap.Config.ARGB_8888] bitmap bounded by [maxDimPx], or `null`
 * on failure so callers fall back cleanly to the app's vector/drawable icon.
 */
object SafeArtworkBitmapHelper {
    private const val TAG = "SafeArtworkBitmapHelper"

    const val MAX_WIDGET_ART_PX = 256
    const val MAX_NOTIFICATION_ART_PX = 384

    /**
     * Decodes encoded image bytes using a two-pass `inJustDecodeBounds` + `inSampleSize`
     * decode followed by exact longest-side capping to [maxDimPx].
     */
    fun decodeDownsampledBytes(
        data: ByteArray?,
        maxDimPx: Int = MAX_NOTIFICATION_ART_PX
    ): Bitmap? {
        if (data == null || data.isEmpty() || maxDimPx <= 0) return null
        return try {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(data, 0, data.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            val sampleSize = calculateInSampleSize(srcW, srcH, maxDimPx)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, decodeOpts)
                ?: return null
            if (decoded.isRecycled) return null

            ensureBoundedArgb8888(decoded, maxDimPx, recycleSourceOnResize = true)
        } catch (t: Throwable) {
            Log.w(TAG, "Downsampled byte decode failed (len=${data.size}, maxPx=$maxDimPx): ${t.message}")
            null
        }
    }

    /**
     * Ensures [source] is non-recycled, software [Bitmap.Config.ARGB_8888], and no larger than
     * [maxDimPx] on its longest edge. Returns `null` if scaling or copy fails so callers never
     * accidentally transmit an oversized or HARDWARE bitmap over Binder.
     */
    fun ensureBoundedArgb8888(
        source: Bitmap?,
        maxDimPx: Int,
        recycleSourceOnResize: Boolean = false
    ): Bitmap? {
        if (source == null || source.isRecycled || maxDimPx <= 0) return null
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return null

        return try {
            val softwareSource = if (source.config != Bitmap.Config.ARGB_8888) {
                val copied = source.copy(Bitmap.Config.ARGB_8888, false)
                if (copied == null || copied.isRecycled) {
                    Log.w(TAG, "Failed to convert bitmap (${w}x${h}, config=${source.config}) to ARGB_8888")
                    return null
                }
                if (recycleSourceOnResize && copied !== source) {
                    runCatching { source.recycle() }
                }
                copied
            } else {
                source
            }

            val longest = max(softwareSource.width, softwareSource.height)
            if (longest <= maxDimPx) {
                // Return a safe copy if caller didn't own softwareSource exclusively, or reuse newly created copy
                if (softwareSource === source && !recycleSourceOnResize) {
                    softwareSource.copy(Bitmap.Config.ARGB_8888, false)
                        ?.takeIf { !it.isRecycled }
                } else {
                    softwareSource
                }
            } else {
                val scale = maxDimPx.toFloat() / longest.toFloat()
                val dstW = (softwareSource.width * scale).roundToInt().coerceAtLeast(1)
                val dstH = (softwareSource.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(softwareSource, dstW, dstH, true)
                if ((recycleSourceOnResize || softwareSource !== source) && scaled !== softwareSource) {
                    runCatching { softwareSource.recycle() }
                }
                if (scaled.isRecycled) null else scaled
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to bound artwork bitmap (${w}x${h} -> max $maxDimPx): ${t.message}")
            null
        }
    }

    fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, maxDimPx: Int): Int {
        var inSampleSize = 1
        val longest = max(srcWidth, srcHeight)
        if (longest > maxDimPx) {
            val halfLongest = longest / 2
            while (halfLongest / inSampleSize >= maxDimPx) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }
}
