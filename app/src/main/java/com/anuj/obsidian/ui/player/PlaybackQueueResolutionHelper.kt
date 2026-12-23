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
import com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager
import com.anuj.obsidian.ui.AutoplayMode
import com.anuj.obsidian.util.AlacAudioDecoder
import com.anuj.obsidian.util.MediaFileValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

internal object PlaybackQueueResolutionHelper {

    private const val TAG = "AudioPlayerManager"

    fun trackIdentityKey(track: DownloadedTrack): String = when {
        track.id > 0L -> "id:${track.id}"
        track.localFilePath.isNotBlank() -> "path:${track.localFilePath}"
        else -> "meta:${track.title.lowercase()}|${track.artist.lowercase()}|${track.album.lowercase()}|${track.durationSeconds}"
    }

    /**
     * True when [candidate] is the same logical recording as [target]. Stable identity (row id or
     * file path) wins; title/artist are only compared when either side lacks one, and duration
     * must then be compatible so a live/alternate cut is never swapped for the original.
     */
    fun isSameTrackForSelection(target: DownloadedTrack, candidate: DownloadedTrack): Boolean {
        if (target === candidate) return true
        if (target.id > 0L && candidate.id > 0L) return target.id == candidate.id
        if (target.localFilePath.isNotBlank() && candidate.localFilePath.isNotBlank()) {
            return target.localFilePath == candidate.localFilePath
        }
        if (!target.title.trim().equals(candidate.title.trim(), ignoreCase = true)) return false
        if (!target.artist.trim().equals(candidate.artist.trim(), ignoreCase = true)) return false
        return target.durationSeconds <= 0 || candidate.durationSeconds <= 0 ||
            abs(target.durationSeconds - candidate.durationSeconds) <= 10
    }

    /**
     * Returns [list] with [target] guaranteed at the returned index. When the clicked track is
     * absent (refreshed chart, filtered list, stale snapshot) it is prepended instead of falling
     * back to index 0, which used to play a different song under the clicked track's metadata.
     */
    fun ensureTrackInList(
        target: DownloadedTrack,
        list: List<DownloadedTrack>
    ): Pair<List<DownloadedTrack>, Int> {
        val index = list.indexOfFirst { isSameTrackForSelection(target, it) }
        if (index >= 0) return list to index
        return (listOf(target) + list) to 0
    }

    fun isOnlineTrack(track: DownloadedTrack?): Boolean {
        if (track == null) return false
        val path = track.localFilePath.trim()
        if (path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true) ||
            path.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)
        ) {
            return true
        }
        if (path.startsWith("/") ||
            path.startsWith("content://", ignoreCase = true) ||
            path.startsWith("file://", ignoreCase = true) ||
            path.startsWith("android.resource://", ignoreCase = true) ||
            path.startsWith("asset://", ignoreCase = true)
        ) {
            return false
        }
        return track.id <= 0L
    }

    internal fun buildAutoplayCandidates(
        library: List<DownloadedTrack>,
        currentTrack: DownloadedTrack?,
        isShuffled: Boolean,
        shuffleSeed: Long,
        recentTrackIds: Set<Long>,
        recommendedTrack: DownloadedTrack?,
        onlineChartTracks: List<DownloadedTrack> = emptyList(),
        allowOnlineCharts: Boolean = isOnlineTrack(currentTrack) && onlineChartTracks.isNotEmpty(),
        // Preview-only: return just the first candidate, skipping work that
        // cannot affect it (see branches). Default keeps full ordering for playback.
        firstOnly: Boolean = false
    ): List<DownloadedTrack> {
        val result = ArrayList<DownloadedTrack>(
            (if (allowOnlineCharts) onlineChartTracks.size else library.size) + 1
        )
        val seenKeys = HashSet<String>((library.size + onlineChartTracks.size) * 2 + 4)
        currentTrack?.let { seenKeys.add(trackIdentityKey(it)) }

        if (allowOnlineCharts) {
            if (isShuffled) {
                val freshCharts = ArrayList<DownloadedTrack>(onlineChartTracks.size + 1)
                val recentCharts = ArrayList<DownloadedTrack>()
                for (candidate in onlineChartTracks) {
                    if (seenKeys.add(trackIdentityKey(candidate))) {
                        if (candidate.id !in recentTrackIds) {
                            freshCharts.add(candidate)
                        } else {
                            recentCharts.add(candidate)
                        }
                    }
                }
                if (recommendedTrack != null &&
                    isOnlineTrack(recommendedTrack) &&
                    seenKeys.add(trackIdentityKey(recommendedTrack))
                ) {
                    if (recommendedTrack.id !in recentTrackIds) {
                        freshCharts.add(recommendedTrack)
                    } else {
                        recentCharts.add(recommendedTrack)
                    }
                }
                SmartShuffleAlgorithms.shuffleUniformInPlace(freshCharts, Random(shuffleSeed))
                SmartShuffleAlgorithms.shuffleUniformInPlace(recentCharts, Random(shuffleSeed xor -7046029254386353131L))
                result.addAll(freshCharts)
                result.addAll(recentCharts)
                if (result.isNotEmpty()) return result
            } else {
                if (recommendedTrack != null &&
                    isOnlineTrack(recommendedTrack) &&
                    seenKeys.add(trackIdentityKey(recommendedTrack))
                ) {
                    result.add(recommendedTrack)
                }
                if (firstOnly && result.isNotEmpty()) return result
                val recentCharts = ArrayList<DownloadedTrack>()
                for (candidate in onlineChartTracks) {
                    if (seenKeys.add(trackIdentityKey(candidate))) {
                        if (candidate.id !in recentTrackIds) {
                            result.add(candidate)
                        } else {
                            recentCharts.add(candidate)
                        }
                    }
                }
                result.addAll(recentCharts)
                if (result.isNotEmpty()) return result
            }
        }

        // Offline songs MUST NEVER pull from online charts or online recommendations.
        val safeRecommended = if (allowOnlineCharts) {
            recommendedTrack
        } else {
            recommendedTrack?.takeUnless { isOnlineTrack(it) }
        }

        if (isShuffled) {
            // Personalised pick stays first — shuffle only randomises the fallback fill.
            if (safeRecommended != null && seenKeys.add(trackIdentityKey(safeRecommended))) {
                result.add(safeRecommended)
            }
            val fresh = ArrayList<DownloadedTrack>(library.size)
            val recent = ArrayList<DownloadedTrack>()
            for (candidate in library) {
                if (!allowOnlineCharts && isOnlineTrack(candidate)) continue
                if (seenKeys.add(trackIdentityKey(candidate))) {
                    if (candidate.id !in recentTrackIds) {
                        fresh.add(candidate)
                    } else {
                        recent.add(candidate)
                    }
                }
            }
            SmartShuffleAlgorithms.shuffleUniformInPlace(fresh, Random(shuffleSeed))
            SmartShuffleAlgorithms.shuffleUniformInPlace(recent, Random(shuffleSeed xor -7046029254386353131L))
            result.addAll(fresh)
            result.addAll(recent)
            return result
        }

        if (safeRecommended != null && seenKeys.add(trackIdentityKey(safeRecommended))) {
            result.add(safeRecommended)
        }
        if (library.isEmpty()) return result

        val curArtist = currentTrack?.artist?.trim().orEmpty()
        val curGenre = currentTrack?.genre?.trim().orEmpty()
        val freshSameArtist = ArrayList<DownloadedTrack>()
        val recentSameArtist = ArrayList<DownloadedTrack>()
        val freshSameGenre = ArrayList<DownloadedTrack>()
        val recentSameGenre = ArrayList<DownloadedTrack>()
        val freshOther = ArrayList<DownloadedTrack>()
        val recentOther = ArrayList<DownloadedTrack>()
        for (t in library) {
            if (!allowOnlineCharts && isOnlineTrack(t)) continue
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
        fun addBucketSeries(buckets: List<List<DownloadedTrack>>) {
            var index = 0
            while (true) {
                var addedAny = false
                for (bucket in buckets) {
                    val track = bucket.getOrNull(index) ?: continue
                    if (seenKeys.add(trackIdentityKey(track))) {
                        result.add(track)
                        addedAny = true
                    }
                }
                if (!addedAny) return
                index++
            }
        }
        // Round-robin artist -> genre -> discovery so autoplay feels varied instead of playing
        // every same-artist track before moving on.
        addBucketSeries(listOf(freshSameArtist, freshSameGenre, freshOther))
        addBucketSeries(listOf(recentSameArtist, recentSameGenre, recentOther))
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
        nextRecommendedTrackProvider: () -> ((DownloadedTrack?) -> DownloadedTrack?)?,
        isOfflineModeProvider: () -> Boolean = { false },
        onlineChartTracksProvider: () -> List<DownloadedTrack> = { emptyList() }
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
            val currentTrack = currentPlayingTrackProvider()
            if (currentTrack == null) return emptyList()
            val isShuffled = shuffleManager.isShuffleEnabled()
            // The implicit library queue is not materialized in Up Next: only an explicit
            // queue/context or an active shuffle order is shown. Playback and auto-advance
            // read their own paths and stay unchanged.
            val hideImplicitUpcoming = !shuffleManager.isExplicitQueue() && !isShuffled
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
            val base = if (hideImplicitUpcoming) {
                emptyList()
            } else {
                shuffleManager.getUpcomingQueueEntries(
                    maxCount = maxCount,
                    includeWrapAround = shouldWrapUpcoming
                )
            }
            if (base.size >= maxCount) return base

            isShuffledSnapshot = isShuffled
            result = ArrayList(base.size + 32)
            seenKeys = HashSet(base.size + 64)
            seenEntryIds = HashSet(base.size + 32)
            seenKeys.add(trackIdentityKey(currentTrack))
            for (entry in base) {
                if (seenEntryIds.add(entry.entryId)) {
                    seenKeys.add(trackIdentityKey(entry.track))
                    result.add(entry)
                }
            }

            if (!hideImplicitUpcoming && shouldWrapUpcoming && result.size < maxCount) {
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
                    currentTrackSnapshot = currentTrack
                    recProvider = nextRecommendedTrackProvider()
                    shuffleSeed = shuffleManager.getAutoplayShuffleSeed()
                    recentIdsSnapshot = recentAutoplayTrackIdsProvider()
                }
            }
        }

        if (needsAutoplayFill && result.size < maxCount) {
            val lib = synchronized(playerLock) {
                val allLib = allLibraryTracksProvider()
                if (allLib.size > shuffleManager.getLibraryContext().size) {
                    allLib
                } else {
                    shuffleManager.getLibraryContext().ifEmpty { allLib }
                }
            }
            val allowOnlineCharts = isOnlineTrack(currentTrackSnapshot) && !isOfflineModeProvider()
            val chartCandidates = if (allowOnlineCharts) {
                runCatching { onlineChartTracksProvider() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val recommended = runCatching { recProvider?.invoke(currentTrackSnapshot) }.getOrNull()
                ?.takeIf { allowOnlineCharts || !isOnlineTrack(it) }
            val orderedCandidates = buildAutoplayCandidates(
                library = lib,
                currentTrack = currentTrackSnapshot,
                isShuffled = isShuffledSnapshot,
                shuffleSeed = shuffleSeed,
                recentTrackIds = recentIdsSnapshot,
                recommendedTrack = recommended,
                onlineChartTracks = chartCandidates,
                allowOnlineCharts = allowOnlineCharts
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
        recentAutoplayTrackIdsProvider: () -> Set<Long> = { emptySet() },
        isOfflineModeProvider: () -> Boolean = { false },
        onlineChartTracksProvider: () -> List<DownloadedTrack> = { emptyList() }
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
            val currentTrack = currentPlayingTrackProvider()
            if (currentTrack == null) return emptyList()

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
                currentTrackSnapshot = currentTrack
                recProvider = nextRecommendedTrackProvider()
                isShuffledSnapshot = shuffleManager.isShuffleEnabled()
                shuffleSeed = shuffleManager.getAutoplayShuffleSeed()
                recentIdsSnapshot = recentAutoplayTrackIdsProvider()
            }
        }

        if (needsAutoplayRecommendation) {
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
            val allowOnlineCharts = isOnlineTrack(currentTrackSnapshot) && !isOfflineModeProvider()
            val chartCandidates = if (allowOnlineCharts) {
                runCatching { onlineChartTracksProvider() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val recommended = runCatching { recProvider?.invoke(currentTrackSnapshot) }.getOrNull()
                ?.takeIf { allowOnlineCharts || !isOnlineTrack(it) }
            val orderedCandidates = buildAutoplayCandidates(
                library = lib,
                currentTrack = currentTrackSnapshot,
                isShuffled = isShuffledSnapshot,
                shuffleSeed = shuffleSeed,
                recentTrackIds = recentIdsSnapshot,
                recommendedTrack = recommended,
                onlineChartTracks = chartCandidates,
                allowOnlineCharts = allowOnlineCharts
            )
            for (track in orderedCandidates) {
                if (shuffleManager.isTrackExcludedFromAutoplay(track)) continue
                if (seenTrackIds.add(track.id)) {
                    if (track.localFilePath.startsWith("http", ignoreCase = true)) {
                        registerDirectStreamUrl(track, track.localFilePath)
                    } else {
                        NetworkMusicServerManager.resolveStreamUrl(track.localFilePath)
                            ?.let { registerDirectStreamUrl(track, it) }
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

        // 0. Credential-free NAS ref: mint a fresh authenticated URL instead of persisting/reusing one.
        if (path.startsWith(DownloadedTrack.SUBSONIC_STREAM_REF_PREFIX, ignoreCase = true)) {
            val freshUrl = if (isOfflineMode) null else NetworkMusicServerManager.resolveStreamUrl(path)
            if (freshUrl.isNullOrBlank()) {
                Log.w(TAG, "Unresolved Subsonic stream ref for '${track.title}' (offline=$isOfflineMode)")
                return null
            }
            val refCacheKey = getStreamCacheKey(track)
            resolvedStreamUrls[refCacheKey] = freshUrl
            if (track.id != 0L) resolvedStreamUrls["id_${track.id}"] = freshUrl
            return Uri.parse(freshUrl)
        }

        // 1. Fully-downloaded local file on disk or direct URI
        val shouldCheckAlac = track.format.equals("ALAC", true) ||
            !AlacAudioDecoder.isDefinitelyNonAlacFormat(track.format)

        suspend fun resolveLocalPlayableUri(sourcePathOrUri: String, directUri: Uri): Uri? {
            if (!shouldCheckAlac) return directUri
            val isExplicitAlacHint = track.format.equals("ALAC", true) ||
                sourcePathOrUri.substringBefore('?').endsWith(".alac", ignoreCase = true) ||
                sourcePathOrUri.substringBefore('?').endsWith(".caf", ignoreCase = true)

            return when (val inspection = AlacAudioDecoder.inspectAlacFile(context, sourcePathOrUri)) {
                is com.anuj.obsidian.util.AlacInspectResult.Alac -> {
                    val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                    when (
                        val decodeRes = AlacAudioDecoder.decodeAlacWithDiagnostics(
                            context = context,
                            sourcePath = sourcePathOrUri,
                            isCancelled = { job?.isActive == false }
                        )
                    ) {
                        is com.anuj.obsidian.util.AlacDecodeResult.Success -> Uri.fromFile(decodeRes.wavFile)
                        is com.anuj.obsidian.util.AlacDecodeResult.Failure -> {
                            Log.e(TAG, "ALAC decode failed for '${track.title}': ${decodeRes.reason}")
                            // Do not hand a corrupt/unplayable ALAC file to ExoPlayer only to loop in recovery.
                            null
                        }
                    }
                }

                is com.anuj.obsidian.util.AlacInspectResult.NotAlac -> {
                    // Confirmed non-ALAC (e.g. AAC M4A or LPCM CAF): play directly via Media3.
                    directUri
                }

                is com.anuj.obsidian.util.AlacInspectResult.Invalid -> {
                    if (isExplicitAlacHint || inspection.reason.contains("ALAC", ignoreCase = true)) {
                        Log.e(TAG, "Invalid ALAC source for '${track.title}': ${inspection.reason}")
                        // Record diagnostic against both resolved URI and track.localFilePath for UI reporting
                        AlacAudioDecoder.decodeAlacWithDiagnostics(context, sourcePathOrUri)
                        null
                    } else {
                        directUri
                    }
                }
            }
        }

        if (path.isNotBlank() && !path.endsWith(".downloading")) {
            if (path.startsWith("content://") ||
                path.startsWith("file://") ||
                path.startsWith("android.resource://") ||
                path.startsWith("asset://")
            ) {
                return resolveLocalPlayableUri(path, Uri.parse(path))
            } else if (path.startsWith("/")) {
                val f = File(path)
                if (f.exists() && f.length() > 0L) {
                    return resolveLocalPlayableUri(path, Uri.fromFile(f))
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
                            val mediaUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                            return resolveLocalPlayableUri(mediaUri.toString(), mediaUri)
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
                    return resolveLocalPlayableUri(mediaStoreUri.toString(), mediaStoreUri)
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
                        com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it)
                }
        }

        // 2. Direct HTTP Stream URL from track.localFilePath (skip expired signed URLs)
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
            } else if (cached.startsWith("http://", ignoreCase = true) ||
                cached.startsWith("https://", ignoreCase = true)
            ) {
                resolvedStreamUrls.remove(cacheKey)
                if (track.id != 0L) resolvedStreamUrls.remove("id_${track.id}")
            } else {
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

        // 5. Fetch Stream URL Online via catalog or UnifiedExtractionCoordinator fallback
        if (!isOfflineMode) {
            try {
                val resolvedUrl = withTimeoutOrNull(8500L) {
                    val fetched = MusicApiService.resolveFullLengthStreamUrl(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationSeconds = track.durationSeconds.takeIf { it > 0 } ?: 180,
                        isrc = track.isrc,
                        providerSource = track.providerSource
                    )
                    extractPrimarySafeUrl(fetched)
                }
                if (resolvedUrl != null) {
                    resolvedStreamUrls[cacheKey] = resolvedUrl
                    if (track.id != 0L) resolvedStreamUrls["id_${track.id}"] = resolvedUrl
                    return Uri.parse(resolvedUrl)
                }

                if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
                    val item = com.anuj.obsidian.data.model.SearchResultItem(
                        id = if (track.providerSource.contains("YouTube", true)) {
                            val vid = com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.extractYouTubeVideoId(path)
                            if (vid.isNotBlank()) "yt_$vid" else "trk_${track.id}"
                        } else {
                            "trk_${track.id}"
                        },
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationSeconds = track.durationSeconds.coerceAtLeast(0),
                        coverUrl = track.albumArtUrl,
                        provider = track.providerSource.ifBlank { "Auto" },
                        isrc = track.isrc,
                        releaseYear = track.releaseDate,
                        streamUrl = ""
                    )
                    val unifiedOutcome = com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.resolveForPlayback(
                        context = context,
                        item = item
                    )
                    if (unifiedOutcome is com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator.PlaybackResolution.Success &&
                        unifiedOutcome.playableUriOrUrl.isNotBlank()
                    ) {
                        val uriStr = unifiedOutcome.playableUriOrUrl
                        resolvedStreamUrls[cacheKey] = uriStr
                        if (track.id != 0L) resolvedStreamUrls["id_${track.id}"] = uriStr
                        return Uri.parse(uriStr)
                    }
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
