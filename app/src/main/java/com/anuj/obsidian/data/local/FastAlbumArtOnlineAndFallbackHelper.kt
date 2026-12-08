package com.anuj.obsidian.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Looper
import android.util.Log
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.Collections
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

internal object FastAlbumArtOnlineAndFallbackHelper {
    private const val TAG = "FastAlbumArtHelper"
    const val ONLINE_LOOKUP_BUSY_SENTINEL = "__BUSY__"
    private const val NEGATIVE_SENTINEL = "__NO_ART__"
    private val COVER_TITLE_STRIP_REGEX = Regex("\\s*\\([^)]*\\)|\\s*\\[[^]]*]")
    private val APPLE_RES_REGEX = Regex("""/\d{2,4}x\d{2,4}(bb|cc|sr|bf|mv)?\.(jpg|jpeg|png|webp)""", RegexOption.IGNORE_CASE)
    private val SAAVN_RES_REGEX = Regex("""(50x50|150x150)(\.(jpg|jpeg|png|webp))?""", RegexOption.IGNORE_CASE)
    private val TIDAL_RES_REGEX = Regex("""/(80x80|160x160|320x320|640x640|750x750)\.(jpg|jpeg|png)""", RegexOption.IGNORE_CASE)
    private val DEEZER_RES_REGEX = Regex("""/(56x56|120x120|250x250|500x500)-""", RegexOption.IGNORE_CASE)
    private val SOUNDCLOUD_RES_REGEX = Regex("""-(large|t300x300|badge|small|tiny)\.(jpg|jpeg|png)""", RegexOption.IGNORE_CASE)

    private val onlineCoverLookupLimiter = Semaphore(4, true)
    private val onlineCoverQueryCache: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > 256
            }
        }
    )

    @Volatile
    private var fallbackNotificationBitmap: Bitmap? = null

    fun clearOnlineCoverCache() {
        onlineCoverQueryCache.clear()
    }

    fun upgradeArtworkUrlToMaxQuality(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true))) {
            return trimmed
        }
        var upgraded = if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
        if (upgraded.contains("mzstatic.com", ignoreCase = true)) {
            upgraded = APPLE_RES_REGEX.replace(upgraded) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/600x600bb.$ext"
            }
        }
        if (upgraded.contains("saavncdn.com", ignoreCase = true) || upgraded.contains("jiosaavn", ignoreCase = true)) {
            upgraded = SAAVN_RES_REGEX.replace(upgraded) { match ->
                val suffix = match.groupValues[2]
                "500x500$suffix"
            }
        }
        if (upgraded.contains("tidal.com", ignoreCase = true)) {
            upgraded = TIDAL_RES_REGEX.replace(upgraded) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/640x640.$ext"
            }
        }
        if (upgraded.contains("dzcdn.net", ignoreCase = true)) {
            upgraded = DEEZER_RES_REGEX.replace(upgraded, "/500x500-")
        }
        if (upgraded.contains("sndcdn.com", ignoreCase = true)) {
            upgraded = SOUNDCLOUD_RES_REGEX.replace(upgraded) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "-t500x500.$ext"
            }
        }
        return upgraded
    }

    fun upgradeArtworkUrlForThumbnail(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true))) {
            return trimmed
        }
        var sized = if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
        if (sized.contains("mzstatic.com", ignoreCase = true)) {
            sized = APPLE_RES_REGEX.replace(sized) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/300x300bb.$ext"
            }
        }
        if (sized.contains("saavncdn.com", ignoreCase = true) || sized.contains("jiosaavn", ignoreCase = true)) {
            sized = SAAVN_RES_REGEX.replace(sized) { match ->
                val suffix = match.groupValues[2]
                "500x500$suffix"
            }
        }
        if (sized.contains("tidal.com", ignoreCase = true)) {
            sized = TIDAL_RES_REGEX.replace(sized) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/320x320.$ext"
            }
        }
        if (sized.contains("dzcdn.net", ignoreCase = true)) {
            sized = DEEZER_RES_REGEX.replace(sized, "/250x250-")
        }
        if (sized.contains("sndcdn.com", ignoreCase = true)) {
            sized = SOUNDCLOUD_RES_REGEX.replace(sized) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "-t300x300.$ext"
            }
        }
        return sized
    }

    fun calculateSampleSize(outWidth: Int, outHeight: Int, targetSize: Int): Int {
        if (targetSize <= 0 || (outWidth <= targetSize && outHeight <= targetSize)) return 1
        var sampleSize = 1
        val halfW = outWidth / 2
        val halfH = outHeight / 2
        while ((halfW / sampleSize) >= targetSize && (halfH / sampleSize) >= targetSize) {
            sampleSize *= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    fun fetchOnlineCoverArtUrlQuick(
        title: String,
        artist: String,
        waitIfBusy: Boolean = false
    ): String {
        if (FastAlbumArtHelper.isAppOfflineMode || !NetworkReachabilityObserver.isNetworkAvailable) return ""
        val cleanTitle = title.replace(COVER_TITLE_STRIP_REGEX, "").trim()
        val query = if (artist.isNotBlank()) "$cleanTitle $artist" else cleanTitle
        if (query.length < 2) return ""
        val cacheKey = query.lowercase()
        onlineCoverQueryCache[cacheKey]?.let { cached ->
            return if (cached == NEGATIVE_SENTINEL) "" else cached
        }
        val acquired = if (waitIfBusy) {
            runCatching { onlineCoverLookupLimiter.tryAcquire(2500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        } else {
            onlineCoverLookupLimiter.tryAcquire()
        }
        if (!acquired) return ONLINE_LOOKUP_BUSY_SENTINEL
        return try {
            val encoded = Uri.encode(query)
            val req = Request.Builder()
                .url("https://itunes.apple.com/search?term=$encoded&entity=song&limit=1")
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            MusicApiService.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val results = JSONObject(body).optJSONArray("results")
                        if (results != null && results.length() > 0) {
                            val art100 = results.optJSONObject(0)?.optString("artworkUrl100", "").orEmpty()
                            if (art100.isNotBlank()) {
                                val upgraded = upgradeArtworkUrlToMaxQuality(art100)
                                onlineCoverQueryCache[cacheKey] = upgraded
                                return upgraded
                            }
                        }
                    }
                }
            }
            val deezerReq = Request.Builder()
                .url("https://api.deezer.com/search?q=$encoded&limit=1")
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            MusicApiService.apiClient.newCall(deezerReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val dataArr = JSONObject(body).optJSONArray("data")
                        if (dataArr != null && dataArr.length() > 0) {
                            val albumObj = dataArr.optJSONObject(0)?.optJSONObject("album")
                            val coverUrl = albumObj?.optString("cover_big", "")
                                ?.ifBlank { albumObj.optString("cover_xl", "") }
                                ?.ifBlank { albumObj.optString("cover_medium", "") }
                                .orEmpty()
                            if (coverUrl.isNotBlank()) {
                                val upgraded = upgradeArtworkUrlToMaxQuality(coverUrl)
                                onlineCoverQueryCache[cacheKey] = upgraded
                                return upgraded
                            }
                        }
                    }
                }
            }
            onlineCoverQueryCache[cacheKey] = NEGATIVE_SENTINEL
            ""
        } catch (_: Exception) {
            ONLINE_LOOKUP_BUSY_SENTINEL
        } finally {
            onlineCoverLookupLimiter.release()
        }
    }

    fun getOrCreateFallbackNotificationBitmap(
        @Suppress("UNUSED_PARAMETER") context: Context,
        sizePx: Int = 384
    ): Bitmap? {
        fallbackNotificationBitmap?.takeIf { !it.isRecycled }?.let { return it }
        return try {
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, sizePx.toFloat(), sizePx.toFloat(),
                    intArrayOf(
                        Color.parseColor("#141428"),
                        Color.parseColor("#1E1B4B"),
                        Color.parseColor("#0B0B14")
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), bgPaint)

            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = sizePx * 0.04f
                color = Color.parseColor("#6366F1")
                alpha = 180
            }
            val center = sizePx / 2f
            canvas.drawCircle(center, center, sizePx * 0.30f, ringPaint)
            ringPaint.strokeWidth = sizePx * 0.015f
            ringPaint.alpha = 100
            canvas.drawCircle(center, center, sizePx * 0.40f, ringPaint)

            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.parseColor("#818CF8")
            }
            canvas.drawCircle(center, center, sizePx * 0.08f, dotPaint)

            fallbackNotificationBitmap = bmp
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun getArtworkBitmap(context: Context, track: DownloadedTrack, targetSize: Int = 512): Bitmap? {
        val cacheKey = FastAlbumArtHelper.buildTrackCacheKey(track, targetSize.toString())
        val memBmp = FastAlbumArtHelper.getMemoryCachedBitmap(cacheKey)
        if (memBmp != null && !memBmp.isRecycled) {
            return memBmp
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            val appCtx = context.applicationContext
            runCatching {
                ObsidianApplication.applicationScope.launch(Dispatchers.IO) {
                    val bmp = getArtworkBitmap(appCtx, track, targetSize)
                    if (bmp != null && !bmp.isRecycled && targetSize <= 512) {
                        ObsidianPlaybackService.instance
                            ?.onTrackArtworkLoaded(track = track, bitmap = bmp, isFallback = false)
                    }
                }
            }
            return null
        }

        val artPath = FastAlbumArtHelper.resolveArtworkPathSync(
            context = context,
            track = track,
            allowNetworkLookup = !FastAlbumArtHelper.isAppOfflineMode &&
                (track.albumArtUrl.isNotBlank() || track.localFilePath.isNotBlank()),
            skipHeavyTagParser = false,
            isPlaybackPriority = true
        )
        if (artPath.isBlank()) return null

        try {
            val bmp = if (artPath.startsWith("content://")) {
                val uri = Uri.parse(artPath)
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, bounds)
                    }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        null
                    } else {
                        val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, targetSize)
                        val opt = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        }
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, opt)
                        }
                    }
                } catch (e: Exception) {
                    if (e is FileNotFoundException || e is SecurityException) {
                        Log.d(TAG, "MediaStore artwork content URI not accessible: $artPath")
                        null
                    } else {
                        throw e
                    }
                }
            } else if (artPath.startsWith("/") || artPath.startsWith("file://")) {
                val filePath = if (artPath.startsWith("file://")) Uri.parse(artPath).path ?: "" else artPath
                val file = File(filePath)
                if (file.exists() && file.length() > 64L) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        null
                    } else {
                        val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, targetSize)
                        val opt = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        }
                        BitmapFactory.decodeFile(file.absolutePath, opt)
                    }
                } else null
            } else if (artPath.startsWith("http://", ignoreCase = true) || artPath.startsWith("https://", ignoreCase = true)) {
                val rawUpgraded = upgradeArtworkUrlToMaxQuality(artPath)
                val upgradedUrl = if (rawUpgraded.startsWith("http://", ignoreCase = true)) {
                    "https://" + rawUpgraded.substring(7)
                } else rawUpgraded
                val artCacheDir = FastAlbumArtHelper.getArtCacheDirInternal(context)
                val artHash = "${track.id}_${upgradedUrl}".hashCode()
                val cachedThumb = File(artCacheDir, "art_${artHash}.jpg")
                if (cachedThumb.exists() && cachedThumb.length() > 64L) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(cachedThumb.absolutePath, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        null
                    } else {
                        val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, targetSize)
                        val opt = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        }
                        BitmapFactory.decodeFile(cachedThumb.absolutePath, opt)
                    }
                } else {
                    var downloadedBmp: Bitmap? = null
                    try {
                        val req = Request.Builder()
                            .url(upgradedUrl)
                            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                            .header("Accept", "image/webp,image/jpeg,image/png,image/*,*/*;q=0.8")
                            .build()
                        MusicApiService.apiClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                resp.body?.byteStream()?.use { input ->
                                    val bytes = FastAlbumArtHelper.readBytesBoundedInternal(input)
                                    if (bytes != null && bytes.isNotEmpty()) {
                                        AudioMetadataExtractor.saveOptimizedAlbumArt(bytes, cachedThumb)
                                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                                            val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, targetSize)
                                            val opt = BitmapFactory.Options().apply {
                                                inSampleSize = sample
                                                inPreferredConfig = Bitmap.Config.ARGB_8888
                                                inScaled = false
                                            }
                                            downloadedBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        ObsidianCrashLogger.logException(e, "FastAlbumArtHelper.getArtworkBitmap.httpFetch")
                    }
                    downloadedBmp
                }
            } else null

            if (bmp != null && !bmp.isRecycled) {
                FastAlbumArtHelper.putMemoryCachedBitmap(cacheKey, bmp)
                return bmp
            }
        } catch (_: OutOfMemoryError) {
            FastAlbumArtHelper.trimMemoryCache(evictAll = true)
        } catch (e: Exception) {
            if (e !is FileNotFoundException && e !is SecurityException) {
                ObsidianCrashLogger.logException(e, "FastAlbumArtHelper.getArtworkBitmap - attempt")
            } else {
                Log.d(TAG, "Artwork file not found or inaccessible: ${e.message}")
            }
        }
        return null
    }

    fun getArtworkBytes(context: Context, track: DownloadedTrack): ByteArray? {
        val bmp = getArtworkBitmap(context, track, targetSize = 1440) ?: return null
        return try {
            val stream = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 100, stream)
            stream.toByteArray()
        } catch (_: Exception) {
            null
        }
    }
}
