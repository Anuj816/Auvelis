package com.anuj.obsidian.ui.player

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.Player
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.util.MediaFileValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

internal object PlaybackQueueResolutionHelper {

    private const val TAG = "AudioPlayerManager"

    fun trackIdentityKey(track: DownloadedTrack): String = when {
        track.id > 0L -> "id:${track.id}"
        track.localFilePath.isNotBlank() -> "path:${track.localFilePath}"
        else -> "meta:${track.title.lowercase()}|${track.artist.lowercase()}|${track.album.lowercase()}|${track.durationSeconds}"
    }

    internal fun buildAutoplayCandidates(
        library: List<DownloadedTrack>,
        currentTrack: DownloadedTrack?,
        isShuffled: Boolean,
        shuffleSeed: Long,
        recentTrackIds: Set<Long>,
        recommendedTrack: DownloadedTrack?
    ): List<DownloadedTrack> {
        val result = ArrayList<DownloadedTrack>(library.size + 1)
        val seenKeys = HashSet<String>(library.size * 2 + 4)
        currentTrack?.let { seenKeys.add(trackIdentityKey(it)) }
        if (recommendedTrack != null && seenKeys.add(trackIdentityKey(recommendedTrack))) {
            result.add(recommendedTrack)
        }
        if (library.isEmpty()) return result

        val curArtist = currentTrack?.artist?.trim().orEmpty()
        val curGenre = currentTrack?.genre?.trim().orEmpty()
        val orderedLib = if (isShuffled) {
            val similar = ArrayList<DownloadedTrack>()
            val rest = ArrayList<DownloadedTrack>()
            for (candidate in library) {
                val matches = (curArtist.isNotBlank() && candidate.artist.equals(curArtist, ignoreCase = true)) ||
                    (curGenre.isNotBlank() && candidate.genre.equals(curGenre, ignoreCase = true))
                if (matches) similar.add(candidate) else rest.add(candidate)
            }
            similar.shuffle(Random(shuffleSeed))
            rest.shuffle(Random(shuffleSeed xor 0x9E3779B9L))
            val fresh = ArrayList<DownloadedTrack>(library.size)
            val recent = ArrayList<DownloadedTrack>()
            for (t in similar) if (t.id !in recentTrackIds) fresh.add(t) else recent.add(t)
            for (t in rest) if (t.id !in recentTrackIds) fresh.add(t) else recent.add(t)
            fresh.addAll(recent)
            fresh
        } else {
            val freshSameArtist = ArrayList<DownloadedTrack>()
            val recentSameArtist = ArrayList<DownloadedTrack>()
            val freshSameGenre = ArrayList<DownloadedTrack>()
            val recentSameGenre = ArrayList<DownloadedTrack>()
            val freshOther = ArrayList<DownloadedTrack>()
            val recentOther = ArrayList<DownloadedTrack>()
            for (t in library) {
                val isFresh = t.id !in recentTrackIds
                when {
                    curArtist.isNotBlank() && t.artist.equals(curArtist, ignoreCase = true) ->
                        if (isFresh) freshSameArtist.add(t) else recentSameArtist.add(t)
                    curGenre.isNotBlank() && t.genre.equals(curGenre, ignoreCase = true) ->
                        if (isFresh) freshSameGenre.add(t) else recentSameGenre.add(t)
                    else ->
                        if (isFresh) freshOther.add(t) else recentOther.add(t)
                }
            }
            ArrayList<DownloadedTrack>(library.size).apply {
                addAll(freshSameArtist)
                addAll(freshSameGenre)
                addAll(freshOther)
                addAll(recentSameArtist)
                addAll(recentSameGenre)
                addAll(recentOther)
            }
        }
        for (track in orderedLib) {
            if (seenKeys.add(trackIdentityKey(track))) {
                result.add(track)
            }
        }
        return result
    }

    fun getUpcomingQueueEntries(
        maxCount: Int,
        playerLock: Any,
        shuffleManager: ShuffleManager,
        allLibraryTracksProvider: () -> List<DownloadedTrack>,
        currentPlayingTrackProvider: () -> DownloadedTrack?,
        currentRepeatModeProvider: () -> Int,
        autoplayModeProvider: () -> AutoplayMode,
        recentAutoplayTrackIdsProvider: () -> Set<Long>,
        nextRecommendedTrackProvider: () -> ((DownloadedTrack?) -> DownloadedTrack?)?
    ): List<QueueEntry> {
        if (maxCount <= 0) return emptyList()
        var needsAutoplayFill = false
        var currentTrackSnapshot: DownloadedTrack? = null
        var recProvider: ((DownloadedTrack?) -> DownloadedTrack?)? = null
        var isShuffledSnapshot = false
        var shuffleSeed = 1L
        var recentIdsSnapshot: Set<Long> = emptySet()
        val result: ArrayList<QueueEntry>
        val seenKeys: HashSet<String>
        val seenEntryIds: HashSet<String>

        synchronized(playerLock) {
            val isShuffled = shuffleManager.isShuffleEnabled()
            val allLib = allLibraryTracksProvider()
            val activeCtx = shuffleManager.getPlaybackContext()
            // Self-heal truncated shuffle pools OR legacy 400-song snapshots when full library is available
            val needsFullHydration = allLib.size > 1 && (
                (isShuffled && shuffleManager.getShuffledEntries().size <= 1) ||
                    (activeCtx.sourceType == com.anuj.obsidian.data.model.PlaybackSourceType.ALL_SONGS &&
                        activeCtx.entries.isNotEmpty() &&
                        allLib.size > activeCtx.entries.size)
                )
            if (needsFullHydration) {
                shuffleManager.setLibraryTracks(allLib)
            }
            val currentRepeatMode = currentRepeatModeProvider()
            val autoplayMode = autoplayModeProvider()
            // Only wrap around the active context/shuffled traversal when Repeat All is explicitly enabled
            val shouldWrapUpcoming = currentRepeatMode == Player.REPEAT_MODE_ALL
            val base = shuffleManager.getUpcomingQueueEntries(
                maxCount = maxCount,
                includeWrapAround = shouldWrapUpcoming
            )
            if (base.size >= maxCount) return base

            isShuffledSnapshot = isShuffled
            result = ArrayList(base.size + 32)
            seenKeys = HashSet(base.size + 64)
            seenEntryIds = HashSet(base.size + 32)
            currentPlayingTrackProvider()?.let { seenKeys.add(trackIdentityKey(it)) }
            for (entry in base) {
                if (seenEntryIds.add(entry.entryId)) {
                    seenKeys.add(trackIdentityKey(entry.track))
                    result.add(entry)
                }
            }

            if (shouldWrapUpcoming && result.size < maxCount) {
                val contextEntries = if (isShuffled) {
                    shuffleManager.getShuffledEntries()
                } else {
                    shuffleManager.getPlaybackContext().entries
                }
                for (entry in contextEntries) {
                    if (seenKeys.add(trackIdentityKey(entry.track)) && seenEntryIds.add(entry.entryId)) {
                        result.add(entry)
                        if (result.size >= maxCount) break
                    }
                }
            }

            if (autoplayMode == AutoplayMode.AUTOPLAY_LIBRARY && result.size < maxCount) {
                val allSongsAlreadyCovered = shuffleManager.getPlaybackContext().sourceType ==
                    com.anuj.obsidian.data.model.PlaybackSourceType.ALL_SONGS &&
                    allLib.isNotEmpty() &&
                    seenKeys.size >= allLib.size
                if (!allSongsAlreadyCovered) {
                    needsAutoplayFill = true
                    currentTrackSnapshot = currentPlayingTrackProvider()
                    recProvider = nextRecommendedTrackProvider()
                    shuffleSeed = (currentTrackSnapshot?.id ?: 1L) xor
                        shuffleManager.getShuffleTraversal().traversalOrder.hashCode().toLong()
                    recentIdsSnapshot = recentAutoplayTrackIdsProvider()
                }
            }
        }

        if (needsAutoplayFill && result.size < maxCount) {
            val recommended = runCatching { recProvider?.invoke(currentTrackSnapshot) }.getOrNull()
            val lib = synchronized(playerLock) {
                val allLib = allLibraryTracksProvider()
                if (allLib.size > shuffleManager.getLibraryContext().size) {
                    allLib
                } else {
                    shuffleManager.getLibraryContext().ifEmpty { allLib }
                }
            }
            val orderedCandidates = buildAutoplayCandidates(
                library = lib,
                currentTrack = currentTrackSnapshot,
                isShuffled = isShuffledSnapshot,
                shuffleSeed = shuffleSeed,
                recentTrackIds = recentIdsSnapshot,
                recommendedTrack = recommended
            )
            for (track in orderedCandidates) {
                if (shuffleManager.isTrackExcludedFromAutoplay(track)) continue
                if (seenKeys.add(trackIdentityKey(track))) {
                    result.add(track.toQueueEntry())
                    if (result.size >= maxCount) break
                }
            }
        }
        return result
    }

    fun getNextUpcomingEntries(
        maxCount: Int,
        playerLock: Any,
        shuffleManager: ShuffleManager,
        allLibraryTracksProvider: () -> List<DownloadedTrack>,
        currentPlayingTrackProvider: () -> DownloadedTrack?,
        currentQueueEntryProvider: () -> QueueEntry?,
        currentRepeatModeProvider: () -> Int,
        autoplayModeProvider: () -> AutoplayMode,
        nextRecommendedTrackProvider: () -> ((DownloadedTrack?) -> DownloadedTrack?)?,
        registerDirectStreamUrl: (DownloadedTrack, String) -> Unit,
        recentAutoplayTrackIdsProvider: () -> Set<Long> = { emptySet() }
    ): List<QueueEntry> {
        if (maxCount <= 0) return emptyList()
        var needsAutoplayRecommendation = false
        var currentTrackSnapshot: DownloadedTrack? = null
        var recProvider: ((DownloadedTrack?) -> DownloadedTrack?)? = null
        var isShuffledSnapshot = false
        var shuffleSeed = 1L
        var recentIdsSnapshot: Set<Long> = emptySet()
        val result = ArrayList<QueueEntry>(minOf(maxCount, 64))
        val seenEntryIds = HashSet<String>()

        fun addIfUnique(entry: QueueEntry) {
            if (result.size < maxCount && seenEntryIds.add(entry.entryId)) {
                result.add(entry)
            }
        }

        synchronized(playerLock) {
            // 1. Explicit Queue has highest priority
            val explicit = shuffleManager.getExplicitQueueEntries()
            for (entry in explicit) {
                addIfUnique(entry)
                if (result.size >= maxCount) return result
            }

            // 2. Upcoming context or shuffle traversal
            val upcoming = shuffleManager.getUpcomingQueueEntries(maxCount * 2)
            for (entry in upcoming) {
                addIfUnique(entry)
                if (result.size >= maxCount) return result
            }

            // 3. Repeat-All wrap-around
            val currentRepeatMode = currentRepeatModeProvider()
            val effectiveRepeat = if (currentRepeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else currentRepeatMode
            if (effectiveRepeat == Player.REPEAT_MODE_ALL) {
                val contextEntries = if (shuffleManager.isShuffleEnabled()) {
                    shuffleManager.getShuffledEntries()
                } else {
                    shuffleManager.getPlaybackContext().entries
                }
                val currentEntryId = currentQueueEntryProvider()?.entryId
                for (entry in contextEntries) {
                    if (entry.entryId != currentEntryId) {
                        addIfUnique(entry)
                        if (result.size >= maxCount) return result
                    }
                }
            }

            // 4. Smart Recommendation & Autoplay Library fallback (prepare provider call outside playerLock)
            if (autoplayModeProvider() == AutoplayMode.AUTOPLAY_LIBRARY && result.size < maxCount) {
                needsAutoplayRecommendation = true
                currentTrackSnapshot = currentPlayingTrackProvider()
                recProvider = nextRecommendedTrackProvider()
                isShuffledSnapshot = shuffleManager.isShuffleEnabled()
                shuffleSeed = (currentTrackSnapshot?.id ?: 1L) xor
                    shuffleManager.getShuffleTraversal().traversalOrder.hashCode().toLong()
                recentIdsSnapshot = recentAutoplayTrackIdsProvider()
            }
        }

        if (needsAutoplayRecommendation) {
            val recommended = runCatching { recProvider?.invoke(currentTrackSnapshot) }.getOrNull()
            val seenTrackIds = HashSet<Long>(result.size * 2 + 16).apply {
                currentTrackSnapshot?.id?.let { add(it) }
                for (entry in result) add(entry.track.id)
            }
            val lib = synchronized(playerLock) {
                val allLib = allLibraryTracksProvider()
                if (allLib.size > shuffleManager.getLibraryContext().size) {
                    allLib
                } else {
                    shuffleManager.getLibraryContext().ifEmpty { allLib }
                }
            }
            val orderedCandidates = buildAutoplayCandidates(
                library = lib,
                currentTrack = currentTrackSnapshot,
                isShuffled = isShuffledSnapshot,
                shuffleSeed = shuffleSeed,
                recentTrackIds = recentIdsSnapshot,
                recommendedTrack = recommended
            )
            for (track in orderedCandidates) {
                if (seenTrackIds.add(track.id)) {
                    if (track.localFilePath.startsWith("http", ignoreCase = true)) {
                        registerDirectStreamUrl(track, track.localFilePath)
                    }
                    addIfUnique(track.toQueueEntry())
                    if (result.size >= maxCount) return result
                }
            }
        }

        return result
    }

    suspend fun resolveTrackMediaUri(
        context: Context,
        track: DownloadedTrack,
        isOfflineMode: Boolean,
        queuePrefetchManager: QueuePrefetchCacheManager,
        resolvedStreamUrls: ConcurrentHashMap<String, String>,
        getStreamCacheKey: (DownloadedTrack) -> String
    ): Uri? {
        val path = track.localFilePath.trim()

        // 1. Fully-downloaded local file on disk or direct URI
        if (path.isNotBlank() && !path.endsWith(".downloading")) {
            if (path.startsWith("content://") ||
                path.startsWith("file://") ||
                path.startsWith("android.resource://") ||
                path.startsWith("asset://")
            ) {
                if (AlacAudioDecoder.isAlacFile(context, path) || track.format.equals("ALAC", true)) {
                    val decoded = AlacAudioDecoder.decodeAlacToWav(context, path)
                    if (decoded != null && decoded.exists()) return Uri.fromFile(decoded)
                }
                return Uri.parse(path)
            } else if (path.startsWith("/")) {
                val f = File(path)
                if (f.exists() && f.length() > 0L) {
                    if (AlacAudioDecoder.isAlacFile(context, path) || track.format.equals("ALAC", true)) {
                        val decoded = AlacAudioDecoder.decodeAlacToWav(context, path)
                        if (decoded != null && decoded.exists()) return Uri.fromFile(decoded)
                    }
                    return Uri.fromFile(f)
                }
                // Try querying MediaStore by DATA path or DISPLAY_NAME for Scoped Storage resilience
                try {
                    val fileName = File(path).name
                    val cursor = context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Audio.Media._ID),
                        "${MediaStore.Audio.Media.DATA} = ? OR ${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                        arrayOf(path, fileName),
                        null
                    )
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val mediaId = it.getLong(0)
                            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Failed resolving MediaStore query for path $path: ${e.message}")
                }
            }
        }

        // Check MediaStore content URI by ID if positive
        if (track.id > 0L) {
            val mediaStoreUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id)
            try {
                context.contentResolver.openFileDescriptor(mediaStoreUri, "r")?.use {
                    val uriStr = mediaStoreUri.toString()
                    if (AlacAudioDecoder.isAlacFile(context, uriStr) || track.format.equals("ALAC", true)) {
                        val decoded = AlacAudioDecoder.decodeAlacToWav(context, uriStr)
                        if (decoded != null && decoded.exists()) return Uri.fromFile(decoded)
                    }
                    return mediaStoreUri
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Failed opening MediaStore URI $mediaStoreUri: ${e.message}")
            }
        }

        // 1b. Pre-fetched Background Queue Cache (next 3 songs disk cache)
        val prefetchedFile = queuePrefetchManager.getCachedFileForTrack(track)
        if (prefetchedFile != null && prefetchedFile.exists() && prefetchedFile.length() > 0L) {
            val cacheKey = getStreamCacheKey(track)
            resolvedStreamUrls[cacheKey] = prefetchedFile.absolutePath
            if (track.id != 0L) {
                resolvedStreamUrls["id_${track.id}"] = prefetchedFile.absolutePath
            }
            return Uri.fromFile(prefetchedFile)
        }

        fun extractPrimarySafeUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return raw.split(",")
                .map { it.trim() }
                .firstOrNull {
                    (it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)) &&
                        MusicApiService.isSafeFullLengthUrl(it)
                }
        }

        // 2. Direct HTTP Stream URL from track.localFilePath
        extractPrimarySafeUrl(path)?.let { primary ->
            return Uri.parse(primary)
        }

        // 3. Registered or Cached Direct Stream URL
        val cacheKey = getStreamCacheKey(track)
        val cached = resolvedStreamUrls[cacheKey] ?: if (track.id != 0L) resolvedStreamUrls["id_${track.id}"] else null
        if (!cached.isNullOrBlank()) {
            val cachedHttp = extractPrimarySafeUrl(cached)
            if (cachedHttp != null) {
                return Uri.parse(cachedHttp)
            } else if (!cached.startsWith("http://", ignoreCase = true) &&
                !cached.startsWith("https://", ignoreCase = true)
            ) {
                val cachedFile = File(cached)
                if (cachedFile.exists() &&
                    !cachedFile.name.endsWith(".downloading") &&
                    MediaFileValidator.validate(cachedFile).isStructurallyValid
                ) {
                    return Uri.fromFile(cachedFile)
                }
            }
        }

        // 4. Active Progressive Download Session: Check temp file with data or stream URL
        val activeSession = ProgressiveDownloadSessionRegistry.findSession(track.id, track.title, track.artist)
        if (activeSession != null) {
            if (activeSession.tempFile.exists() &&
                MediaFileValidator.validate(activeSession.tempFile).isStructurallyValid
            ) {
                return Uri.fromFile(activeSession.tempFile)
            }
            val sessionHttp = extractPrimarySafeUrl(activeSession.sourceStreamUrl)
            if (sessionHttp != null) {
                resolvedStreamUrls[cacheKey] = sessionHttp
                return Uri.parse(sessionHttp)
            }
        }

        // 5. Fetch Stream URL Online if not offline
        if (!isOfflineMode) {
            try {
                val fetched = withTimeoutOrNull(8500L) {
                    MusicApiService.resolveFullLengthStreamUrl(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationSeconds = track.durationSeconds.coerceAtLeast(180),
                        providerSource = track.providerSource
                    )
                }
                val primaryFetched = extractPrimarySafeUrl(fetched)
                if (primaryFetched != null) {
                    resolvedStreamUrls[cacheKey] = primaryFetched
                    return Uri.parse(primaryFetched)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "AudioPlayerManager.resolveTrackMediaUri - fetch attempt")
                Log.w(TAG, "Stream resolution fallback note: ${e.message}")
            }
        }

        // 6. Resilient Master Buffer Fallback
        val bufferDir = File(context.cacheDir, "StreamMasterBuffer").apply { mkdirs() }
        val targetCache = File(bufferDir, "stream_${track.id}.wav")
        if (targetCache.exists()) {
            val validation = MediaFileValidator.validate(targetCache)
            if (validation.isStructurallyValid) {
                resolvedStreamUrls[cacheKey] = targetCache.absolutePath
                return Uri.fromFile(targetCache)
            }
        }

        Log.e(TAG, "Failed to resolve valid audio stream for: ${track.title} (${track.id})")
        return null
    }
}
