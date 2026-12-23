package com.anuj.obsidian.ui.player

import android.util.Log
import androidx.media3.common.Player
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.data.model.ShuffleTraversal
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.viewmodel.favoriteTrackMatches
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

@androidx.compose.runtime.Immutable
data class PlaybackHistory(
    val trackId: Long,
    val timestamp: Long,
    val position: Float,
    val context: PlaybackSourceType
)

@androidx.compose.runtime.Immutable
data class QueueState(
    val explicitQueue: List<QueueEntry>,
    val playbackContext: PlaybackContext,
    val shuffleTraversal: ShuffleTraversal,
    val playbackHistory: List<PlaybackHistory>,
    val recentlyPlayed: List<Long>
)

enum class ShuffleMode {
    OFF,                          // No shuffle
    ALL,                          // Shuffle all tracks
    SMART_SHUFFLE,                // Priority-queue balanced shuffle avoiding artist repeats in a short track window
    RECENT_BIAS,                  // Prefer recently played
    ENERGY_FLOW,                  // Smooth BPM/duration/genre transitions
    GENRE_TRANSITIONS,            // Stay within genre clusters
    DISCOVERY,                    // Minimize repeats, surface unknown tracks
    SMART_MIX                     // Shuffle categories and songs with artist cooldown
}

/**
 * Unified Poweramp-Style Playback, Queue, and Shuffle Architecture:
 *
 * 1. Playback Context:
 *    - Direct 1:1 reflection of the current Library / Folder / Album / Playlist list (unlimited size).
 *    - Tracks occurrences by [QueueEntry.entryId].
 *
 * 2. Explicit Queue Priority:
 *    - Tracks queued via "Play Next" / "Add to Queue" are stored as [QueueEntry]s and played FIFO.
 *
 * 3. Unified Shuffle Engine:
 *    - Single [rebuildShuffledOrder] pipeline + O(1) [shuffledIndexByEntryId] lookup table.
 *    - Bidirectional mode synchronization between [ShuffleMode] and [AdvancedShuffleMode].
 *    - Seamless unlimited library hydration for both shuffled and unshuffled [PlaybackSourceType.ALL_SONGS].
 *
 * Concurrency / Lock Hierarchy:
 *    AudioPlayerManager.playerLock -> ShuffleManager (this)
 *    All internal mutable collections are strictly guarded by ShuffleManager's intrinsic monitor
 *    (@Synchronized) with ZERO nested secondary collection locks. Never acquire playerLock from here.
 */
class ShuffleManager {

    private val explicitQueue = ArrayList<QueueEntry>()

    @Volatile
    private var playbackContext = PlaybackContext()

    @Volatile
    private var shuffleTraversal = ShuffleTraversal()

    @Volatile
    private var activeSmartShuffleMode: ShuffleMode = ShuffleMode.OFF

    private val shuffledEntries = ArrayList<QueueEntry>()
    private val shuffledIndexByEntryId = HashMap<String, Int>()

    @Volatile
    private var isPlayingFromExplicitQueue = false

    /**
     * UI materialization marker: true when playback was explicitly chosen by the user
     * (a non-library playback context or an explicit queue) instead of the implicit library.
     */
    @Volatile
    private var explicitQueueActive = false
    private var savedContextPositionBeforeQueue: Int? = null
    private var savedShufflePositionBeforeQueue: Int? = null
    private var lastPlayedQueueEntry: QueueEntry? = null

    @Volatile
    private var queueReturnMode = QueueReturnMode.RETURN_TO_PREVIOUS

    private val playHistory = ArrayDeque<Long>()
    private val playedEntryBackStack = ArrayDeque<QueueEntry>()
    private val maxHistorySize = 100

    private val fullPlaybackHistory = ArrayList<PlaybackHistory>()
    private val recentlyPlayedWindow = LinkedHashSet<Long>()
    private val maxHistoryWindow = 80

    private val libraryTracks = ArrayList<DownloadedTrack>()
    private val excludedAutoplayTrackKeys = HashSet<String>()
    private val queueRevisionCounter = AtomicLong(1L)
    private val reshuffleSeqCounter = AtomicLong(0L)
    private val autoplayShuffleNonce = AtomicLong(SmartShuffleAlgorithms.nextSecureSeed())

    companion object {
        private const val TAG = "ShuffleManager"
        const val DEFAULT_ARTIST_COOLDOWN_WINDOW = SmartShuffleAlgorithms.DEFAULT_ARTIST_COOLDOWN_WINDOW

        private fun resolveAdvancedModeForSmartMode(mode: ShuffleMode): AdvancedShuffleMode = when (mode) {
            ShuffleMode.OFF -> AdvancedShuffleMode.SHUFFLE_OFF
            ShuffleMode.ENERGY_FLOW -> AdvancedShuffleMode.SHUFFLE_TRACKS
            ShuffleMode.GENRE_TRANSITIONS -> AdvancedShuffleMode.SHUFFLE_CATEGORIES
            ShuffleMode.SMART_MIX -> AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES
            ShuffleMode.ALL,
            ShuffleMode.SMART_SHUFFLE,
            ShuffleMode.RECENT_BIAS,
            ShuffleMode.DISCOVERY -> AdvancedShuffleMode.SHUFFLE_ALL
        }

        private fun resolveSmartModeForAdvancedMode(mode: AdvancedShuffleMode): ShuffleMode = when (mode) {
            AdvancedShuffleMode.SHUFFLE_OFF -> ShuffleMode.OFF
            AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES -> ShuffleMode.SMART_MIX
            AdvancedShuffleMode.SHUFFLE_ALL,
            AdvancedShuffleMode.SHUFFLE_TRACKS,
            AdvancedShuffleMode.SHUFFLE_CATEGORIES -> ShuffleMode.ALL
        }

        private fun isSpecializedSmartMode(mode: ShuffleMode): Boolean =
            mode != ShuffleMode.OFF && mode != ShuffleMode.ALL && mode != ShuffleMode.SMART_MIX
    }

    fun getQueueRevision(): Long = queueRevisionCounter.get()
    fun getReshuffleSequence(): Long = reshuffleSeqCounter.get()
    fun bumpReshuffleSequence(): Long = reshuffleSeqCounter.incrementAndGet()
    fun getAutoplayShuffleSeed(): Long = autoplayShuffleNonce.get()
    fun rotateAutoplayShuffleSeed(): Long {
        val next = SmartShuffleAlgorithms.nextSecureSeed()
        autoplayShuffleNonce.set(next)
        return next
    }

    private fun bumpRevision() {
        queueRevisionCounter.incrementAndGet()
    }

    // Keeps the UI materialization marker in sync with the active playback source.
    // Must only be called while holding the ShuffleManager monitor.
    private fun refreshExplicitQueueMarker() {
        explicitQueueActive = playbackContext.sourceType != PlaybackSourceType.ALL_SONGS ||
            explicitQueue.isNotEmpty() ||
            isPlayingFromExplicitQueue
    }

    // -------------------------------------------------------------------------
    // Internal Indexing & Commit Helpers (always called under @Synchronized)
    // -------------------------------------------------------------------------

    private fun rebuildShuffledIndexMap() {
        shuffledIndexByEntryId.clear()
        for (i in shuffledEntries.indices) {
            shuffledIndexByEntryId[shuffledEntries[i].entryId] = i
        }
    }

    private fun commitShuffledOrder(
        newOrder: List<QueueEntry>,
        advMode: AdvancedShuffleMode,
        position: Int,
        bumpReshuffle: Boolean
    ) {
        shuffledEntries.clear()
        shuffledEntries.addAll(newOrder)
        rebuildShuffledIndexMap()
        if (bumpReshuffle) {
            bumpReshuffleSequence()
            rotateAutoplayShuffleSeed()
        }
        val safePos = if (shuffledEntries.isEmpty()) -1 else position.coerceIn(0, shuffledEntries.lastIndex)
        val orderIds = ArrayList<Long>(shuffledEntries.size)
        for (i in shuffledEntries.indices) {
            orderIds.add(shuffledEntries[i].track.id)
        }
        shuffleTraversal = ShuffleTraversal(
            isEnabled = true,
            mode = advMode,
            traversalOrder = orderIds,
            shufflePosition = safePos
        )
    }

    private fun clearShuffledState() {
        activeSmartShuffleMode = ShuffleMode.OFF
        shuffledEntries.clear()
        shuffledIndexByEntryId.clear()
        shuffleTraversal = ShuffleTraversal(isEnabled = false, mode = AdvancedShuffleMode.SHUFFLE_OFF)
    }

    private fun findShuffledIndex(entry: QueueEntry?): Int {
        if (entry == null || shuffledEntries.isEmpty()) return -1
        shuffledIndexByEntryId[entry.entryId]?.let { idx ->
            if (idx in shuffledEntries.indices && shuffledEntries[idx].entryId == entry.entryId) {
                return idx
            }
        }
        val curPos = shuffleTraversal.shufflePosition.coerceIn(0, shuffledEntries.lastIndex)
        if (isMatchingTrack(shuffledEntries[curPos].track, entry.track)) {
            return curPos
        }
        for (i in (curPos + 1) until shuffledEntries.size) {
            if (isMatchingTrack(shuffledEntries[i].track, entry.track)) return i
        }
        for (i in 0 until curPos) {
            if (isMatchingTrack(shuffledEntries[i].track, entry.track)) return i
        }
        return -1
    }

    private fun rebuildShuffledOrder(
        startEntry: QueueEntry?,
        advMode: AdvancedShuffleMode,
        smartMode: ShuffleMode
    ) {
        val entries = playbackContext.entries
        if (entries.isEmpty()) {
            commitShuffledOrder(emptyList(), advMode, -1, bumpReshuffle = false)
            return
        }
        val anchor = startEntry ?: playbackContext.currentEntry ?: entries.first()
        val recentSet = java.util.Collections.unmodifiableSet(recentlyPlayedWindow)
        val ordered = if (isSpecializedSmartMode(smartMode)) {
            SmartShuffleAlgorithms.buildSmartModeOrder(
                mode = smartMode,
                entries = entries,
                startEntry = anchor,
                recentTrackIds = recentSet,
                isMatchingEntry = { a, b -> isMatchingEntry(a, b) },
                categoryKeyProvider = { track -> getCategoryKey(track) }
            )
        } else {
            SmartShuffleAlgorithms.generateTraversalOrder(
                entries = entries,
                startEntry = anchor,
                mode = advMode,
                recentTrackIds = recentSet,
                isMatchingEntry = { a, b -> isMatchingEntry(a, b) },
                categoryKeyProvider = { track -> getCategoryKey(track) }
            )
        }
        commitShuffledOrder(ordered, advMode, position = 0, bumpReshuffle = true)
    }

    // -------------------------------------------------------------------------
    // Library Hydration & History
    // -------------------------------------------------------------------------

    @Synchronized
    fun setLibraryTracks(tracks: List<DownloadedTrack>) {
        // Room re-emits the same library on unrelated invalidations; a revision bump forces
        // a full upcoming recompute, so only bump when something actually changed.
        val libraryChanged = libraryTracks != tracks
        val markerBefore = explicitQueueActive
        libraryTracks.clear()
        libraryTracks.addAll(tracks)
        refreshExplicitQueueMarker()
        val markerChanged = markerBefore != explicitQueueActive
        if (tracks.isEmpty()) {
            if (libraryChanged || markerChanged) bumpRevision()
            return
        }

        // Case 1: Shuffle active on a truncated/1-track context (e.g., cold launch before Room loaded).
        if (shuffleTraversal.isEnabled && shuffledEntries.size <= 1 && tracks.size > 1) {
            val activeTrack = shuffledEntries.getOrNull(shuffleTraversal.shufflePosition)?.track
                ?: shuffledEntries.firstOrNull()?.track
                ?: playbackContext.currentEntry?.track
            val anchorEntry = ensureHydratedContextForShuffle(activeTrack, preferFullLibrary = true)
            if (anchorEntry != null) {
                val smartMode = activeSmartShuffleMode
                val advMode = if (isSpecializedSmartMode(smartMode)) {
                    resolveAdvancedModeForSmartMode(smartMode)
                } else {
                    shuffleTraversal.mode.takeIf { it != AdvancedShuffleMode.SHUFFLE_OFF }
                        ?: AdvancedShuffleMode.SHUFFLE_ALL
                }
                rebuildShuffledOrder(anchorEntry, advMode, smartMode)
            }
            bumpRevision()
            return
        }

        // Case 2: Unlimited ALL_SONGS context hydration (works for BOTH shuffled and unshuffled!).
        if (playbackContext.sourceType == PlaybackSourceType.ALL_SONGS && playbackContext.entries.isNotEmpty()) {
            val existingIds = HashSet<Long>(playbackContext.entries.size * 2)
            val existingPaths = HashSet<String>(playbackContext.entries.size * 2)
            for (e in playbackContext.entries) {
                if (e.track.id > 0L) existingIds.add(e.track.id)
                if (e.track.localFilePath.isNotBlank()) existingPaths.add(e.track.localFilePath)
            }
            val newEntries = ArrayList<QueueEntry>()
            for (t in tracks) {
                val knownById = t.id > 0L && t.id in existingIds
                val knownByPath = t.localFilePath.isNotBlank() && t.localFilePath in existingPaths
                if (!knownById && !knownByPath) {
                    newEntries.add(t.toQueueEntry())
                }
            }
            if (newEntries.isNotEmpty()) {
                playbackContext = playbackContext.copy(entries = playbackContext.entries + newEntries)
                if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
                    val splitIndex = (shuffleTraversal.shufflePosition + 1).coerceIn(0, shuffledEntries.size)
                    val playedAndCurrent = shuffledEntries.subList(0, splitIndex).toList()
                    val existingUpcoming = shuffledEntries.subList(splitIndex, shuffledEntries.size).toList()
                    val anchorArtist = playedAndCurrent.lastOrNull()?.track?.artist
                    val mergedUpcoming = SmartShuffleAlgorithms.interleaveNewEntriesIntoUpcoming(
                        existingUpcoming = existingUpcoming,
                        newEntries = newEntries,
                        anchorArtist = anchorArtist,
                        recentTrackIds = java.util.Collections.unmodifiableSet(recentlyPlayedWindow)
                    )
                    val combined = ArrayList<QueueEntry>(playedAndCurrent.size + mergedUpcoming.size).apply {
                        addAll(playedAndCurrent)
                        addAll(mergedUpcoming)
                    }
                    commitShuffledOrder(
                        newOrder = combined,
                        advMode = shuffleTraversal.mode,
                        position = shuffleTraversal.shufflePosition,
                        bumpReshuffle = false
                    )
                }
            }
            if (newEntries.isNotEmpty() || markerChanged) bumpRevision()
            return
        }
        if (libraryChanged || markerChanged) bumpRevision()
    }

    @Synchronized
    fun getLibraryTracks(): List<DownloadedTrack> = ArrayList(libraryTracks)

    @Synchronized
    fun getFullPlaybackHistory(): List<PlaybackHistory> = ArrayList(fullPlaybackHistory)

    @Synchronized
    fun getRecentlyPlayedTracks(): List<Long> = ArrayList(recentlyPlayedWindow)

    @Synchronized
    fun recordTrackPlayed(track: DownloadedTrack, positionFraction: Float = 1.0f) {
        if (playHistory.peekLast() != track.id) {
            playHistory.remove(track.id)
            playHistory.addLast(track.id)
            if (playHistory.size > maxHistorySize) {
                playHistory.removeFirst()
            }
        }

        fullPlaybackHistory.add(
            PlaybackHistory(
                trackId = track.id,
                timestamp = System.currentTimeMillis(),
                position = positionFraction,
                context = playbackContext.sourceType
            )
        )
        recentlyPlayedWindow.add(track.id)
        if (recentlyPlayedWindow.size > maxHistoryWindow) {
            val iterator = recentlyPlayedWindow.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun saveQueueState(): QueueState {
        return QueueState(
            explicitQueue = ArrayList(explicitQueue),
            playbackContext = playbackContext.copy(),
            shuffleTraversal = shuffleTraversal.copy(),
            playbackHistory = ArrayList(fullPlaybackHistory),
            recentlyPlayed = ArrayList(recentlyPlayedWindow)
        )
    }

    // -------------------------------------------------------------------------
    // Playback Context & Shuffle Mode Management
    // -------------------------------------------------------------------------

    @Synchronized
    fun setPlaybackContext(
        context: PlaybackContext,
        startIndex: Int = 0,
        shuffle: Boolean = false,
        shuffleMode: AdvancedShuffleMode = if (shuffle) AdvancedShuffleMode.SHUFFLE_ALL else AdvancedShuffleMode.SHUFFLE_OFF,
        forceReshuffle: Boolean = false
    ) {
        val safeIndex = if (context.entries.isNotEmpty()) startIndex.coerceIn(0, context.entries.size - 1) else 0
        val targetEntry = context.entries.getOrNull(safeIndex)

        val isSameContext = playbackContext.entries.size == context.entries.size &&
            playbackContext.entries.isNotEmpty() &&
            playbackContext.entries.indices.all { playbackContext.entries[it].entryId == context.entries[it].entryId }

        playbackContext = context.withPosition(safeIndex)

        if (!isSameContext) {
            isPlayingFromExplicitQueue = false
            savedContextPositionBeforeQueue = null
            savedShufflePositionBeforeQueue = null
            excludedAutoplayTrackKeys.clear()
        }

        if (shuffle && context.entries.isNotEmpty()) {
            val effectiveMode = if (shuffleMode == AdvancedShuffleMode.SHUFFLE_OFF) {
                AdvancedShuffleMode.SHUFFLE_ALL
            } else {
                shuffleMode
            }
            if (activeSmartShuffleMode == ShuffleMode.OFF) {
                activeSmartShuffleMode = resolveSmartModeForAdvancedMode(effectiveMode)
            }
            val existingTraversalIdx = if (!forceReshuffle && isSameContext && shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty() && targetEntry != null) {
                shuffledIndexByEntryId[targetEntry.entryId] ?: -1
            } else -1

            if (existingTraversalIdx >= 0) {
                if (shuffleTraversal.traversalOrder.size == shuffledEntries.size) {
                    shuffleTraversal = shuffleTraversal.copy(
                        isEnabled = true,
                        mode = effectiveMode,
                        shufflePosition = existingTraversalIdx
                    )
                } else {
                    commitShuffledOrder(
                        newOrder = ArrayList(shuffledEntries),
                        advMode = effectiveMode,
                        position = existingTraversalIdx,
                        bumpReshuffle = false
                    )
                }
            } else {
                val anchor = targetEntry ?: context.entries.first()
                rebuildShuffledOrder(anchor, effectiveMode, activeSmartShuffleMode)
            }
        } else if (shuffle) {
            val effectiveMode = if (shuffleMode == AdvancedShuffleMode.SHUFFLE_OFF) {
                AdvancedShuffleMode.SHUFFLE_ALL
            } else {
                shuffleMode
            }
            if (activeSmartShuffleMode == ShuffleMode.OFF) {
                activeSmartShuffleMode = resolveSmartModeForAdvancedMode(effectiveMode)
            }
            commitShuffledOrder(emptyList(), effectiveMode, position = -1, bumpReshuffle = false)
        } else {
            clearShuffledState()
        }
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    @Synchronized
    fun setLibraryContext(tracks: List<DownloadedTrack>, startIndex: Int = 0, shuffle: Boolean = false) {
        reconcileLibraryContext(tracks, startIndex, shuffle)
    }

    @Synchronized
    fun reconcileLibraryContext(tracks: List<DownloadedTrack>, startIndex: Int = 0, shuffle: Boolean = false) {
        val reconciled = playbackContext.reconcileExistingPlaybackContext(tracks)
        val safeIndex = startIndex.coerceIn(0, (reconciled.entries.size - 1).coerceAtLeast(0))
        setPlaybackContext(
            context = reconciled.copy(sourceType = PlaybackSourceType.ALL_SONGS, contextPosition = safeIndex),
            startIndex = safeIndex,
            shuffle = shuffle
        )
    }

    fun getPlaybackContext(): PlaybackContext = playbackContext
    fun getLibraryContext(): List<DownloadedTrack> = playbackContext.tracks
    fun getShuffleTraversal(): ShuffleTraversal = shuffleTraversal
    fun getSmartShuffleMode(): ShuffleMode = activeSmartShuffleMode

    @Synchronized
    fun getShuffledEntries(): List<QueueEntry> = ArrayList(shuffledEntries)

    @Synchronized
    fun getShuffledList(): List<DownloadedTrack> = shuffledEntries.map { it.track }

    @Synchronized
    fun restoreShuffledState(restoredEntries: List<QueueEntry>, index: Int) {
        if (restoredEntries.isNotEmpty()) {
            if (activeSmartShuffleMode == ShuffleMode.OFF) {
                activeSmartShuffleMode = ShuffleMode.ALL
            }
            commitShuffledOrder(
                newOrder = restoredEntries,
                advMode = AdvancedShuffleMode.SHUFFLE_ALL,
                position = index.coerceIn(0, restoredEntries.lastIndex),
                bumpReshuffle = false
            )
            bumpRevision()
        }
    }

    @Synchronized
    fun restoreShuffledTracksState(restoredTracks: List<DownloadedTrack>, index: Int) {
        restoreShuffledState(restoredTracks.map { it.toQueueEntry() }, index)
    }

    /**
     * Rebuilds the exact shuffled [QueueEntry] list from persisted [trackIds] mapped back onto
     * the active [playbackContext], appending any unmatched context entries so zero tracks are lost.
     */
    @Synchronized
    fun restoreShuffledFromTrackIds(
        trackIds: List<Long>,
        position: Int,
        advMode: AdvancedShuffleMode,
        smartMode: ShuffleMode
    ): Boolean {
        val contextEntries = playbackContext.entries
        if (trackIds.isEmpty() || contextEntries.isEmpty()) return false

        val byIdQueues = HashMap<Long, ArrayDeque<QueueEntry>>(contextEntries.size * 2)
        for (entry in contextEntries) {
            byIdQueues.getOrPut(entry.track.id) { ArrayDeque() }.addLast(entry)
        }
        val restored = ArrayList<QueueEntry>(contextEntries.size)
        val usedEntryIds = HashSet<String>(contextEntries.size * 2)
        for (id in trackIds) {
            val q = byIdQueues[id]
            val match = if (q != null && q.isNotEmpty()) q.removeFirst() else null
            if (match != null && usedEntryIds.add(match.entryId)) {
                restored.add(match)
            }
        }
        for (entry in contextEntries) {
            if (usedEntryIds.add(entry.entryId)) {
                restored.add(entry)
            }
        }
        if (restored.isEmpty()) return false

        val effectiveAdv = if (advMode == AdvancedShuffleMode.SHUFFLE_OFF) AdvancedShuffleMode.SHUFFLE_ALL else advMode
        activeSmartShuffleMode = if (smartMode == ShuffleMode.OFF) resolveSmartModeForAdvancedMode(effectiveAdv) else smartMode
        val safePos = if (position in restored.indices) position else {
            val curId = playbackContext.currentEntry?.entryId
            if (curId != null) restored.indexOfFirst { it.entryId == curId }.coerceAtLeast(0) else 0
        }
        commitShuffledOrder(restored, effectiveAdv, position = safePos, bumpReshuffle = false)
        bumpRevision()
        return true
    }

    @Synchronized
    fun getExplicitQueueEntries(): List<QueueEntry> = ArrayList(explicitQueue)

    @Synchronized
    fun getExplicitQueue(): List<DownloadedTrack> = explicitQueue.map { it.track }

    fun isShuffleEnabled(): Boolean = shuffleTraversal.isEnabled
    fun isPlayingFromExplicitQueue(): Boolean = isPlayingFromExplicitQueue

    @Synchronized
    fun isExplicitQueue(): Boolean = explicitQueueActive

    fun getQueueReturnMode(): QueueReturnMode = queueReturnMode

    @Synchronized
    fun setQueueReturnMode(mode: QueueReturnMode) {
        queueReturnMode = mode
    }

    @Synchronized
    fun getUpcomingQueueEntries(
        maxCount: Int = Int.MAX_VALUE,
        includeWrapAround: Boolean = false
    ): List<QueueEntry> {
        if (maxCount <= 0) return emptyList()
        // STOP_PLAYBACK: once the explicit queue drains, nothing is up next — don't surface
        // context tracks the way peekNextEntry/advanceToNextEntry already avoid.
        if (isPlayingFromExplicitQueue && queueReturnMode == QueueReturnMode.STOP_PLAYBACK && explicitQueue.isEmpty()) {
            return emptyList()
        }
        val sourceList: List<QueueEntry>
        val pos: Int
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            sourceList = shuffledEntries
            pos = shuffleTraversal.shufflePosition
        } else {
            sourceList = playbackContext.entries
            pos = playbackContext.contextPosition
        }
        val total = sourceList.size
        if (total == 0) return emptyList()

        val startIdx = if (pos >= 0) pos + 1 else 0
        val cap = minOf(maxCount, total)
        val result = ArrayList<QueueEntry>(cap)
        if (startIdx < total) {
            val countAfter = minOf(total - startIdx, maxCount)
            val endExclusive = startIdx + countAfter
            for (i in startIdx until endExclusive) {
                result.add(sourceList[i])
            }
        }
        if (includeWrapAround && pos > 0 && result.size < maxCount) {
            val wrapLimit = minOf(pos, total, maxCount - result.size)
            for (i in 0 until wrapLimit) {
                result.add(sourceList[i])
            }
        }
        return result
    }

    @Synchronized
    fun getUpcomingTracks(maxCount: Int = Int.MAX_VALUE): List<DownloadedTrack> {
        return getUpcomingQueueEntries(maxCount).map { it.track }
    }

    private fun resolveCurrentEntry(currentTrack: DownloadedTrack?): QueueEntry? {
        return playbackContext.currentEntry?.takeIf { currentTrack == null || isMatchingTrack(it.track, currentTrack) }
            ?: (if (currentTrack != null) {
                playbackContext.entries.find { isMatchingTrack(it.track, currentTrack) } ?: currentTrack.toQueueEntry()
            } else null)
            ?: playbackContext.currentEntry
    }

    /**
     * Ensures that enabling shuffle or smart shuffle has all library songs available when the
     * current playback context is empty/single-track or when full-library shuffle is requested.
     * Preserves the active [QueueEntry] identity for the currently playing track.
     */
    private fun ensureHydratedContextForShuffle(
        currentTrack: DownloadedTrack?,
        preferFullLibrary: Boolean = false
    ): QueueEntry? {
        val currentEntry = resolveCurrentEntry(currentTrack)
        val shouldHydrateFromLibrary = libraryTracks.isNotEmpty() && (
            playbackContext.entries.size <= 1 ||
                (preferFullLibrary && libraryTracks.size > playbackContext.entries.size)
            )

        if (shouldHydrateFromLibrary) {
            val hydrated = ArrayList<QueueEntry>(libraryTracks.size + 1)
            var matchedStart: QueueEntry? = null
            for (t in libraryTracks) {
                if (currentEntry != null && matchedStart == null && isMatchingTrack(t, currentEntry.track)) {
                    val reused = currentEntry.copy(track = t)
                    hydrated.add(reused)
                    matchedStart = reused
                } else {
                    hydrated.add(t.toQueueEntry())
                }
            }
            val startEntry = when {
                matchedStart != null -> matchedStart
                currentEntry != null -> {
                    hydrated.add(0, currentEntry)
                    currentEntry
                }
                else -> hydrated.firstOrNull()
            }
            val startIdx = if (startEntry != null) {
                hydrated.indexOfFirst { it.entryId == startEntry.entryId }.coerceAtLeast(0)
            } else 0
            playbackContext = playbackContext.copy(
                sourceType = if (playbackContext.entries.size <= 1 || preferFullLibrary) {
                    PlaybackSourceType.ALL_SONGS
                } else {
                    playbackContext.sourceType
                },
                entries = hydrated,
                contextPosition = startIdx
            )
            return startEntry
        }

        if (currentEntry != null && playbackContext.indexOfEntryId(currentEntry.entryId) < 0) {
            val matchIdx = playbackContext.indexOfTrack(currentEntry.track)
            if (matchIdx >= 0) {
                playbackContext = playbackContext.withPosition(matchIdx)
                return playbackContext.entries[matchIdx]
            } else {
                val updated = ArrayList<QueueEntry>(playbackContext.entries.size + 1).apply {
                    add(currentEntry)
                    for (e in playbackContext.entries) {
                        if (e.entryId != currentEntry.entryId) add(e)
                    }
                }
                playbackContext = playbackContext.copy(entries = updated, contextPosition = 0)
                return currentEntry
            }
        }
        return currentEntry ?: playbackContext.entries.firstOrNull()
    }

    @Synchronized
    fun setShuffleEnabled(enabled: Boolean, currentTrack: DownloadedTrack? = null) {
        if (enabled) {
            if (activeSmartShuffleMode == ShuffleMode.OFF) {
                activeSmartShuffleMode = ShuffleMode.ALL
            }
            val startEntry = ensureHydratedContextForShuffle(currentTrack, preferFullLibrary = true)
            val advMode = resolveAdvancedModeForSmartMode(activeSmartShuffleMode)
                .takeIf { it != AdvancedShuffleMode.SHUFFLE_OFF }
                ?: AdvancedShuffleMode.SHUFFLE_ALL
            if (startEntry != null) {
                rebuildShuffledOrder(startEntry, advMode, activeSmartShuffleMode)
            } else {
                commitShuffledOrder(emptyList(), advMode, position = -1, bumpReshuffle = false)
            }
        } else {
            // Adopt the shuffled order into the context first: queue edits made while
            // shuffled (clear/reorder/replace upcoming) only mutated shuffledEntries, and
            // resuming from the untouched context list would resurrect/lose them.
            if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
                val pos = shuffleTraversal.shufflePosition.coerceIn(0, shuffledEntries.lastIndex)
                playbackContext = playbackContext.copy(
                    entries = ArrayList(shuffledEntries),
                    contextPosition = pos
                )
            }
            val currentEntry = resolveCurrentEntry(currentTrack)
            if (currentEntry != null) {
                val idx = playbackContext.indexOfEntryId(currentEntry.entryId)
                    .takeIf { it >= 0 }
                    ?: playbackContext.indexOfTrack(currentEntry.track)
                if (idx >= 0) {
                    playbackContext = playbackContext.withPosition(idx)
                } else {
                    com.anuj.obsidian.ObsidianCrashLogger.log("ShuffleManager: handled idx == -1 for ${currentEntry.track.title}")
                    playbackContext = playbackContext.copy(
                        entries = listOf(currentEntry) + playbackContext.entries,
                        contextPosition = 0
                    )
                }
            }
            clearShuffledState()
        }
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    @Synchronized
    fun setAdvancedShuffleMode(mode: AdvancedShuffleMode, currentTrack: DownloadedTrack? = null) {
        if (mode == AdvancedShuffleMode.SHUFFLE_OFF) {
            setShuffleEnabled(false, currentTrack)
            return
        }
        activeSmartShuffleMode = resolveSmartModeForAdvancedMode(mode)
        val startEntry = ensureHydratedContextForShuffle(
            currentTrack = currentTrack,
            preferFullLibrary = (mode == AdvancedShuffleMode.SHUFFLE_ALL)
        )
        if (startEntry != null) {
            rebuildShuffledOrder(startEntry, mode, activeSmartShuffleMode)
        } else {
            commitShuffledOrder(emptyList(), mode, position = -1, bumpReshuffle = false)
        }
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    @Synchronized
    fun setShuffleMode(mode: ShuffleMode, currentTrack: DownloadedTrack? = null) {
        activeSmartShuffleMode = mode
        if (mode == ShuffleMode.OFF) {
            setShuffleEnabled(false, currentTrack)
            if (com.anuj.obsidian.BuildConfig.DEBUG) runCatching { Log.d(TAG, "Shuffle mode set to: $mode") }
            return
        }
        val advMode = resolveAdvancedModeForSmartMode(mode)
        val preferFullLibrary = mode == ShuffleMode.ALL || mode == ShuffleMode.SMART_SHUFFLE
        val startEntry = ensureHydratedContextForShuffle(currentTrack, preferFullLibrary = preferFullLibrary)
        if (playbackContext.entries.isNotEmpty() && startEntry != null) {
            rebuildShuffledOrder(startEntry, advMode, mode)
        } else {
            commitShuffledOrder(emptyList(), advMode, position = -1, bumpReshuffle = false)
        }
        refreshExplicitQueueMarker()
        bumpRevision()
        if (com.anuj.obsidian.BuildConfig.DEBUG) runCatching { Log.d(TAG, "Shuffle mode set to: $mode") }
    }

    @Synchronized
    fun reshuffle(currentTrack: DownloadedTrack? = null) {
        excludedAutoplayTrackKeys.clear()
        val smartMode = if (activeSmartShuffleMode == ShuffleMode.OFF) ShuffleMode.ALL else activeSmartShuffleMode
        activeSmartShuffleMode = smartMode
        val advMode = if (isSpecializedSmartMode(smartMode)) {
            resolveAdvancedModeForSmartMode(smartMode)
        } else {
            shuffleTraversal.mode.takeIf { shuffleTraversal.isEnabled && it != AdvancedShuffleMode.SHUFFLE_OFF }
                ?: resolveAdvancedModeForSmartMode(smartMode)
        }
        val startEntry = ensureHydratedContextForShuffle(
            currentTrack = currentTrack,
            preferFullLibrary = (advMode == AdvancedShuffleMode.SHUFFLE_ALL)
        )
        if (startEntry != null) {
            rebuildShuffledOrder(startEntry, advMode, smartMode)
            refreshExplicitQueueMarker()
            bumpRevision()
        }
    }

    // -------------------------------------------------------------------------
    // Explicit Queue & Upcoming Queue Mutations
    // -------------------------------------------------------------------------

    @Synchronized
    fun addToExplicitQueue(tracks: List<DownloadedTrack>): List<QueueEntry> {
        val newEntries = tracks.map { it.toQueueEntry().copy(isManuallyQueued = true) }
        explicitQueue.addAll(newEntries)
        refreshExplicitQueueMarker()
        bumpRevision()
        return newEntries
    }

    @Synchronized
    fun addToExplicitQueueEntries(entries: List<QueueEntry>) {
        explicitQueue.addAll(entries)
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    @Synchronized
    fun addToExplicitQueueNext(tracks: List<DownloadedTrack>): List<QueueEntry> {
        val newEntries = tracks.map { it.toQueueEntry().copy(isPlayNext = true) }
        explicitQueue.addAll(0, newEntries)
        refreshExplicitQueueMarker()
        bumpRevision()
        return newEntries
    }

    @Synchronized
    fun moveQueueItem(from: Int, to: Int) {
        if (from in explicitQueue.indices && to in explicitQueue.indices &&
            explicitQueue[from].isPlayNext == explicitQueue[to].isPlayNext
        ) {
            val item = explicitQueue.removeAt(from)
            explicitQueue.add(to, item)
            bumpRevision()
        }
    }

    @Synchronized
    fun reorderUpcomingTrack(fromIndex: Int, toIndex: Int) {
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val startIdx = (shuffleTraversal.shufflePosition + 1).coerceAtLeast(0)
            val actualFrom = startIdx + fromIndex
            val actualTo = startIdx + toIndex
            if (actualFrom in shuffledEntries.indices && actualTo in shuffledEntries.indices && actualFrom != actualTo) {
                val item = shuffledEntries.removeAt(actualFrom)
                shuffledEntries.add(actualTo, item)
                val minIdx = minOf(actualFrom, actualTo)
                val maxIdx = maxOf(actualFrom, actualTo)
                for (i in minIdx..maxIdx) {
                    shuffledIndexByEntryId[shuffledEntries[i].entryId] = i
                }
                val updatedOrderIds = if (shuffleTraversal.traversalOrder.size == shuffledEntries.size) {
                    ArrayList(shuffleTraversal.traversalOrder).apply {
                        val movedId = removeAt(actualFrom)
                        add(actualTo, movedId)
                    }
                } else {
                    ArrayList<Long>(shuffledEntries.size).apply {
                        for (i in shuffledEntries.indices) add(shuffledEntries[i].track.id)
                    }
                }
                shuffleTraversal = shuffleTraversal.copy(
                    isEnabled = true,
                    traversalOrder = updatedOrderIds
                )
                bumpRevision()
            }
            return
        }
        if (playbackContext.entries.isNotEmpty()) {
            val startIdx = (playbackContext.contextPosition + 1).coerceAtLeast(0)
            val actualFrom = startIdx + fromIndex
            val actualTo = startIdx + toIndex
            if (actualFrom in playbackContext.entries.indices && actualTo in playbackContext.entries.indices) {
                val mutableEntries = playbackContext.entries.toMutableList()
                val item = mutableEntries.removeAt(actualFrom)
                mutableEntries.add(actualTo, item)
                playbackContext = playbackContext.copy(entries = mutableEntries)
                bumpRevision()
            }
        }
    }

    @Synchronized
    fun replaceExplicitQueueEntries(newEntries: List<QueueEntry>) {
        explicitQueue.clear()
        explicitQueue.addAll(newEntries)
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    @Synchronized
    fun replaceUpcomingEntries(
        newUpcoming: List<QueueEntry>,
        currentTrack: DownloadedTrack? = null
    ) {
        val upcomingEntryIds = HashSet<String>((newUpcoming.size * 2).coerceAtLeast(8))
        val upcomingTrackKeys = HashSet<String>((newUpcoming.size * 2).coerceAtLeast(8))
        for (i in newUpcoming.indices) {
            val entry = newUpcoming[i]
            upcomingEntryIds.add(entry.entryId)
            upcomingTrackKeys.add(autoplayExclusionKey(entry.track))
        }

        fun buildDeduplicatedOrder(
            existing: List<QueueEntry>,
            currentPos: Int
        ): Pair<List<QueueEntry>, Int> {
            val hasAnchor = currentPos in existing.indices
            val anchor = if (hasAnchor) existing[currentPos] else currentTrack?.toQueueEntry()
            val playedEnd = if (hasAnchor) currentPos else 0
            val dedupedPlayed = ArrayList<QueueEntry>(playedEnd)
            for (i in 0 until playedEnd) {
                val entry = existing[i]
                if (entry.entryId !in upcomingEntryIds &&
                    autoplayExclusionKey(entry.track) !in upcomingTrackKeys
                ) {
                    dedupedPlayed.add(entry)
                }
            }
            val combined = ArrayList<QueueEntry>(dedupedPlayed.size + (if (anchor != null) 1 else 0) + newUpcoming.size).apply {
                addAll(dedupedPlayed)
                if (anchor != null) add(anchor)
                addAll(newUpcoming)
            }
            val newPos = if (anchor != null) dedupedPlayed.size else -1
            return combined to newPos
        }

        if (shuffleTraversal.isEnabled) {
            val (combined, newPos) = buildDeduplicatedOrder(
                existing = shuffledEntries,
                currentPos = shuffleTraversal.shufflePosition
            )
            if (combined.isEmpty() && shuffledEntries.isEmpty()) return
            commitShuffledOrder(
                newOrder = combined,
                advMode = shuffleTraversal.mode,
                position = newPos,
                bumpReshuffle = false
            )
            bumpRevision()
            return
        }

        val (combined, newPos) = buildDeduplicatedOrder(
            existing = playbackContext.entries,
            currentPos = playbackContext.contextPosition
        )
        if (combined.isEmpty() && playbackContext.entries.isEmpty()) return
        playbackContext = playbackContext.copy(
            entries = combined,
            contextPosition = newPos
        )
        bumpRevision()
    }

    @Synchronized
    fun updateTrackMetadataInState(updated: DownloadedTrack, bumpRevision: Boolean = true) {
        fun match(t: DownloadedTrack): Boolean {
            if (updated.id > 0L && t.id == updated.id) return true
            if (updated.localFilePath.isNotBlank() && t.localFilePath == updated.localFilePath) return true
            return t.title.equals(updated.title, ignoreCase = true) && t.artist.equals(updated.artist, ignoreCase = true)
        }
        for (i in explicitQueue.indices) {
            if (match(explicitQueue[i].track)) {
                explicitQueue[i] = explicitQueue[i].copy(track = updated)
            }
        }
        for (i in shuffledEntries.indices) {
            if (match(shuffledEntries[i].track)) {
                shuffledEntries[i] = shuffledEntries[i].copy(track = updated)
            }
        }
        if (playbackContext.entries.any { match(it.track) }) {
            val newEntries = playbackContext.entries.map { entry ->
                if (match(entry.track)) entry.copy(track = updated) else entry
            }
            playbackContext = playbackContext.copy(entries = newEntries)
        }
        for (i in libraryTracks.indices) {
            if (match(libraryTracks[i])) {
                libraryTracks[i] = updated
            }
        }
        if (bumpRevision) queueRevisionCounter.incrementAndGet()
    }

    @Synchronized
    fun updateTracksFavoriteInState(updates: List<DownloadedTrack>, bumpRevision: Boolean = false) {
        if (updates.isEmpty()) return
        var changed = false
        fun favoriteFor(track: DownloadedTrack): Boolean? {
            for (updated in updates) {
                if (favoriteTrackMatches(track, updated)) return updated.isFavorite
            }
            return null
        }
        fun patchEntry(entry: QueueEntry): QueueEntry {
            val nextFavorite = favoriteFor(entry.track) ?: return entry
            if (entry.track.isFavorite == nextFavorite) return entry
            return entry.copy(track = entry.track.copy(isFavorite = nextFavorite))
        }
        for (i in explicitQueue.indices) {
            val patched = patchEntry(explicitQueue[i])
            if (patched !== explicitQueue[i]) {
                explicitQueue[i] = patched
                changed = true
            }
        }
        for (i in shuffledEntries.indices) {
            val patched = patchEntry(shuffledEntries[i])
            if (patched !== shuffledEntries[i]) {
                shuffledEntries[i] = patched
                changed = true
            }
        }
        if (playbackContext.entries.isNotEmpty()) {
            var entriesChanged = false
            val newEntries = playbackContext.entries.map { entry ->
                val patched = patchEntry(entry)
                if (patched !== entry) entriesChanged = true
                patched
            }
            if (entriesChanged) {
                playbackContext = playbackContext.copy(entries = newEntries)
                changed = true
            }
        }
        for (i in libraryTracks.indices) {
            val nextFavorite = favoriteFor(libraryTracks[i]) ?: continue
            if (libraryTracks[i].isFavorite != nextFavorite) {
                libraryTracks[i] = libraryTracks[i].copy(isFavorite = nextFavorite)
                changed = true
            }
        }
        if (changed && bumpRevision) queueRevisionCounter.incrementAndGet()
    }

    @Synchronized
    fun clearUpcomingTracks() {
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val curPos = shuffleTraversal.shufflePosition.coerceAtLeast(0)
            val keptCount = (curPos + 1).coerceAtMost(shuffledEntries.size)
            val kept = shuffledEntries.subList(0, keptCount).toList()
            commitShuffledOrder(
                newOrder = kept,
                advMode = shuffleTraversal.mode,
                position = curPos.coerceAtMost((kept.size - 1).coerceAtLeast(0)),
                bumpReshuffle = false
            )
            bumpRevision()
            return
        }
        if (playbackContext.entries.isNotEmpty()) {
            val curPos = playbackContext.contextPosition.coerceAtLeast(0)
            val kept = playbackContext.entries.take(curPos + 1)
            playbackContext = playbackContext.copy(entries = kept)
            bumpRevision()
        }
    }

    @Synchronized
    fun clearAllQueueAndUpcoming() {
        explicitQueue.clear()
        // Reset shuffle traversal before truncating so the playback context itself is
        // cleared, not just the shuffled order, and no stale shuffle position survives.
        clearShuffledState()
        clearUpcomingTracks()
        isPlayingFromExplicitQueue = false
        savedContextPositionBeforeQueue = null
        savedShufflePositionBeforeQueue = null
        lastPlayedQueueEntry = null
        playedEntryBackStack.clear()
        excludedAutoplayTrackKeys.clear()
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    /**
     * Full playback reset for "remove queue completely".
     * Clears active queue, playback context, shuffle traversal/order, back stack,
     * exclusions, and queue-return markers. Preserves library tracks and user
     * playback history (playHistory/fullPlaybackHistory/recentlyPlayedWindow).
     */
    @Synchronized
    fun clearAllForFullPlaybackReset() {
        explicitQueue.clear()
        playbackContext = PlaybackContext()
        shuffledEntries.clear()
        shuffledIndexByEntryId.clear()
        shuffleTraversal = ShuffleTraversal(isEnabled = false, mode = AdvancedShuffleMode.SHUFFLE_OFF)
        isPlayingFromExplicitQueue = false
        savedContextPositionBeforeQueue = null
        savedShufflePositionBeforeQueue = null
        lastPlayedQueueEntry = null
        queueReturnMode = QueueReturnMode.RETURN_TO_PREVIOUS
        playedEntryBackStack.clear()
        excludedAutoplayTrackKeys.clear()
        refreshExplicitQueueMarker()
        // Preserve: activeSmartShuffleMode, libraryTracks, playHistory,
        // fullPlaybackHistory, recentlyPlayedWindow.
        bumpRevision()
    }

    @Synchronized
    fun isTrackExcludedFromAutoplay(track: DownloadedTrack): Boolean {
        return autoplayExclusionKey(track) in excludedAutoplayTrackKeys
    }

    @Synchronized
    fun clearExcludedAutoplayTracks() {
        excludedAutoplayTrackKeys.clear()
    }

    private fun autoplayExclusionKey(track: DownloadedTrack): String {
        return when {
            track.id > 0L -> "id_${track.id}"
            track.localFilePath.isNotBlank() -> "path_${track.localFilePath.trim()}"
            else -> "meta_${track.title.trim().lowercase()}::${track.artist.trim().lowercase()}"
        }
    }

    /**
     * Batch-removes entries identified by [entryIds] from both explicit queue and active
     * upcoming entries (shuffle traversal / playback context strictly after the playing index).
     * Any selected IDs backed only by dynamic library autoplay candidates are also excluded via
     * [fallbackTrackByEntryId] so they disappear cleanly until Undo, Reshuffle, or a new context.
     */
    @Synchronized
    fun removeQueueEntriesByIds(
        entryIds: Set<String>,
        fallbackTrackByEntryId: Map<String, DownloadedTrack> = emptyMap()
    ): Int {
        if (entryIds.isEmpty()) return 0
        val uniquelyRemovedIds = HashSet<String>(entryIds.size)

        val explicitIt = explicitQueue.iterator()
        while (explicitIt.hasNext()) {
            val entry = explicitIt.next()
            if (entry.entryId in entryIds) {
                explicitIt.remove()
                uniquelyRemovedIds.add(entry.entryId)
            }
        }

        val shfStart = (shuffleTraversal.shufflePosition + 1).coerceIn(0, shuffledEntries.size)
        if (shuffledEntries.isNotEmpty() && shfStart < shuffledEntries.size) {
            var removedFromShuffle = 0
            val keptShuffled = ArrayList<QueueEntry>(shuffledEntries.size)
            for (i in shuffledEntries.indices) {
                val entry = shuffledEntries[i]
                if (i >= shfStart && entry.entryId in entryIds) {
                    uniquelyRemovedIds.add(entry.entryId)
                    removedFromShuffle++
                } else {
                    keptShuffled.add(entry)
                }
            }
            if (removedFromShuffle > 0) {
                if (shuffleTraversal.isEnabled) {
                    commitShuffledOrder(
                        newOrder = keptShuffled,
                        advMode = shuffleTraversal.mode,
                        position = shuffleTraversal.shufflePosition,
                        bumpReshuffle = false
                    )
                } else {
                    shuffledEntries.clear()
                    shuffledEntries.addAll(keptShuffled)
                    rebuildShuffledIndexMap()
                }
            }
        }

        val ctxStart = (playbackContext.contextPosition + 1).coerceIn(0, playbackContext.entries.size)
        if (playbackContext.entries.isNotEmpty() && ctxStart < playbackContext.entries.size) {
            var removedFromCtx = 0
            val keptCtx = ArrayList<QueueEntry>(playbackContext.entries.size)
            for (i in playbackContext.entries.indices) {
                val entry = playbackContext.entries[i]
                if (i >= ctxStart && entry.entryId in entryIds) {
                    uniquelyRemovedIds.add(entry.entryId)
                    removedFromCtx++
                } else {
                    keptCtx.add(entry)
                }
            }
            if (removedFromCtx > 0) {
                playbackContext = playbackContext.copy(entries = keptCtx)
            }
        }

        for (id in entryIds) {
            if (id !in uniquelyRemovedIds) {
                val fallbackTrack = fallbackTrackByEntryId[id]
                if (fallbackTrack != null) {
                    excludedAutoplayTrackKeys.add(autoplayExclusionKey(fallbackTrack))
                    uniquelyRemovedIds.add(id)
                }
            }
        }

        if (uniquelyRemovedIds.isNotEmpty()) {
            refreshExplicitQueueMarker()
            bumpRevision()
        }
        return uniquelyRemovedIds.size
    }

    @Synchronized
    fun clearQueueAfterEntry(entry: QueueEntry): List<DownloadedTrack> {
        val idx = explicitQueue.indexOfFirst { it.entryId == entry.entryId }
        return if (idx >= 0) {
            clearQueueAfterIndex(idx)
        } else {
            clearUpcomingTracks()
            emptyList()
        }
    }

    @Synchronized
    fun removeFromQueue(index: Int): DownloadedTrack? {
        return if (index in explicitQueue.indices) {
            val removed = explicitQueue.removeAt(index).track
            refreshExplicitQueueMarker()
            bumpRevision()
            removed
        } else null
    }

    @Synchronized
    fun peekQueueIndex(index: Int): QueueEntry? {
        return if (index in explicitQueue.indices) explicitQueue[index] else null
    }

    @Synchronized
    fun consumeExplicitQueueEntry(entryId: String): Boolean {
        val idx = explicitQueue.indexOfFirst { it.entryId == entryId }
        if (idx >= 0) {
            if (!isPlayingFromExplicitQueue) {
                savedContextPositionBeforeQueue = playbackContext.contextPosition
                savedShufflePositionBeforeQueue = shuffleTraversal.shufflePosition
            }
            isPlayingFromExplicitQueue = true
            val entry = explicitQueue.removeAt(idx)
            lastPlayedQueueEntry = entry
            refreshExplicitQueueMarker()
            bumpRevision()
            return true
        }
        return false
    }

    @Synchronized
    fun findQueueEntryByEntryId(entryId: String): QueueEntry? {
        explicitQueue.firstOrNull { it.entryId == entryId }?.let { return it }
        shuffledIndexByEntryId[entryId]?.let { idx ->
            shuffledEntries.getOrNull(idx)?.takeIf { it.entryId == entryId }?.let { return it }
        }
        val ctxIdx = playbackContext.indexOfEntryId(entryId)
        if (ctxIdx >= 0) return playbackContext.entries[ctxIdx]
        return null
    }

    @Synchronized
    fun playQueueIndex(index: Int): QueueEntry? {
        if (index in explicitQueue.indices) {
            if (!isPlayingFromExplicitQueue) {
                savedContextPositionBeforeQueue = playbackContext.contextPosition
                savedShufflePositionBeforeQueue = shuffleTraversal.shufflePosition
            }
            isPlayingFromExplicitQueue = true
            val entry = explicitQueue.removeAt(index)
            lastPlayedQueueEntry = entry
            refreshExplicitQueueMarker()
            bumpRevision()
            return entry
        }
        return null
    }

    @Synchronized
    fun findUpcomingEntryForTrack(track: DownloadedTrack): QueueEntry? {
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val startIdx = (shuffleTraversal.shufflePosition + 1).coerceIn(0, shuffledEntries.size)
            for (i in startIdx until shuffledEntries.size) {
                if (isMatchingTrack(shuffledEntries[i].track, track)) return shuffledEntries[i]
            }
            for (i in 0 until startIdx) {
                if (isMatchingTrack(shuffledEntries[i].track, track)) return shuffledEntries[i]
            }
        }
        val entries = playbackContext.entries
        if (entries.isNotEmpty()) {
            val startIdx = (playbackContext.contextPosition + 1).coerceIn(0, entries.size)
            for (i in startIdx until entries.size) {
                if (isMatchingTrack(entries[i].track, track)) return entries[i]
            }
            for (i in 0 until startIdx) {
                if (isMatchingTrack(entries[i].track, track)) return entries[i]
            }
        }
        return null
    }

    @Synchronized
    fun clearQueue() {
        explicitQueue.clear()
        isPlayingFromExplicitQueue = false
        savedContextPositionBeforeQueue = null
        savedShufflePositionBeforeQueue = null
        lastPlayedQueueEntry = null
        refreshExplicitQueueMarker()
        bumpRevision()
    }

    // -------------------------------------------------------------------------
    // Traversal: Peek, Advance, Retreat, Commit
    // -------------------------------------------------------------------------

    private fun isMatchingTrack(a: DownloadedTrack?, b: DownloadedTrack?): Boolean {
        if (a == null || b == null) return false
        if (a.id > 0L && b.id > 0L) return a.id == b.id
        if (a.localFilePath.isNotBlank() && b.localFilePath.isNotBlank()) return a.localFilePath == b.localFilePath
        return a.title.equals(b.title, ignoreCase = true) &&
            a.artist.equals(b.artist, ignoreCase = true) &&
            a.album.equals(b.album, ignoreCase = true)
    }

    private fun isMatchingEntry(entry: QueueEntry, currentEntry: QueueEntry?): Boolean {
        if (currentEntry == null) return false
        if (entry.entryId == currentEntry.entryId) return true
        return isMatchingTrack(entry.track, currentEntry.track)
    }

    private fun resolveContextIndex(currentEntry: QueueEntry?): Int {
        val curEntryId = currentEntry?.entryId ?: playbackContext.currentEntry?.entryId
        return (if (curEntryId != null) playbackContext.indexOfEntryId(curEntryId) else -1).takeIf { it >= 0 }
            ?: (if (currentEntry != null) playbackContext.indexOfTrack(currentEntry.track) else -1).takeIf { it >= 0 }
            ?: playbackContext.contextPosition
    }

    @Synchronized
    fun peekNextEntry(repeatMode: Int, currentEntry: QueueEntry?): QueueEntry? {
        if (explicitQueue.isNotEmpty()) {
            return explicitQueue.firstOrNull()
        }
        if (isPlayingFromExplicitQueue && queueReturnMode == QueueReturnMode.STOP_PLAYBACK) {
            return null
        }
        if (repeatMode == Player.REPEAT_MODE_ONE && currentEntry != null) {
            return currentEntry
        }

        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val maxIdx = shuffledEntries.lastIndex
            val curIdx = if (isPlayingFromExplicitQueue) {
                (savedShufflePositionBeforeQueue ?: shuffleTraversal.shufflePosition).coerceIn(0, maxIdx)
            } else {
                findShuffledIndex(currentEntry).takeIf { it >= 0 }
                    ?: shuffleTraversal.shufflePosition.coerceIn(0, maxIdx)
            }
            val nextIdx = curIdx + 1
            if (nextIdx in shuffledEntries.indices) {
                return shuffledEntries[nextIdx]
            }
            if (repeatMode == Player.REPEAT_MODE_ALL) {
                return shuffledEntries.firstOrNull()
            }
            return null
        }

        if (playbackContext.isEmpty) return null
        val curIdx = if (isPlayingFromExplicitQueue) {
            (savedContextPositionBeforeQueue ?: playbackContext.contextPosition)
                .coerceIn(0, playbackContext.entries.lastIndex)
        } else {
            resolveContextIndex(currentEntry)
        }
        val nextIdx = curIdx + 1
        if (nextIdx in playbackContext.entries.indices) {
            return playbackContext.entries[nextIdx]
        }
        if (repeatMode == Player.REPEAT_MODE_ALL && playbackContext.entries.isNotEmpty()) {
            return playbackContext.entries.firstOrNull()
        }
        return null
    }

    @Synchronized
    fun peekNextTrack(repeatMode: Int, currentTrack: DownloadedTrack?): DownloadedTrack? {
        return peekNextEntry(repeatMode, resolveCurrentEntry(currentTrack))?.track
    }

    @Synchronized
    fun advanceToNextEntry(repeatMode: Int, currentEntry: QueueEntry?): QueueEntry? {
        if (explicitQueue.isNotEmpty()) {
            if (!isPlayingFromExplicitQueue) {
                savedContextPositionBeforeQueue = playbackContext.contextPosition
                savedShufflePositionBeforeQueue = shuffleTraversal.shufflePosition
            }
            isPlayingFromExplicitQueue = true
            val entry = explicitQueue.removeAt(0)
            lastPlayedQueueEntry = entry
            refreshExplicitQueueMarker()
            bumpRevision()
            return entry
        }

        if (isPlayingFromExplicitQueue) {
            val stopAfterQueue = queueReturnMode == QueueReturnMode.STOP_PLAYBACK
            isPlayingFromExplicitQueue = false
            handleQueueFinishReturn()
            refreshExplicitQueueMarker()
            if (stopAfterQueue) {
                bumpRevision()
                return null
            }
            val resumedEntry = if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
                val sPos = shuffleTraversal.shufflePosition.coerceIn(0, shuffledEntries.lastIndex)
                shuffledEntries.getOrNull(sPos)
            } else {
                playbackContext.currentEntry
            }
            return advanceToNextEntry(repeatMode, resumedEntry)
        }

        if (repeatMode == Player.REPEAT_MODE_ONE && currentEntry != null) {
            return currentEntry
        }

        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val maxIdx = shuffledEntries.lastIndex
            val curIdx = findShuffledIndex(currentEntry).takeIf { it >= 0 }
                ?: shuffleTraversal.shufflePosition.coerceIn(0, maxIdx)
            val nextIdx = curIdx + 1
            if (nextIdx in shuffledEntries.indices) {
                shuffleTraversal = shuffleTraversal.withPosition(nextIdx)
                bumpRevision()
                return shuffledEntries[nextIdx]
            }
            if (repeatMode == Player.REPEAT_MODE_ALL) {
                if (shuffledEntries.size > 1) {
                    val lastPlayed = shuffledEntries.getOrNull(curIdx) ?: currentEntry
                    // Pick a fresh cycle opener uniformly at random that is never the track that just finished
                    val candidates = shuffledEntries.filter { !isMatchingEntry(it, lastPlayed) }
                    val nextCycleStart = if (candidates.isNotEmpty()) {
                        candidates[SmartShuffleAlgorithms.nextSecureInt(candidates.size)]
                    } else {
                        shuffledEntries.first()
                    }
                    val smartMode = activeSmartShuffleMode
                    val advMode = shuffleTraversal.mode.takeIf { it != AdvancedShuffleMode.SHUFFLE_OFF }
                        ?: AdvancedShuffleMode.SHUFFLE_ALL
                    val recentSet = java.util.Collections.unmodifiableSet(recentlyPlayedWindow)
                    val freshCycle = if (isSpecializedSmartMode(smartMode)) {
                        SmartShuffleAlgorithms.buildSmartModeOrder(
                            mode = smartMode,
                            entries = shuffledEntries,
                            startEntry = nextCycleStart,
                            recentTrackIds = recentSet,
                            isMatchingEntry = { a, b -> isMatchingEntry(a, b) },
                            categoryKeyProvider = { track -> getCategoryKey(track) }
                        )
                    } else {
                        SmartShuffleAlgorithms.generateTraversalOrder(
                            entries = shuffledEntries,
                            startEntry = nextCycleStart,
                            mode = advMode,
                            recentTrackIds = recentSet,
                            isMatchingEntry = { a, b -> isMatchingEntry(a, b) },
                            categoryKeyProvider = { track -> getCategoryKey(track) }
                        )
                    }
                    commitShuffledOrder(freshCycle, advMode, position = 0, bumpReshuffle = true)
                    bumpRevision()
                    return shuffledEntries.firstOrNull()
                }
                shuffleTraversal = shuffleTraversal.withPosition(0)
                bumpRevision()
                return shuffledEntries.firstOrNull()
            }
            return null
        }

        if (playbackContext.isEmpty) return null
        val curIdx = resolveContextIndex(currentEntry)
        val nextIdx = curIdx + 1
        if (nextIdx in playbackContext.entries.indices) {
            playbackContext = playbackContext.withPosition(nextIdx)
            bumpRevision()
            return playbackContext.entries[nextIdx]
        }
        if (repeatMode == Player.REPEAT_MODE_ALL && playbackContext.entries.isNotEmpty()) {
            playbackContext = playbackContext.withPosition(0)
            bumpRevision()
            return playbackContext.entries.firstOrNull()
        }
        return null
    }

    @Synchronized
    fun advanceToNextTrack(repeatMode: Int, currentTrack: DownloadedTrack?): DownloadedTrack? {
        return advanceToNextEntry(repeatMode, resolveCurrentEntry(currentTrack))?.track
    }

    private fun handleQueueFinishReturn() {
        when (queueReturnMode) {
            QueueReturnMode.RETURN_TO_PREVIOUS -> {
                savedContextPositionBeforeQueue?.let {
                    playbackContext = playbackContext.withPosition(it)
                }
                savedShufflePositionBeforeQueue?.let {
                    shuffleTraversal = shuffleTraversal.withPosition(it)
                }
            }
            QueueReturnMode.CONTINUE_CATEGORY -> {
                val lastEntry = lastPlayedQueueEntry
                if (lastEntry != null) {
                    val lastCat = getCategoryKey(lastEntry.track)
                    val matchingIndex = playbackContext.entries.indexOfFirst {
                        (lastEntry.track.album.isNotBlank() && it.track.album.equals(lastEntry.track.album, ignoreCase = true)) ||
                            (lastCat.isNotBlank() && getCategoryKey(it.track) == lastCat)
                    }
                    if (matchingIndex >= 0) {
                        playbackContext = playbackContext.withPosition(matchingIndex)
                    }
                    if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
                        val shfMatch = shuffledEntries.indexOfFirst {
                            (lastEntry.track.album.isNotBlank() && it.track.album.equals(lastEntry.track.album, ignoreCase = true)) ||
                                (lastCat.isNotBlank() && getCategoryKey(it.track) == lastCat)
                        }
                        if (shfMatch >= 0) {
                            shuffleTraversal = shuffleTraversal.withPosition(shfMatch)
                        }
                    }
                }
            }
            QueueReturnMode.STOP_PLAYBACK -> {
                // Returning null from advanceToNextEntry stops playback after explicit queue finishes.
            }
        }
        savedContextPositionBeforeQueue = null
        savedShufflePositionBeforeQueue = null
        lastPlayedQueueEntry = null
    }

    private fun peekBackStackBefore(currentEntry: QueueEntry?): QueueEntry? {
        val it = playedEntryBackStack.descendingIterator()
        while (it.hasNext()) {
            val candidate = it.next()
            if (!isMatchingEntry(candidate, currentEntry)) {
                return candidate
            }
        }
        return null
    }

    @Synchronized
    fun peekPreviousEntry(repeatMode: Int, currentEntry: QueueEntry?): QueueEntry? {
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val maxIdx = shuffledEntries.lastIndex
            val curIdx = findShuffledIndex(currentEntry).takeIf { it >= 0 }
                ?: shuffleTraversal.shufflePosition.coerceIn(0, maxIdx)
            val prevIdx = curIdx - 1
            if (prevIdx in shuffledEntries.indices) {
                return shuffledEntries[prevIdx]
            }
            peekBackStackBefore(currentEntry)?.let { return it }
            if (repeatMode == Player.REPEAT_MODE_ALL) {
                return shuffledEntries.lastOrNull()
            }
            return null
        }

        val curIdx = resolveContextIndex(currentEntry)
        val prevIdx = curIdx - 1
        if (prevIdx in playbackContext.entries.indices) {
            return playbackContext.entries[prevIdx]
        }
        if (repeatMode == Player.REPEAT_MODE_ALL && playbackContext.entries.isNotEmpty()) {
            return playbackContext.entries.lastOrNull()
        }
        return null
    }

    @Synchronized
    fun peekPreviousTrack(repeatMode: Int, currentTrack: DownloadedTrack?): DownloadedTrack? {
        val curEntry = playbackContext.currentEntry?.takeIf { currentTrack == null || isMatchingTrack(it.track, currentTrack) }
            ?: (if (currentTrack != null) playbackContext.entries.find { isMatchingTrack(it.track, currentTrack) } else null)
            ?: playbackContext.currentEntry
        return peekPreviousEntry(repeatMode, curEntry)?.track
    }

    @Synchronized
    fun retreatToPreviousEntry(repeatMode: Int, currentEntry: QueueEntry?): QueueEntry? {
        val prev = peekPreviousEntry(repeatMode, currentEntry) ?: return null
        if (shuffleTraversal.isEnabled && shuffledEntries.isNotEmpty()) {
            val idx = findShuffledIndex(prev)
            if (idx >= 0) {
                shuffleTraversal = shuffleTraversal.withPosition(idx)
            }
        } else {
            val ctxIdx = playbackContext.indexOfEntryId(prev.entryId).takeIf { it >= 0 }
                ?: playbackContext.indexOfTrack(prev.track)
            if (ctxIdx >= 0) {
                playbackContext = playbackContext.withPosition(ctxIdx)
            }
        }
        if (playedEntryBackStack.peekLast()?.let { isMatchingEntry(it, currentEntry) } == true) {
            playedEntryBackStack.removeLast()
        }
        bumpRevision()
        return prev
    }

    @Synchronized
    fun retreatToPreviousTrack(repeatMode: Int, currentTrack: DownloadedTrack?): DownloadedTrack? {
        val curEntry = playbackContext.currentEntry?.takeIf { currentTrack == null || isMatchingTrack(it.track, currentTrack) }
            ?: (if (currentTrack != null) playbackContext.entries.find { isMatchingTrack(it.track, currentTrack) } else null)
            ?: playbackContext.currentEntry
        return retreatToPreviousEntry(repeatMode, curEntry)?.track
    }

    @Synchronized
    fun commitEntryTransition(entry: QueueEntry) {
        val consumedExplicit = consumeExplicitQueueEntry(entry.entryId)
        val isExplicitEntry = consumedExplicit || (isPlayingFromExplicitQueue && lastPlayedQueueEntry?.entryId == entry.entryId)
        if (!isExplicitEntry && isPlayingFromExplicitQueue) {
            isPlayingFromExplicitQueue = false
            handleQueueFinishReturn()
            refreshExplicitQueueMarker()
        }

        if (playedEntryBackStack.peekLast()?.let { isMatchingEntry(it, entry) } != true) {
            playedEntryBackStack.addLast(entry)
            while (playedEntryBackStack.size > maxHistorySize) {
                playedEntryBackStack.removeFirst()
            }
        }

        if (!isExplicitEntry) {
            val ctxIdx = playbackContext.indexOfEntryId(entry.entryId)
                .takeIf { it >= 0 }
                ?: playbackContext.indexOfTrack(entry.track)
            if (ctxIdx >= 0) {
                playbackContext = playbackContext.withPosition(ctxIdx)
            } else {
                val appended = playbackContext.entries + entry
                playbackContext = playbackContext.copy(entries = appended, contextPosition = appended.lastIndex)
            }

            if (shuffleTraversal.isEnabled) {
                val shfIdx = findShuffledIndex(entry)
                if (shfIdx >= 0) {
                    shuffleTraversal = shuffleTraversal.withPosition(shfIdx)
                }
            }
        }
        recordTrackPlayed(entry.track)
        bumpRevision()
    }

    @Deprecated("Track-only commit is disabled to preserve QueueEntry identity", level = DeprecationLevel.ERROR)
    @Synchronized
    fun commitTrackTransition(track: DownloadedTrack) {
        val matchingEntry = explicitQueue.firstOrNull { it.track.id == track.id }
            ?: playbackContext.entries.find { it.track.id == track.id }
        if (matchingEntry != null) {
            commitEntryTransition(matchingEntry)
        }
    }

    // -------------------------------------------------------------------------
    // Category Skipping & Explicit Queue Helpers
    // -------------------------------------------------------------------------

    @Synchronized
    fun planNextCategoryEntry(currentEntry: QueueEntry?): QueueEntry? =
        ShuffleQueueCategoryHelper.planNextCategoryEntry(playbackContext, currentEntry)

    @Synchronized
    fun planPreviousCategoryEntry(currentEntry: QueueEntry?): QueueEntry? =
        ShuffleQueueCategoryHelper.planPreviousCategoryEntry(playbackContext, currentEntry)

    @Synchronized
    fun skipToNextCategory(currentTrack: DownloadedTrack?): DownloadedTrack? =
        ShuffleQueueCategoryHelper.skipToNextCategory(playbackContext, currentTrack)

    @Synchronized
    fun skipToPreviousCategory(currentTrack: DownloadedTrack?): DownloadedTrack? =
        ShuffleQueueCategoryHelper.skipToPreviousCategory(playbackContext, currentTrack)

    private fun getCategoryKey(track: DownloadedTrack): String =
        ShuffleQueueCategoryHelper.getCategoryKey(playbackContext, track)

    @Synchronized
    fun insertTrackAtIndex(track: DownloadedTrack, index: Int): Boolean {
        val inserted = ShuffleQueueCategoryHelper.insertTrackAtIndex(explicitQueue, track, index)
        if (inserted) {
            refreshExplicitQueueMarker()
            bumpRevision()
        }
        return inserted
    }

    @Synchronized
    fun removeTrackAtIndex(index: Int): DownloadedTrack? {
        val removed = ShuffleQueueCategoryHelper.removeTrackAtIndex(explicitQueue, index)
        if (removed != null) {
            refreshExplicitQueueMarker()
            bumpRevision()
        }
        return removed
    }

    @Synchronized
    fun moveTrackInQueue(fromIndex: Int, toIndex: Int): Boolean {
        val moved = ShuffleQueueCategoryHelper.moveTrackInQueue(explicitQueue, fromIndex, toIndex)
        if (moved) bumpRevision()
        return moved
    }

    @Synchronized
    fun swapQueueTracks(index1: Int, index2: Int): Boolean {
        val swapped = ShuffleQueueCategoryHelper.swapQueueTracks(explicitQueue, index1, index2)
        if (swapped) bumpRevision()
        return swapped
    }

    @Synchronized
    fun clearQueueAfterIndex(index: Int): List<DownloadedTrack> {
        val removed = ShuffleQueueCategoryHelper.clearQueueAfterIndex(explicitQueue, index)
        if (removed.isNotEmpty()) {
            refreshExplicitQueueMarker()
            bumpRevision()
        }
        return removed
    }

    internal fun normalizeArtistKey(artist: String, fallbackId: String): String =
        SmartShuffleAlgorithms.normalizeArtistKey(artist, fallbackId)

    fun balanceEntriesWithArtistPriorityQueue(
        entries: List<QueueEntry>,
        anchorArtist: String? = null,
        artistWindow: Int = DEFAULT_ARTIST_COOLDOWN_WINDOW,
        recentTrackIds: Set<Long> = emptySet(),
        rng: kotlin.random.Random = SmartShuffleAlgorithms.nextRandom(entries.size.toLong())
    ): List<QueueEntry> = SmartShuffleAlgorithms.balanceEntriesWithArtistPriorityQueue(
        entries = entries,
        anchorArtist = anchorArtist,
        artistWindow = artistWindow,
        recentTrackIds = recentTrackIds,
        rng = rng
    )

    @Synchronized
    private fun snapshotRecentlyPlayedIds(): Set<Long> = recentlyPlayedWindow.toSet()

    fun balanceTracksWithArtistPriorityQueue(
        tracks: List<DownloadedTrack>,
        anchorArtist: String? = null,
        artistWindow: Int = DEFAULT_ARTIST_COOLDOWN_WINDOW,
        rng: kotlin.random.Random = SmartShuffleAlgorithms.nextRandom(tracks.size.toLong())
    ): List<DownloadedTrack> {
        val recentSet = snapshotRecentlyPlayedIds()
        return SmartShuffleAlgorithms.balanceTracksWithArtistPriorityQueue(
            tracks = tracks,
            anchorArtist = anchorArtist,
            artistWindow = artistWindow,
            recentTrackIds = recentSet,
            rng = rng
        )
    }
}
