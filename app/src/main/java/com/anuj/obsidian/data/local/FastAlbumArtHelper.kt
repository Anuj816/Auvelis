package com.anuj.obsidian.data.local

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

object FastAlbumArtHelper {
    private const val TAG = "FastAlbumArtHelper"

    // Keep helper bitmap cache compact (3-8 MB strictly for active notification/widget art)
    // so Coil remains the single source of truth for UI album art memory caching without double RAM usage.
    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = (maxMemory / 24).coerceIn(1024 * 3, 1024 * 8)
    private val memoryCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return (bitmap.byteCount / 1024).coerceAtLeast(1)
        }
    }
    private val localExtractSemaphore = java.util.concurrent.Semaphore(2, true)

    private const val NEGATIVE_SENTINEL = "NONE"
    private const val NEGATIVE_LOCAL_SENTINEL = "NONE_LOCAL"
    private const val NEGATIVE_FAST_LOCAL_SENTINEL = "NONE_LOCAL_FAST"
    private const val MAX_PATH_CACHE_ENTRIES = 8192
    private const val MAX_DIR_CACHE_ENTRIES = 4096
    private data class TrackPathCacheKey(
        val id: Long,
        val localFilePath: String,
        val albumArtUrl: String,
        val title: String,
        val artist: String
    )

    private fun pathCacheKeyFor(track: DownloadedTrack): TrackPathCacheKey = TrackPathCacheKey(
        id = track.id,
        localFilePath = track.localFilePath,
        albumArtUrl = track.albumArtUrl,
        title = track.title,
        artist = track.artist
    )

    private val resolvedPathCache: MutableMap<TrackPathCacheKey, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<TrackPathCacheKey, String>(1024, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TrackPathCacheKey, String>?): Boolean {
                return size > MAX_PATH_CACHE_ENTRIES
            }
        }
    )
    private val companionCoverDirCache: MutableMap<String, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > MAX_DIR_CACHE_ENTRIES
            }
        }
    )
    private val inFlightResolutions = java.util.concurrent.ConcurrentHashMap.newKeySet<TrackPathCacheKey>()
    private const val TRACK_LOCK_STRIPES = 128
    private val trackLockStripes = Array(TRACK_LOCK_STRIPES) { Any() }
    @Volatile private var cachedArtDir: File? = null

    private fun lockForTrackIdentity(identityHash: Int): Any {
        val spread = identityHash xor (identityHash ushr 16)
        return trackLockStripes[spread and (TRACK_LOCK_STRIPES - 1)]
    }

    private fun computeUniqueTrackIdentity(track: DownloadedTrack): Int {
        var h = track.id.hashCode()
        h = 31 * h + track.localFilePath.hashCode()
        h = 31 * h + track.title.hashCode()
        h = 31 * h + track.artist.hashCode()
        // Retagging (new cover, same title/artist/path) must not reuse the stale thumb.
        h = 31 * h + track.lastModifiedTimestamp.hashCode()
        return h
    }

    private fun isValidCachedImageFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 64L) return false
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                true
            } else {
                // Evict corrupt/half-written cache artifact immediately so extraction can regenerate cleanly.
                runCatching { file.delete() }
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun getArtCacheDir(context: Context): File {
        cachedArtDir?.let { return it }
        return File(context.cacheDir, "DirectArtCache").apply { mkdirs() }.also { cachedArtDir = it }
    }

    private fun putPathCache(key: TrackPathCacheKey, value: String) {
        resolvedPathCache[key] = value
    }

    private fun putCompanionDirCache(key: String, value: String) {
        companionCoverDirCache[key] = value
    }

    internal fun getArtCacheDirInternal(context: Context): File = getArtCacheDir(context)

    fun upgradeArtworkUrlToMaxQuality(url: String): String =
        FastAlbumArtOnlineAndFallbackHelper.upgradeArtworkUrlToMaxQuality(url)

    fun upgradeArtworkUrlForThumbnail(url: String): String =
        FastAlbumArtOnlineAndFallbackHelper.upgradeArtworkUrlForThumbnail(url)

    fun findWarmBitmapForNotification(context: Context, track: DownloadedTrack, targetSize: Int = 384): Bitmap? =
        FastAlbumArtOnlineAndFallbackHelper.findWarmBitmapForNotification(context, track, targetSize)

    private val COMPANION_COVER_NAMES = listOf(
        "cover.jpg", "cover.png", "cover.jpeg", "cover.webp",
        "folder.jpg", "folder.png", "folder.jpeg",
        "album.jpg", "album.png", "album.jpeg",
        "front.jpg", "front.png", "front.jpeg",
        "artwork.jpg", "artwork.png"
    )

    fun getMemoryCachedBitmap(key: String): Bitmap? {
        return memoryCache.get(key)
    }

    fun putMemoryCachedBitmap(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            memoryCache.put(key, bitmap)
        }
    }

    fun trimMemoryCache(evictAll: Boolean = false) {
        runCatching {
            if (evictAll) {
                memoryCache.evictAll()
                FastAlbumArtOnlineAndFallbackHelper.clearOnlineCoverCache()
            } else {
                memoryCache.trimToSize(memoryCache.maxSize() / 2)
            }
        }
    }

    /**
     * Resolves the fastest direct local artwork path or content URI for a given track.
     */
    suspend fun resolveFastArtworkPath(
        context: Context,
        track: DownloadedTrack,
        allowNetworkLookup: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        resolveArtworkPathSync(context, track, allowNetworkLookup = allowNetworkLookup)
    }

    fun buildTrackCacheKey(track: DownloadedTrack, suffix: String = ""): String {
        return "art_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}_${track.title.hashCode()}_$suffix"
    }

    fun clearNegativeCaches() {
        synchronized(resolvedPathCache) {
            resolvedPathCache.entries.removeIf { (_, v) ->
                v == NEGATIVE_SENTINEL || v == NEGATIVE_LOCAL_SENTINEL || v == NEGATIVE_FAST_LOCAL_SENTINEL
            }
        }
        synchronized(companionCoverDirCache) {
            companionCoverDirCache.entries.removeIf { (_, v) ->
                v == NEGATIVE_SENTINEL || v == NEGATIVE_LOCAL_SENTINEL || v == NEGATIVE_FAST_LOCAL_SENTINEL
            }
        }
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearAll()
    }

    /**
     * Clears any partial or stale negative cache entries for a specific track so current, previous,
     * and next tracks in the playback window always get a full artwork extraction attempt even if
     * they sit far down in the library and were never scrolled into view.
     */
    fun clearNegativeCacheForTrack(track: DownloadedTrack, clearFullNegative: Boolean = false) {
        val pathCacheKey = pathCacheKeyFor(track)
        val cached = resolvedPathCache[pathCacheKey]
        if (cached == NEGATIVE_FAST_LOCAL_SENTINEL ||
            cached == NEGATIVE_LOCAL_SENTINEL ||
            (clearFullNegative && cached == NEGATIVE_SENTINEL)
        ) {
            resolvedPathCache.remove(pathCacheKey)
        }
        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
        if (track.albumArtUrl.startsWith("/") || track.albumArtUrl.startsWith("file://")) {
            val clean = if (track.albumArtUrl.startsWith("file://")) {
                Uri.parse(track.albumArtUrl).path ?: ""
            } else {
                track.albumArtUrl
            }
            if (clean.isNotBlank()) {
                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearMissing(clean)
            }
        }
    }

    internal fun isOfflineForArtwork(): Boolean = isAppOfflineMode ||
        com.anuj.obsidian.data.remote.ObsidianHttpClient.isAppOfflineMode ||
        !com.anuj.obsidian.util.NetworkReachabilityObserver.isNetworkAvailable

    internal fun hasReadableLocalAudioFile(track: DownloadedTrack): Boolean {
        val raw = track.localFilePath.trim()
        if (raw.isEmpty() || raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) return false
        if (raw.startsWith("content://", ignoreCase = true)) return true
        val realPath = resolveRealFilePathFromPathOrSafUri(raw)
        if (realPath.isBlank()) return false
        val file = File(realPath)
        return file.isFile && file.length() > 0L
    }

    private fun isRemoteHttpUrl(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)

    fun peekCachedArtworkPath(
        track: DownloadedTrack,
        allowNetworkLookup: Boolean = false,
        requireFullLocalScan: Boolean = false
    ): String? {
        val pathCacheKey = pathCacheKeyFor(track)
        val cached = resolvedPathCache[pathCacheKey] ?: return null
        return when (cached) {
            NEGATIVE_SENTINEL -> {
                // Playback window tracks (current/previous/next) should re-verify if source path/URI may have become readable.
                // Tracks without any local path keep the sentinel: re-resolving them on every bind only burns CPU.
                if (requireFullLocalScan && track.localFilePath.isNotBlank() &&
                    (allowNetworkLookup || isOfflineForArtwork())
                ) {
                    resolvedPathCache.remove(pathCacheKey)
                    null
                } else {
                    ""
                }
            }
            NEGATIVE_FAST_LOCAL_SENTINEL, NEGATIVE_LOCAL_SENTINEL -> {
                if (requireFullLocalScan || allowNetworkLookup) {
                    resolvedPathCache.remove(pathCacheKey)
                    null
                } else {
                    ""
                }
            }
            else -> {
                if ((cached.startsWith("/") || cached.startsWith("file://")) &&
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.isKnownMissing(cached)
                ) {
                    resolvedPathCache.remove(pathCacheKey)
                    null
                } else if (isRemoteHttpUrl(cached) && isOfflineForArtwork() && hasReadableLocalAudioFile(track)) {
                    // Offline local file: never let a previously cached remote URL shadow embedded artwork.
                    resolvedPathCache.remove(pathCacheKey)
                    null
                } else {
                    cached
                }
            }
        }
    }

    @Volatile
    private var lastPlaybackWindowSignature: String = ""
    @Volatile
    private var playbackWindowPreloadJob: kotlinx.coroutines.Job? = null
    private val playbackWindowLock = Any()

    /**
     * Eagerly resolves and warms artwork for the active playback window (current, next, previous)
     * in strict priority order on Dispatchers.IO so tracks far down in the library always display
     * their artwork immediately without needing to scroll to them in LibraryScreen first.
     */
    fun preloadPlaybackWindowArtwork(
        context: Context,
        currentTrack: DownloadedTrack?,
        previousTrack: DownloadedTrack?,
        nextTrack: DownloadedTrack?,
        surroundingTracks: List<DownloadedTrack> = emptyList(),
        heroDecodeSizePx: Int = 512,
        peekDecodeSizePx: Int = 192,
        miniDecodeSizePx: Int = 160,
        allowRgb565: Boolean = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget.allowRgb565
    ) {
        val curId = currentTrack?.let { "${it.id}:${it.localFilePath.hashCode()}:${it.albumArtUrl.hashCode()}" } ?: "none"
        val prevId = previousTrack?.let { "${it.id}:${it.localFilePath.hashCode()}:${it.albumArtUrl.hashCode()}" } ?: "none"
        val nextId = nextTrack?.let { "${it.id}:${it.localFilePath.hashCode()}:${it.albumArtUrl.hashCode()}" } ?: "none"
        val surroundingIds = surroundingTracks.joinToString(",") {
            "${it.id}:${it.localFilePath.hashCode()}:${it.albumArtUrl.hashCode()}"
        }
        val signature = "$curId|$prevId|$nextId|$surroundingIds|$heroDecodeSizePx|$peekDecodeSizePx"
        if (currentTrack == null && previousTrack == null && nextTrack == null && surroundingTracks.isEmpty()) return

        val appCtx = context.applicationContext
        synchronized(playbackWindowLock) {
            if (signature == lastPlaybackWindowSignature && playbackWindowPreloadJob?.isActive == true) {
                return
            }
            lastPlaybackWindowSignature = signature
            playbackWindowPreloadJob?.cancel()
            playbackWindowPreloadJob = com.anuj.obsidian.ObsidianApplication.applicationScope.launch(Dispatchers.IO) {
                // Priority order: current track first, then next, then the upcoming window
                // (so rapid skips land on warm art), then previous.
                val ordered = ArrayList<Pair<DownloadedTrack, Boolean>>(8)
                if (currentTrack != null) ordered.add(currentTrack to true)
                if (nextTrack != null && (currentTrack == null || nextTrack.id != currentTrack.id || nextTrack.localFilePath != currentTrack.localFilePath)) {
                    ordered.add(nextTrack to false)
                }
                for (track in surroundingTracks) {
                    if (ordered.none { it.first.id == track.id && it.first.localFilePath == track.localFilePath }) {
                        ordered.add(track to false)
                    }
                }
                if (previousTrack != null &&
                    (currentTrack == null || previousTrack.id != currentTrack.id || previousTrack.localFilePath != currentTrack.localFilePath) &&
                    (nextTrack == null || previousTrack.id != nextTrack.id || previousTrack.localFilePath != nextTrack.localFilePath)
                ) {
                    ordered.add(previousTrack to false)
                }

                val isOffline = isOfflineForArtwork()
                val imageLoader = runCatching { coil.Coil.imageLoader(appCtx) }.getOrNull()
                var resolvedAnyTrack = false

                for ((track, isCurrent) in ordered) {
                    kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                        if (ctx[kotlinx.coroutines.Job]?.isActive == false) return@launch
                    }
                    clearNegativeCacheForTrack(track, clearFullNegative = !isOffline)
                    val resolvedPath = runCatching {
                        resolveArtworkPathSync(
                            context = appCtx,
                            track = track,
                            allowNetworkLookup = !isOffline,
                            skipHeavyTagParser = false,
                            isPlaybackPriority = true
                        )
                    }.getOrDefault("")

                    if (resolvedPath.isNotBlank()) {
                        resolvedAnyTrack = true
                        // Push live notification art FIRST for current/next track before queuing secondary Coil sizes
                        if (isCurrent || track.id == nextTrack?.id) {
                            val bmpKey = buildTrackCacheKey(track, "384")
                            val bmp = findWarmBitmapForNotification(appCtx, track, targetSize = 384)
                                ?: runCatching { getArtworkBitmap(appCtx, track, targetSize = 384) }.getOrNull()
                            if (bmp != null && !bmp.isRecycled) {
                                putMemoryCachedBitmap(bmpKey, bmp)
                                if (isCurrent) {
                                    val preJpeg = runCatching {
                                        val bounded = com.anuj.obsidian.ui.player.SafeArtworkBitmapHelper.ensureBoundedArgb8888(
                                            source = bmp,
                                            maxDimPx = com.anuj.obsidian.ui.player.SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
                                        )
                                        bounded?.let { b ->
                                            val baos = ByteArrayOutputStream()
                                            if (b.compress(Bitmap.CompressFormat.JPEG, 90, baos)) baos.toByteArray().takeIf { it.isNotEmpty() } else null
                                        }
                                    }.getOrNull()
                                    runCatching {
                                        com.anuj.obsidian.ui.player.ObsidianPlaybackService.instance
                                            ?.onTrackArtworkLoaded(
                                                track = track,
                                                bitmap = bmp,
                                                isFallback = false,
                                                preEncodedJpegBytes = preJpeg
                                            )
                                    }
                                }
                            }
                        }
                        if (imageLoader != null) {
                            val memCache = imageLoader.memoryCache
                            val heroKeyStr = "hero_art_${track.id}_${track.localFilePath.hashCode()}_${track.albumArtUrl.hashCode()}_$heroDecodeSizePx"
                            if (memCache?.get(coil.memory.MemoryCache.Key(heroKeyStr)) == null) {
                                imageLoader.enqueue(
                                    coil.request.ImageRequest.Builder(appCtx)
                                        .data(track)
                                        .memoryCacheKey(heroKeyStr)
                                        .size(heroDecodeSizePx)
                                        .allowRgb565(allowRgb565)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(false)
                                        .build()
                                )
                            }
                            if (!isCurrent) {
                                val peekKeyStr = "peek_art_${track.id}_${track.albumArtUrl.hashCode()}_$peekDecodeSizePx"
                                if (memCache?.get(coil.memory.MemoryCache.Key(peekKeyStr)) == null) {
                                    imageLoader.enqueue(
                                        coil.request.ImageRequest.Builder(appCtx)
                                            .data(track)
                                            .memoryCacheKey(peekKeyStr)
                                            .size(peekDecodeSizePx)
                                            .allowRgb565(allowRgb565)
                                            .precision(coil.size.Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    )
                                }
                                // Warm both the peek and the "now playing" mini keys so promoting this
                                // track to current never reloads its thumbnail (the 1-frame flash).
                                for (miniKey in listOf(
                                    "mini_peek_${track.id}_${track.albumArtUrl.hashCode()}",
                                    "mini_art_${track.id}_${track.albumArtUrl.hashCode()}"
                                )) {
                                    if (memCache?.get(coil.memory.MemoryCache.Key(miniKey)) == null) {
                                        imageLoader.enqueue(
                                            coil.request.ImageRequest.Builder(appCtx)
                                                .data(track)
                                                .memoryCacheKey(miniKey)
                                                .size(128)
                                                .allowRgb565(allowRgb565)
                                                .precision(coil.size.Precision.INEXACT)
                                                .crossfade(false)
                                                .build()
                                        )
                                    }
                                }
                            } else {
                                val miniKeyStr = "mini_art_${track.id}_${track.albumArtUrl.hashCode()}"
                                if (memCache?.get(coil.memory.MemoryCache.Key(miniKeyStr)) == null) {
                                    imageLoader.enqueue(
                                        coil.request.ImageRequest.Builder(appCtx)
                                            .data(track)
                                            .memoryCacheKey(miniKeyStr)
                                            .size(miniDecodeSizePx)
                                            .allowRgb565(allowRgb565)
                                            .precision(coil.size.Precision.INEXACT)
                                            .crossfade(false)
                                            .build()
                                    )
                                }
                            }
                        }
                    }
                }
                if (resolvedAnyTrack) {
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.notifyPlaybackWindowArtworkResolved()
                }
            }
        }
    }

    private const val MAX_ARTWORK_STREAM_BYTES = 8 * 1024 * 1024 // 8 MB hard cap on artwork streams
    private const val MAX_JAUDIOTAGGER_ART_FILE_BYTES = 150L * 1024L * 1024L // 150 MB cap
    private val UNSAFE_JAUDIOTAGGER_ART_EXTS = setOf("opus", "ogg", "oga", "dsf", "dff", "wma", "wv", "ape", "mid", "midi", "amr")

    internal fun resolveRealFilePathFromPathOrSafUri(rawPathOrUri: String): String {
        val trimmed = rawPathOrUri.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("/")) return trimmed
        if (trimmed.startsWith("file://", ignoreCase = true)) {
            return runCatching { Uri.parse(trimmed).path.orEmpty() }.getOrDefault(trimmed.removePrefix("file://"))
        }
        if (trimmed.startsWith("content://", ignoreCase = true)) {
            return try {
                val decoded = Uri.decode(trimmed)
                val docId = when {
                    decoded.contains("/document/") -> decoded.substringAfterLast("/document/")
                    decoded.contains("/tree/") -> decoded.substringAfterLast("/tree/")
                    else -> ""
                }
                when {
                    docId.startsWith("primary:", ignoreCase = true) -> {
                        val rel = docId.substringAfter(':')
                        val candidate = File(android.os.Environment.getExternalStorageDirectory(), rel)
                        if (candidate.exists()) candidate.absolutePath else "/storage/emulated/0/$rel"
                    }
                    docId.startsWith("home:", ignoreCase = true) -> {
                        val rel = docId.substringAfter(':')
                        val candidate = File(android.os.Environment.getExternalStorageDirectory(), "Documents/$rel")
                        if (candidate.exists()) candidate.absolutePath else ""
                    }
                    docId.startsWith("/storage/") -> docId
                    docId.contains(':') -> {
                        val vol = docId.substringBefore(':')
                        val rel = docId.substringAfter(':')
                        val candidate = File("/storage/$vol/$rel")
                        if (candidate.exists()) candidate.absolutePath else ""
                    }
                    else -> ""
                }
            } catch (_: Throwable) {
                ""
            }
        }
        return ""
    }

    private fun readBytesBounded(input: java.io.InputStream, maxBytes: Int = MAX_ARTWORK_STREAM_BYTES): ByteArray? {
        return try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    fun cacheEmbeddedArtworkBytes(context: Context, track: DownloadedTrack, rawBytes: ByteArray): String {
        if (rawBytes.isEmpty() || rawBytes.size > 12 * 1024 * 1024) return ""
        return try {
            val artCacheDir = getArtCacheDir(context)
            val uniqueTrackIdentity = computeUniqueTrackIdentity(track)
            val cachedThumb = File(artCacheDir, "art_v2_${uniqueTrackIdentity}.jpg")
            synchronized(lockForTrackIdentity(uniqueTrackIdentity)) {
                if (!isValidCachedImageFile(cachedThumb)) {
                    AudioMetadataExtractor.saveOptimizedAlbumArt(rawBytes, cachedThumb)
                }
                if (isValidCachedImageFile(cachedThumb)) {
                    val pathCacheKey = pathCacheKeyFor(track)
                    putPathCache(pathCacheKey, cachedThumb.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    cachedThumb.absolutePath
                } else ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    @Volatile
    private var storageReadPermissionGrantedCached: Boolean = false

    private fun hasStorageReadPermission(context: Context): Boolean {
        if (storageReadPermissionGrantedCached) return true
        val perm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            perm
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            storageReadPermissionGrantedCached = true
        }
        return granted
    }

    /** Returns (mediaId, albumId) for the first MediaStore row whose metadata matches the requested track; (-1, -1) if none. */
    private fun queryVerifiedMediaStoreRow(
        context: Context,
        selection: String,
        selectionArgs: Array<String>,
        track: DownloadedTrack,
        acceptUniqueRowFallback: Boolean = false
    ): Pair<Long, Long> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST
        )
        var fallbackRowId = -1L
        var fallbackAlbumId = -1L
        var unmatchedValidRowCount = 0
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null
        )?.use { c ->
            val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val albIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            if (idIdx != -1 && titleIdx != -1) {
                while (c.moveToNext()) {
                    val rowId = c.getLong(idIdx)
                    if (rowId <= 0L) continue
                    val rowTitle = c.getString(titleIdx).orEmpty()
                    val rowArtist = if (artistIdx != -1) c.getString(artistIdx).orEmpty() else ""
                    val rowAlbumId = if (albIdx != -1) c.getLong(albIdx) else -1L
                    if (TrackMetadataMatcher.matches(track.title, track.artist, rowTitle, rowArtist)) {
                        return Pair(rowId, rowAlbumId)
                    }
                    if (acceptUniqueRowFallback) {
                        unmatchedValidRowCount++
                        if (unmatchedValidRowCount == 1) {
                            fallbackRowId = rowId
                            fallbackAlbumId = rowAlbumId
                        }
                    }
                }
            }
        }
        if (acceptUniqueRowFallback && unmatchedValidRowCount == 1) {
            return Pair(fallbackRowId, fallbackAlbumId)
        }
        return Pair(-1L, -1L)
    }

    /**
     * Synchronous artwork path resolver for instant notification and UI building.
     * Resolves embedded artwork, MediaStore audio thumbnails (Android 10+), companion folder covers, and online art.
     */
    fun resolveArtworkPathSync(
        context: Context,
        track: DownloadedTrack,
        allowNetworkLookup: Boolean = true,
        skipHeavyTagParser: Boolean = false,
        isPlaybackPriority: Boolean = false
    ): String {
        val pathCacheKey = pathCacheKeyFor(track)
        val offline = isOfflineForArtwork()
        val effectiveAllowNetworkLookup = allowNetworkLookup && !offline
        val hasReadableLocalFile = offline && hasReadableLocalAudioFile(track)
        resolvedPathCache[pathCacheKey]?.let { cached ->
            when {
                cached != NEGATIVE_SENTINEL && cached != NEGATIVE_LOCAL_SENTINEL && cached != NEGATIVE_FAST_LOCAL_SENTINEL -> {
                    if (hasReadableLocalFile && isRemoteHttpUrl(cached)) {
                        // Offline local file: never let a previously cached remote URL shadow embedded artwork.
                        resolvedPathCache.remove(pathCacheKey)
                    } else {
                        return cached
                    }
                }
                isPlaybackPriority -> {
                    // Active playback window tracks always re-verify rather than trusting any stale negative sentinel
                    resolvedPathCache.remove(pathCacheKey)
                }
                cached == NEGATIVE_FAST_LOCAL_SENTINEL -> {
                    // Partial fast-scroll scan previously found nothing; if caller wants full extraction or network, re-run full local scan!
                    if (skipHeavyTagParser && !effectiveAllowNetworkLookup) {
                        if (hasStorageReadPermission(context) || track.localFilePath.isBlank()) return ""
                    }
                }
                cached == NEGATIVE_LOCAL_SENTINEL && !effectiveAllowNetworkLookup -> {
                    if (hasStorageReadPermission(context) || track.localFilePath.isBlank()) return ""
                }
                cached == NEGATIVE_LOCAL_SENTINEL && effectiveAllowNetworkLookup -> {
                    // Re-run full local scan before any online lookup.
                }
                else -> {
                    if (hasStorageReadPermission(context) || track.localFilePath.isBlank()) return ""
                }
            }
        }

        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            val fastFallback = when {
                track.albumArtUrl.startsWith("http://", ignoreCase = true) || track.albumArtUrl.startsWith("https://", ignoreCase = true) ->
                    if (hasReadableLocalFile) "" else upgradeArtworkUrlToMaxQuality(track.albumArtUrl)
                track.albumArtUrl.startsWith("/") || track.albumArtUrl.startsWith("file://") || track.albumArtUrl.startsWith("content://") ->
                    track.albumArtUrl
                else -> ""
            }
            if (inFlightResolutions.add(pathCacheKey)) {
                val appCtx = context.applicationContext
                com.anuj.obsidian.ObsidianApplication.applicationScope.launch(Dispatchers.IO) {
                    try {
                        resolveArtworkPathSync(appCtx, track, allowNetworkLookup = allowNetworkLookup, isPlaybackPriority = isPlaybackPriority)
                    } finally {
                        inFlightResolutions.remove(pathCacheKey)
                    }
                }
            }
            return fastFallback
        }

        val uniqueTrackIdentity = computeUniqueTrackIdentity(track)
        return synchronized(lockForTrackIdentity(uniqueTrackIdentity)) {
            var localExtractionTimedOut = false
            // Never let online providers fill in art when local embedded extraction was skipped or contended;
            // otherwise iTunes/Deezer art can be cached for a local file that has its own embedded cover.
            var canUseOnlineLookup = effectiveAllowNetworkLookup && (!skipHeavyTagParser || isPlaybackPriority)
            val resolvedFsPath = resolveRealFilePathFromPathOrSafUri(track.localFilePath)
            run {
                val artCacheDir = getArtCacheDir(context)
                val cachedThumb = File(artCacheDir, "art_v2_${uniqueTrackIdentity}.jpg")
                val legacyThumb = File(artCacheDir, "art_${(track.localFilePath.ifBlank { track.albumArtUrl }).hashCode()}.jpg")

                if (isValidCachedImageFile(cachedThumb)) {
                    putPathCache(pathCacheKey, cachedThumb.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized cachedThumb.absolutePath
                }
                if (isValidCachedImageFile(legacyThumb)) {
                    putPathCache(pathCacheKey, legacyThumb.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized legacyThumb.absolutePath
                }

        // 1. If albumArtUrl is already a direct local file or non-albumart content URI
        if (track.albumArtUrl.isNotBlank() && !track.albumArtUrl.contains("picsum.photos") && track.albumArtUrl != "NO_ART") {
            if (track.albumArtUrl.startsWith("/")) {
                val file = File(track.albumArtUrl)
                if (isValidCachedImageFile(file)) {
                    putPathCache(pathCacheKey, file.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized file.absolutePath
                }
            } else if (track.albumArtUrl.startsWith("file://")) {
                val file = File(Uri.parse(track.albumArtUrl).path ?: "")
                if (isValidCachedImageFile(file)) {
                    putPathCache(pathCacheKey, file.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized file.absolutePath
                }
            } else if (track.albumArtUrl.startsWith("content://") && !track.albumArtUrl.contains("/albumart")) {
                putPathCache(pathCacheKey, track.albumArtUrl)
                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                return@synchronized track.albumArtUrl
            }
        }

        // 2. Extract embedded picture from the exact audio file (bounded concurrency for list thumbnails;
        //    priority bypass for current/previous/next playback window tracks so they never starve)
        var rawPicture: ByteArray? = null
        if (track.localFilePath.isNotBlank() &&
            !track.localFilePath.startsWith("http", ignoreCase = true) &&
            !track.localFilePath.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)
        ) {
            val permitAcquired = if (isPlaybackPriority) {
                false
            } else {
                runCatching { localExtractSemaphore.tryAcquire(1200L, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
            }
            if (isPlaybackPriority || permitAcquired) {
                var mmr: MediaMetadataRetriever? = null
                try {
                    mmr = MediaMetadataRetriever()
                    if (track.localFilePath.startsWith("content://")) {
                        val contentUri = Uri.parse(track.localFilePath)
                        try {
                            mmr.setDataSource(context, contentUri)
                            rawPicture = mmr.embeddedPicture
                        } catch (_: Throwable) {
                            context.contentResolver.openFileDescriptor(contentUri, "r")?.use { pfd ->
                                mmr.setDataSource(pfd.fileDescriptor)
                                rawPicture = mmr.embeddedPicture
                            }
                        }
                        if (rawPicture?.isNotEmpty() != true && resolvedFsPath.isNotBlank()) {
                            val fsFile = File(resolvedFsPath)
                            if (fsFile.exists() && fsFile.length() > 0L) {
                                runCatching {
                                    fsFile.inputStream().use { fis ->
                                        mmr.setDataSource(fis.fd)
                                        rawPicture = mmr.embeddedPicture
                                    }
                                }
                                val extLower = fsFile.extension.lowercase()
                                if ((!skipHeavyTagParser || isPlaybackPriority) &&
                                    rawPicture?.isNotEmpty() != true &&
                                    fsFile.length() in 1L..MAX_JAUDIOTAGGER_ART_FILE_BYTES &&
                                    extLower !in UNSAFE_JAUDIOTAGGER_ART_EXTS &&
                                    !JaudiotaggerHelper.isOpusFile(fsFile, fsFile.name)
                                ) {
                                    rawPicture = runCatching {
                                        org.jaudiotagger.audio.AudioFileIO.read(fsFile)?.tag?.firstArtwork?.binaryData
                                    }.getOrNull()
                                }
                            }
                        }
                        if (rawPicture?.isNotEmpty() != true && (!skipHeavyTagParser || isPlaybackPriority)) {
                            rawPicture = runCatching {
                                JaudiotaggerHelper.readDetailedMetadata(
                                    context = context,
                                    filePathOrUri = track.localFilePath,
                                    decodeArtworkBitmap = false,
                                    extractArtworkBytes = true
                                ).rawArtworkBytes
                            }.getOrNull()
                        }
                    } else {
                        val filePath = resolvedFsPath.ifBlank { track.localFilePath }
                        val f = File(filePath)
                        if (f.exists() && f.length() > 0L) {
                            try {
                                f.inputStream().use { fis ->
                                    mmr.setDataSource(fis.fd)
                                    rawPicture = mmr.embeddedPicture
                                }
                            } catch (_: Throwable) {
                                runCatching {
                                    mmr.setDataSource(f.absolutePath)
                                    rawPicture = mmr.embeddedPicture
                                }
                            }
                            val extLower = f.extension.lowercase()
                            val currentPic = rawPicture
                            if ((!skipHeavyTagParser || isPlaybackPriority) &&
                                (currentPic == null || currentPic.isEmpty()) &&
                                f.length() in 1L..MAX_JAUDIOTAGGER_ART_FILE_BYTES &&
                                extLower !in UNSAFE_JAUDIOTAGGER_ART_EXTS &&
                                !JaudiotaggerHelper.isOpusFile(f, f.name)
                            ) {
                                rawPicture = runCatching {
                                    org.jaudiotagger.audio.AudioFileIO.read(f)?.tag?.firstArtwork?.binaryData
                                }.getOrNull()
                            }
                        }
                    }
                } catch (e: Throwable) {
                    com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Failed reading embedded picture from localFilePath for ${track.title}: ${e.message}")
                } finally {
                    runCatching { mmr?.release() }
                    if (permitAcquired) {
                        localExtractSemaphore.release()
                    }
                }
            } else {
                localExtractionTimedOut = true
            }
        }
        canUseOnlineLookup = effectiveAllowNetworkLookup &&
            !localExtractionTimedOut &&
            (!skipHeavyTagParser || isPlaybackPriority)

        // 2b. MediaStore correlation by DATA / DISPLAY_NAME / TITLE for Scoped Storage Android 10-15+ devices
        var resolvedMediaStoreId = -1L
        var resolvedAlbumId = -1L
        val picBeforeMediaStore = rawPicture
        if (picBeforeMediaStore == null || picBeforeMediaStore.isEmpty()) {
            try {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.ALBUM_ID
                )
                val cleanPath = resolvedFsPath
                val displayName = cleanPath.substringAfterLast('/').takeIf { it.contains('.') }
                    ?: runCatching {
                        Uri.decode(track.localFilePath).substringAfterLast('/').substringAfterLast(':').takeIf { it.contains('.') }
                    }.getOrNull()
                    ?: ""

                if (cleanPath.isNotBlank()) {
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        "${MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(cleanPath),
                        null
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                            val albIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                            if (idIdx != -1) resolvedMediaStoreId = c.getLong(idIdx)
                            if (albIdx != -1) resolvedAlbumId = c.getLong(albIdx)
                        }
                    }
                }
                if (resolvedMediaStoreId <= 0L && displayName.isNotBlank()) {
                    val (verifiedId, verifiedAlbumId) = queryVerifiedMediaStoreRow(
                        context,
                        "${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                        arrayOf(displayName),
                        track,
                        acceptUniqueRowFallback = true
                    )
                    if (verifiedId > 0L) {
                        resolvedMediaStoreId = verifiedId
                        resolvedAlbumId = verifiedAlbumId
                    }
                }
                if (resolvedMediaStoreId <= 0L && track.title.isNotBlank()) {
                    val (verifiedId, verifiedAlbumId) = queryVerifiedMediaStoreRow(
                        context,
                        "${MediaStore.Audio.Media.TITLE} = ?",
                        arrayOf(track.title),
                        track
                    )
                    if (verifiedId > 0L) {
                        resolvedMediaStoreId = verifiedId
                        resolvedAlbumId = verifiedAlbumId
                    }
                }
            } catch (_: Throwable) {
            }

            if (resolvedMediaStoreId > 0L) {
                val trackContentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, resolvedMediaStoreId)
                var mmr: MediaMetadataRetriever? = null
                try {
                    mmr = MediaMetadataRetriever()
                    context.contentResolver.openFileDescriptor(trackContentUri, "r")?.use { pfd ->
                        mmr.setDataSource(pfd.fileDescriptor)
                        rawPicture = mmr.embeddedPicture
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { mmr?.release() }
                }

                // Android 10+ (API 29+) official ContentResolver.loadThumbnail fallback
                val picBeforeThumb = rawPicture
                if ((picBeforeThumb == null || picBeforeThumb.isEmpty()) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    try {
                        val thumbBmp = context.contentResolver.loadThumbnail(trackContentUri, android.util.Size(512, 512), null)
                        try {
                            if (!thumbBmp.isRecycled && writeBitmapAtomic(thumbBmp, cachedThumb, 92)) {
                                if (isValidCachedImageFile(cachedThumb)) {
                                    putPathCache(pathCacheKey, cachedThumb.absolutePath)
                                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                                    return@synchronized cachedThumb.absolutePath
                                }
                            }
                        } finally {
                            if (!thumbBmp.isRecycled) thumbBmp.recycle()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        val validPicture = rawPicture
        if (validPicture != null && validPicture.isNotEmpty() && validPicture.size <= 12 * 1024 * 1024) {
            try {
                AudioMetadataExtractor.saveOptimizedAlbumArt(validPicture, cachedThumb)
                if (isValidCachedImageFile(cachedThumb)) {
                    putPathCache(pathCacheKey, cachedThumb.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized cachedThumb.absolutePath
                }
            } catch (e: Throwable) {
                com.anuj.obsidian.ObsidianCrashLogger.logWarning(TAG, "Failed writing cached thumbnail: ${e.message}")
            }
        }

        // 2c. Try MediaStore albumart URI (either from track.albumArtUrl or resolvedAlbumId)
        val candidateAlbumArtUri: Uri? = when {
            track.albumArtUrl.startsWith("content://") && track.albumArtUrl.contains("/albumart") ->
                Uri.parse(track.albumArtUrl)
            resolvedAlbumId > 0L ->
                Uri.parse("content://media/external/audio/albumart/$resolvedAlbumId")
            else -> null
        }
        if (candidateAlbumArtUri != null) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    runCatching {
                        val thumbBmp = context.contentResolver.loadThumbnail(candidateAlbumArtUri, android.util.Size(512, 512), null)
                        try {
                            if (!thumbBmp.isRecycled) {
                                writeBitmapAtomic(thumbBmp, cachedThumb, 92)
                            }
                        } finally {
                            if (!thumbBmp.isRecycled) thumbBmp.recycle()
                        }
                    }
                }
                if (!cachedThumb.exists() || cachedThumb.length() <= 64L) {
                    context.contentResolver.openInputStream(candidateAlbumArtUri)?.use { input ->
                        val bytes = readBytesBounded(input)
                        if (bytes != null && bytes.size > 64) {
                            AudioMetadataExtractor.saveOptimizedAlbumArt(bytes, cachedThumb)
                        }
                    }
                }
                if (isValidCachedImageFile(cachedThumb)) {
                    putPathCache(pathCacheKey, cachedThumb.absolutePath)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized cachedThumb.absolutePath
                }
            } catch (_: Throwable) {
            }
        }

        // 2d. Check companion cover files (cover.jpg, folder.jpg, album.jpg, etc.) in the audio file's directory (cached per folder)
        if (resolvedFsPath.isNotBlank()) {
            val parentDir = File(resolvedFsPath).parentFile
            if (parentDir != null) {
                val dirKey = parentDir.absolutePath
                val cachedCover = companionCoverDirCache[dirKey]
                if (cachedCover != null) {
                    if (cachedCover != NEGATIVE_SENTINEL) {
                        putPathCache(pathCacheKey, cachedCover)
                        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                        return@synchronized cachedCover
                    }
                } else if (parentDir.exists() && parentDir.isDirectory) {
                    var foundCover: String? = null
                    for (coverName in COMPANION_COVER_NAMES) {
                        val coverFile = File(parentDir, coverName)
                        if (isValidCachedImageFile(coverFile)) {
                            foundCover = coverFile.absolutePath
                            break
                        }
                    }
                    if (foundCover != null) {
                        putCompanionDirCache(dirKey, foundCover)
                        putPathCache(pathCacheKey, foundCover)
                        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                        return@synchronized foundCover
                    } else {
                        putCompanionDirCache(dirKey, NEGATIVE_SENTINEL)
                    }
                }
            }
        }

        // 3. If albumArtUrl is an online HTTP/HTTPS URL, upgrade it and use it for this track.
        // YouTube video thumbnails are not album art, so try the official release cover first.
        if (!hasReadableLocalFile && track.albumArtUrl.isNotBlank() && !track.albumArtUrl.contains("picsum.photos") && track.albumArtUrl != "NO_ART") {
            if (track.albumArtUrl.startsWith("http://", ignoreCase = true) || track.albumArtUrl.startsWith("https://", ignoreCase = true)) {
                if (canUseOnlineLookup &&
                    FastAlbumArtOnlineAndFallbackHelper.isYouTubeImageHost(track.albumArtUrl) &&
                    track.title.isNotBlank() && !track.title.equals("Unknown", ignoreCase = true)
                ) {
                    val officialArtUrl = fetchOnlineCoverArtUrlQuick(
                        title = track.title,
                        artist = track.artist.takeUnless { it.equals("Unknown Artist", ignoreCase = true) }.orEmpty(),
                        waitIfBusy = isPlaybackPriority || !skipHeavyTagParser
                    )
                    if (officialArtUrl.startsWith("http://", ignoreCase = true) || officialArtUrl.startsWith("https://", ignoreCase = true)) {
                        val upgraded = upgradeArtworkUrlToMaxQuality(officialArtUrl)
                        putPathCache(pathCacheKey, upgraded)
                        com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                        return@synchronized upgraded
                    }
                    if (officialArtUrl == ONLINE_LOOKUP_BUSY_SENTINEL) {
                        // Not cached: retry official artwork on the next resolution instead of pinning the thumbnail.
                        return@synchronized upgradeArtworkUrlToMaxQuality(track.albumArtUrl)
                    }
                }
                val upgraded = upgradeArtworkUrlToMaxQuality(track.albumArtUrl)
                putPathCache(pathCacheKey, upgraded)
                com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                return@synchronized upgraded
            }
        }
        }

            // 4. Online artwork lookup fallback for local files that have title/artist but lack embedded cover art
            var onlineLookupContended = false
            if (canUseOnlineLookup && track.localFilePath.isNotBlank() && track.title.isNotBlank() && !track.title.equals("Unknown", ignoreCase = true)) {
                val onlineArtUrl = fetchOnlineCoverArtUrlQuick(
                    title = track.title,
                    artist = track.artist.takeUnless { it.equals("Unknown Artist", ignoreCase = true) }.orEmpty(),
                    waitIfBusy = isPlaybackPriority || !skipHeavyTagParser
                )
                if (onlineArtUrl == ONLINE_LOOKUP_BUSY_SENTINEL) {
                    onlineLookupContended = true
                } else if (onlineArtUrl.startsWith("http://", ignoreCase = true) || onlineArtUrl.startsWith("https://", ignoreCase = true)) {
                    val upgraded = upgradeArtworkUrlToMaxQuality(onlineArtUrl)
                    putPathCache(pathCacheKey, upgraded)
                    com.anuj.obsidian.ui.components.ArtworkAvailabilityCache.clearTrackMissing(track)
                    return@synchronized upgraded
                }
            }

            if (!localExtractionTimedOut && !onlineLookupContended && (hasStorageReadPermission(context) || track.localFilePath.isBlank())) {
                val negativeSentinel = when {
                    skipHeavyTagParser -> NEGATIVE_FAST_LOCAL_SENTINEL
                    effectiveAllowNetworkLookup -> NEGATIVE_SENTINEL
                    else -> NEGATIVE_LOCAL_SENTINEL
                }
                putPathCache(pathCacheKey, negativeSentinel)
            }
            ""
        }
    }

    @Volatile
    var isAppOfflineMode: Boolean = false

    internal const val ONLINE_LOOKUP_BUSY_SENTINEL = FastAlbumArtOnlineAndFallbackHelper.ONLINE_LOOKUP_BUSY_SENTINEL

    internal fun fetchOnlineCoverArtUrlQuick(
        title: String,
        artist: String,
        waitIfBusy: Boolean = false
    ): String = FastAlbumArtOnlineAndFallbackHelper.fetchOnlineCoverArtUrlQuick(
        title = title,
        artist = artist,
        waitIfBusy = waitIfBusy
    )

    fun getOrCreateFallbackNotificationBitmap(context: Context, sizePx: Int = 384): Bitmap? =
        FastAlbumArtOnlineAndFallbackHelper.getOrCreateFallbackNotificationBitmap(context, sizePx)

    internal fun readBytesBoundedInternal(input: java.io.InputStream): ByteArray? =
        readBytesBounded(input)

    fun getArtworkBitmap(context: Context, track: DownloadedTrack, targetSize: Int = 512): Bitmap? =
        FastAlbumArtOnlineAndFallbackHelper.getArtworkBitmap(context, track, targetSize)

    /**
     * Atomically writes a compressed JPEG bitmap via a sibling temp file + rename so
     * concurrent readers never observe half-written or corrupt thumbnail files.
     */
    private fun writeBitmapAtomic(bitmap: Bitmap, targetFile: File, quality: Int = 92): Boolean {
        if (bitmap.isRecycled) return false
        val parent = targetFile.parentFile ?: targetFile.absoluteFile.parentFile ?: return false
        if (!parent.exists()) {
            runCatching { parent.mkdirs() }
        }
        val tmpFile = File(parent, "${targetFile.name}.${System.nanoTime()}.tmp")
        return try {
            FileOutputStream(tmpFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 100), fos)
                fos.flush()
            }
            if (tmpFile.exists() && tmpFile.length() > 64L) {
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                targetFile.exists() && targetFile.length() > 64L
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    /**
     * Get high-resolution JPEG bytes for MediaMetadata.setArtworkData(...)
     */
    fun getArtworkBytes(context: Context, track: DownloadedTrack): ByteArray? =
        FastAlbumArtOnlineAndFallbackHelper.getArtworkBytes(context, track)
}

