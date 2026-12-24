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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

internal class OnlineCoverLookupSingleFlight(
    private val waitMs: Long = 2500L
) {
    private class InFlight {
        val done = CountDownLatch(1)
        @Volatile
        var result: String = FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL
    }

    private val inFlight = ConcurrentHashMap<String, InFlight>()

    fun joinOrLead(key: String, waitIfBusy: Boolean, block: () -> String): String {
        val leader = InFlight()
        val existing = inFlight.putIfAbsent(key, leader)
        if (existing != null) {
            if (!waitIfBusy) return FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL
            val completed = runCatching { existing.done.await(waitMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            return if (completed) existing.result else FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL
        }
        return try {
            block().also { leader.result = it }
        } finally {
            inFlight.remove(key, leader)
            leader.done.countDown()
        }
    }
}

internal object FastAlbumArtOnlineAndFallbackHelper {
    private const val TAG = "FastAlbumArtHelper"
    const val ONLINE_LOOKUP_BUSY_SENTINEL = "__BUSY__"
    private const val NEGATIVE_SENTINEL = "__NO_ART__"
    internal const val ONLINE_COVER_NEGATIVE_TTL_MS = 60_000L
    private val COVER_TITLE_STRIP_REGEX = Regex("\\s*\\([^)]*\\)|\\s*\\[[^]]*]")
    private val APPLE_RES_REGEX = Regex("""/\d{2,4}x\d{2,4}(bb|cc|sr|bf|mv)?\.(jpg|jpeg|png|webp)""", RegexOption.IGNORE_CASE)
    private val SAAVN_RES_REGEX = Regex("""(50x50|150x150)(\.(jpg|jpeg|png|webp))?""", RegexOption.IGNORE_CASE)
    private val TIDAL_RES_REGEX = Regex("""/(80x80|160x160|320x320|640x640|750x750|1080x1080|1280x1280)\.(jpg|jpeg|png)""", RegexOption.IGNORE_CASE)
    private val DEEZER_RES_REGEX = Regex("""/(56x56|120x120|250x250|500x500|1000x1000)-""", RegexOption.IGNORE_CASE)
    private val SOUNDCLOUD_RES_REGEX = Regex("""-(large|t300x300|badge|small|tiny)\.(jpg|jpeg|png)""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_THUMB_REGEX = Regex(
        """^https?://(?:i\d*|img)\.(?:ytimg|youtube)\.com/(?:vi|vi_webp)/([A-Za-z0-9_-]{11})/(?:maxresdefault|sddefault|hq720|hqdefault|mqdefault|default|0)(_live)?\.(?:jpg|webp)(?:\?.*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val GOOGLE_USER_CONTENT_SIZE_REGEX = Regex(
        """=(?:w\d+-h\d+|s\d+)[^?#/\s]*$""",
        RegexOption.IGNORE_CASE
    )
    private val SPOTIFY_IMAGE_SIZE_REGEX = Regex(
        """/image/ab67616d0000(?:4851|1e02)([0-9a-f]+)""",
        RegexOption.IGNORE_CASE
    )

    private val onlineCoverLookupLimiter = Semaphore(4, true)
    private val onlineCoverSingleFlight = OnlineCoverLookupSingleFlight()
    private val onlineCoverQueryCache: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > 256
            }
        }
    )
    // Bounded like the cover cache above: failed lookups for many unique tracks must not grow forever.
    private val onlineCoverNegativeExpiryMs: MutableMap<String, Long> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
                return size > 256
            }
        }
    )

    @Volatile
    private var fallbackNotificationBitmap: Bitmap? = null

    fun clearOnlineCoverCache() {
        onlineCoverQueryCache.clear()
        onlineCoverNegativeExpiryMs.clear()
        fallbackNotificationBitmap = null
    }

    fun isYouTubeImageHost(url: String): Boolean =
        url.contains("ytimg.com", ignoreCase = true) || url.contains("img.youtube.com", ignoreCase = true)

    private fun isGoogleArtworkHost(url: String): Boolean =
        url.contains("googleusercontent.com", ignoreCase = true) || url.contains("yt3.ggpht.com", ignoreCase = true)

    fun upgradeArtworkUrlToMaxQuality(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true))) {
            return trimmed
        }
        val tightMemory = runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.runtimeThrottleLevel >= 2
        }.getOrDefault(false)
        var upgraded = if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
        if (isYouTubeImageHost(upgraded)) {
            val ytMatch = YOUTUBE_THUMB_REGEX.find(upgraded)
            if (ytMatch != null) {
                val vid = ytMatch.groupValues[1]
                val liveSuffix = ytMatch.groupValues[2]
                val ytFile = if (tightMemory) "sddefault" else "maxresdefault"
                return "https://i.ytimg.com/vi/$vid/$ytFile$liveSuffix.jpg"
            }
        }
        if (isGoogleArtworkHost(upgraded)) {
            if (GOOGLE_USER_CONTENT_SIZE_REGEX.containsMatchIn(upgraded)) {
                val isAvatarLike = upgraded.contains("-c-k-", ignoreCase = true) || upgraded.contains("=s", ignoreCase = true)
                val replacement = when {
                    isAvatarLike && tightMemory -> "=s600"
                    isAvatarLike -> "=s1200"
                    tightMemory -> "=w600-h600-l90-rj"
                    else -> "=w1200-h1200-l90-rj"
                }
                upgraded = GOOGLE_USER_CONTENT_SIZE_REGEX.replace(upgraded, replacement)
            }
            return upgraded
        }
        if (upgraded.contains("i.scdn.co", ignoreCase = true)) {
            if (!tightMemory) {
                upgraded = SPOTIFY_IMAGE_SIZE_REGEX.replace(upgraded) { match ->
                    "/image/ab67616d0000b273${match.groupValues[1]}"
                }
            }
        }
        if (upgraded.contains("mzstatic.com", ignoreCase = true)) {
            val appleTarget = if (tightMemory) "600x600bb" else "1200x1200bb"
            upgraded = APPLE_RES_REGEX.replace(upgraded) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/$appleTarget.$ext"
            }
        }
        if (upgraded.contains("saavncdn.com", ignoreCase = true) || upgraded.contains("jiosaavn", ignoreCase = true)) {
            upgraded = SAAVN_RES_REGEX.replace(upgraded) { match ->
                val suffix = match.groupValues[2]
                "500x500$suffix"
            }
        }
        if (upgraded.contains("tidal.com", ignoreCase = true)) {
            val tidalTarget = if (tightMemory) "640x640" else "1280x1280"
            upgraded = TIDAL_RES_REGEX.replace(upgraded) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/$tidalTarget.$ext"
            }
        }
        if (upgraded.contains("dzcdn.net", ignoreCase = true)) {
            val deezerTarget = if (tightMemory) "/500x500-" else "/1000x1000-"
            upgraded = DEEZER_RES_REGEX.replace(upgraded, deezerTarget)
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
        if (isYouTubeImageHost(sized)) {
            val ytMatch = YOUTUBE_THUMB_REGEX.find(sized)
            if (ytMatch != null) {
                val vid = ytMatch.groupValues[1]
                val liveSuffix = ytMatch.groupValues[2]
                // sddefault (640x480) is crisp for thumbnails without downloading full 720p frames on every row
                return "https://i.ytimg.com/vi/$vid/sddefault$liveSuffix.jpg"
            }
        }
        if (isGoogleArtworkHost(sized)) {
            if (GOOGLE_USER_CONTENT_SIZE_REGEX.containsMatchIn(sized)) {
                val isAvatarLike = sized.contains("-c-k-", ignoreCase = true) || sized.contains("=s", ignoreCase = true)
                val replacement = if (isAvatarLike) "=s480" else "=w480-h480-l90-rj"
                sized = GOOGLE_USER_CONTENT_SIZE_REGEX.replace(sized, replacement)
            }
            return sized
        }
        if (sized.contains("mzstatic.com", ignoreCase = true)) {
            sized = APPLE_RES_REGEX.replace(sized) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "/400x400bb.$ext"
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
                "/640x640.$ext"
            }
        }
        if (sized.contains("dzcdn.net", ignoreCase = true)) {
            sized = DEEZER_RES_REGEX.replace(sized, "/500x500-")
        }
        if (sized.contains("sndcdn.com", ignoreCase = true)) {
            sized = SOUNDCLOUD_RES_REGEX.replace(sized) { match ->
                val ext = match.groupValues[2].ifEmpty { "jpg" }
                "-t300x300.$ext"
            }
        }
        return sized
    }

    /**
     * Ordered resolution fallback candidates for URLs where maximum resolution (e.g. YouTube `maxresdefault.jpg`)
     * may return 404 on older uploads and should step down gracefully (`sddefault.jpg` -> `hqdefault.jpg`).
     */
    fun buildArtworkFallbackUrls(url: String): List<String> {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true))) {
            return emptyList()
        }
        val httpsUrl = if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
        val candidates = LinkedHashSet<String>(4)
        val ytMatch = if (isYouTubeImageHost(httpsUrl)) YOUTUBE_THUMB_REGEX.find(httpsUrl) else null
        if (ytMatch != null) {
            val vid = ytMatch.groupValues[1]
            val liveSuffix = ytMatch.groupValues[2]
            candidates.add("https://i.ytimg.com/vi/$vid/maxresdefault$liveSuffix.jpg")
            candidates.add("https://i.ytimg.com/vi/$vid/sddefault$liveSuffix.jpg")
            candidates.add("https://i.ytimg.com/vi/$vid/hqdefault$liveSuffix.jpg")
            candidates.add(httpsUrl)
        } else {
            val maxUrl = upgradeArtworkUrlToMaxQuality(httpsUrl)
            val thumbUrl = upgradeArtworkUrlForThumbnail(httpsUrl)
            candidates.add(maxUrl)
            candidates.add(thumbUrl)
            candidates.add(httpsUrl)
        }
        return candidates.toList()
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

    private data class CoverLookupResult(val validResponse: Boolean, val coverUrl: String)

    private fun lookupItunesCover(body: String, title: String, artist: String): CoverLookupResult {
        val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull()
            ?: return CoverLookupResult(false, "")
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val art100 = item.optString("artworkUrl100", "")
            if (art100.isBlank()) continue
            val candidateTitle = item.optString("trackName", "")
            val candidateArtist = item.optString("artistName", "")
            if (TrackMetadataMatcher.matches(title, artist, candidateTitle, candidateArtist)) {
                return CoverLookupResult(true, upgradeArtworkUrlToMaxQuality(art100))
            }
        }
        return CoverLookupResult(true, "")
    }

    private fun lookupDeezerCover(body: String, title: String, artist: String): CoverLookupResult {
        val dataArr = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull()
            ?: return CoverLookupResult(false, "")
        for (i in 0 until dataArr.length()) {
            val item = dataArr.optJSONObject(i) ?: continue
            val candidateTitle = item.optString("title", "")
            val candidateArtist = item.optJSONObject("artist")?.optString("name", "").orEmpty()
            if (!TrackMetadataMatcher.matches(title, artist, candidateTitle, candidateArtist)) continue
            val albumObj = item.optJSONObject("album")
            val coverUrl = albumObj?.optString("cover_big", "")
                ?.ifBlank { albumObj.optString("cover_xl", "") }
                ?.ifBlank { albumObj.optString("cover_medium", "") }
                .orEmpty()
            if (coverUrl.isNotBlank()) {
                return CoverLookupResult(true, upgradeArtworkUrlToMaxQuality(coverUrl))
            }
        }
        return CoverLookupResult(true, "")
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
        val cacheKey = if (artist.isNotBlank()) "${title.trim()} ${artist.trim()}".lowercase() else title.trim().lowercase()
        onlineCoverQueryCache[cacheKey]?.let { cached ->
            if (cached == NEGATIVE_SENTINEL) {
                val expiresAtMs = onlineCoverNegativeExpiryMs[cacheKey]
                if (expiresAtMs != null && System.currentTimeMillis() < expiresAtMs) return ""
                onlineCoverQueryCache.remove(cacheKey, NEGATIVE_SENTINEL)
                onlineCoverNegativeExpiryMs.remove(cacheKey)
            } else {
                return cached
            }
        }
        return onlineCoverSingleFlight.joinOrLead(cacheKey, waitIfBusy) {
            fetchOnlineCoverArtUrlUncached(title, artist, query, cacheKey, waitIfBusy)
        }
    }

    private fun fetchOnlineCoverArtUrlUncached(
        title: String,
        artist: String,
        query: String,
        cacheKey: String,
        waitIfBusy: Boolean
    ): String {
        val acquired = if (waitIfBusy) {
            runCatching { onlineCoverLookupLimiter.tryAcquire(2500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        } else {
            onlineCoverLookupLimiter.tryAcquire()
        }
        if (!acquired) return ONLINE_LOOKUP_BUSY_SENTINEL
        return try {
            val encoded = Uri.encode(query)
            var anyValidResponse = false
            val req = Request.Builder()
                .url("https://itunes.apple.com/search?term=$encoded&entity=song&limit=5")
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            MusicApiService.apiClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val result = lookupItunesCover(body, title, artist)
                        if (result.validResponse) anyValidResponse = true
                        if (result.coverUrl.isNotBlank()) {
                            onlineCoverQueryCache[cacheKey] = result.coverUrl
                            return result.coverUrl
                        }
                    }
                }
            }
            val deezerReq = Request.Builder()
                .url("https://api.deezer.com/search?q=$encoded&limit=5")
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            MusicApiService.apiClient.newCall(deezerReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val result = lookupDeezerCover(body, title, artist)
                        if (result.validResponse) anyValidResponse = true
                        if (result.coverUrl.isNotBlank()) {
                            onlineCoverQueryCache[cacheKey] = result.coverUrl
                            return result.coverUrl
                        }
                    }
                }
            }
            // Only cache a miss when at least one provider returned a real response, never on network/HTTP failure.
            if (anyValidResponse) {
                onlineCoverQueryCache[cacheKey] = NEGATIVE_SENTINEL
                onlineCoverNegativeExpiryMs[cacheKey] = System.currentTimeMillis() + ONLINE_COVER_NEGATIVE_TTL_MS
            }
            ""
        } catch (_: Exception) {
            // Network failures also get the short negative TTL: without it every Coil bind
            // re-runs the whole lookup (local extraction + two synchronous executes).
            synchronized(onlineCoverQueryCache) {
                onlineCoverQueryCache[cacheKey] = NEGATIVE_SENTINEL
                onlineCoverNegativeExpiryMs[cacheKey] = System.currentTimeMillis() + ONLINE_COVER_NEGATIVE_TTL_MS
            }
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

    /**
     * Synchronously probes all warm in-memory bitmap caches (FastAlbumArtHelper 384/512/1440
     * and Coil UI/player memory cache keys) so notification & lockscreen artwork renders on frame 0
     * with zero disk/network round-trip whenever the UI or preloader already decoded the cover.
     */
    fun findWarmBitmapForNotification(
        context: Context,
        track: DownloadedTrack,
        targetSize: Int = 384
    ): Bitmap? {
        for (sizeTag in arrayOf(targetSize.toString(), "384", "512", "1440")) {
            val cached = FastAlbumArtHelper.getMemoryCachedBitmap(
                FastAlbumArtHelper.buildTrackCacheKey(track, sizeTag)
            )?.takeIf { !it.isRecycled }
            if (cached != null) {
                val bounded = if (sizeTag == targetSize.toString() && cached.config == Bitmap.Config.ARGB_8888 && !cached.isMutable && cached.width <= targetSize && cached.height <= targetSize) {
                    cached
                } else {
                    com.anuj.obsidian.ui.player.SafeArtworkBitmapHelper.ensureBoundedArgb8888(cached, targetSize)
                }
                if (bounded != null && !bounded.isRecycled) {
                    if (sizeTag != targetSize.toString()) {
                        FastAlbumArtHelper.putMemoryCachedBitmap(
                            FastAlbumArtHelper.buildTrackCacheKey(track, targetSize.toString()),
                            bounded
                        )
                    }
                    return bounded
                }
            }
        }

        val memCache = runCatching { coil.Coil.imageLoader(context.applicationContext).memoryCache }.getOrNull()
            ?: return null
        val candidateKeys = arrayOf(
            "notif_art_${track.id}_${track.albumArtUrl.hashCode()}",
            "hero_art_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}_512",
            "mini_art_${track.id}_${track.albumArtUrl.hashCode()}",
            "peek_art_${track.id}_${track.albumArtUrl.hashCode()}_192",
            "vinyl_art_${track.id}_${track.albumArtUrl.hashCode()}"
        )
        for (keyStr in candidateKeys) {
            val rawBmp = memCache[coil.memory.MemoryCache.Key(keyStr)]?.bitmap?.takeIf { !it.isRecycled } ?: continue
            val bounded = com.anuj.obsidian.ui.player.SafeArtworkBitmapHelper.ensureBoundedArgb8888(rawBmp, targetSize)
            if (bounded != null && !bounded.isRecycled) {
                FastAlbumArtHelper.putMemoryCachedBitmap(
                    FastAlbumArtHelper.buildTrackCacheKey(track, targetSize.toString()),
                    bounded
                )
                return bounded
            }
        }
        return null
    }

    fun getArtworkBitmap(context: Context, track: DownloadedTrack, targetSize: Int = 512): Bitmap? {
        val cacheKey = FastAlbumArtHelper.buildTrackCacheKey(track, targetSize.toString())
        val memBmp = FastAlbumArtHelper.getMemoryCachedBitmap(cacheKey)
        if (memBmp != null && !memBmp.isRecycled) {
            return memBmp
        }
        if (targetSize <= 384) {
            findWarmBitmapForNotification(context, track, targetSize)?.let { return it }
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
                val candidateUrls = buildArtworkFallbackUrls(artPath)
                    .ifEmpty { listOf(upgradeArtworkUrlToMaxQuality(artPath)) }
                val primaryUrl = candidateUrls.first()
                val artCacheDir = FastAlbumArtHelper.getArtCacheDirInternal(context)
                val artHash = "${track.id}_${primaryUrl}".hashCode()
                val cachedThumb = File(artCacheDir, "art_hq_${artHash}.jpg")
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
                    for (candidateUrl in candidateUrls) {
                        try {
                            val req = Request.Builder()
                                .url(candidateUrl)
                                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                                .header("Accept", "image/webp,image/jpeg,image/png,image/*,*/*;q=0.8")
                                .build()
                            MusicApiService.apiClient.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    resp.body?.byteStream()?.use { input ->
                                        val bytes = FastAlbumArtHelper.readBytesBoundedInternal(input)
                                        if (bytes != null && bytes.isNotEmpty()) {
                                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                                                AudioMetadataExtractor.saveOptimizedAlbumArt(bytes, cachedThumb)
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
                            if (downloadedBmp != null) break
                        } catch (e: Exception) {
                            ObsidianCrashLogger.logException(e, "FastAlbumArtHelper.getArtworkBitmap.httpFetch")
                        }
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
