package com.anuj.obsidian.ui.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.AuthoritativePlaybackState
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.QueueReturnMode

/**
 * Modular queue mutation, shuffle toggling, and authoritative queue snapshot helper
 * extracted from [AudioPlayerManager]. All locks, callbacks, and ExoPlayer sync remain identical.
 */
internal class PlayerQueueOperationsHelper(
    private val playerLock: Any,
    private val shuffleManager: ShuffleManager,
    private val currentPlayingTrackProvider: () -> DownloadedTrack?,
    private val currentQueueEntryProvider: () -> QueueEntry?,
    private val currentRepeatModeProvider: () -> Int,
    private val isPlayingStateProvider: () -> Boolean,
    private val currentLoadingTypeProvider: () -> PlaybackLoadingType,
    private val onQueueChangedCallbackProvider: () -> ((List<DownloadedTrack>) -> Unit)?,
    private val onTrackTransitionedCallbackProvider: () -> ((DownloadedTrack?) -> Unit)?,
    private val withPlayer: (ExoPlayer.() -> Unit) -> Unit,
    private val updateNextMediaItemInExoPlayer: () -> Unit,
    private val emitAuthoritativeState: () -> Unit,
    private val internalPlayQueueEntry: (QueueEntry, Float, Boolean) -> Unit,
    private val getCurrentPositionMs: () -> Long,
    private val getPreviousTrackPreview: () -> DownloadedTrack?,
    private val getNextTrackPreview: () -> DownloadedTrack?,
    private val onShuffleOrRepeatChanged: () -> Unit = {}
) {

    fun setShuffleEnabled(enabled: Boolean) {
        val current = synchronized(playerLock) {
            val mode = if (enabled) AdvancedShuffleMode.SHUFFLE_ALL else AdvancedShuffleMode.SHUFFLE_OFF
            val track = currentPlayingTrackProvider()
            shuffleManager.setAdvancedShuffleMode(mode, track)
            track
        }
        // CRITICAL: ExoPlayer's internal shuffleModeEnabled MUST remain false because ShuffleManager
        // owns the deterministic shuffled order and feeds ExoPlayer the exact next gapless items.
        // Enabling ExoPlayer shuffle causes double-shuffling of the 3-item gapless buffer!
        withPlayer { shuffleModeEnabled = false }
        updateNextMediaItemInExoPlayer()
        current?.let { onTrackTransitionedCallbackProvider()?.invoke(it) }
        ObsidianPlaybackService.updateNotification()
        onShuffleOrRepeatChanged()
        emitAuthoritativeState()
    }

    fun setAdvancedShuffleMode(mode: AdvancedShuffleMode) {
        val current = synchronized(playerLock) {
            val track = currentPlayingTrackProvider()
            shuffleManager.setAdvancedShuffleMode(mode, track)
            track
        }
        withPlayer { shuffleModeEnabled = false }
        updateNextMediaItemInExoPlayer()
        current?.let { onTrackTransitionedCallbackProvider()?.invoke(it) }
        ObsidianPlaybackService.updateNotification()
        onShuffleOrRepeatChanged()
        emitAuthoritativeState()
    }

    fun setShuffleMode(mode: ShuffleMode) {
        val current = synchronized(playerLock) {
            val cur = currentPlayingTrackProvider()
            shuffleManager.setShuffleMode(mode, cur)
            cur
        }
        withPlayer { shuffleModeEnabled = false }
        updateNextMediaItemInExoPlayer()
        current?.let { onTrackTransitionedCallbackProvider()?.invoke(it) }
        ObsidianPlaybackService.updateNotification()
        onShuffleOrRepeatChanged()
        emitAuthoritativeState()
    }

    fun setQueueReturnMode(mode: QueueReturnMode) {
        synchronized(playerLock) {
            shuffleManager.setQueueReturnMode(mode)
        }
        updateNextMediaItemInExoPlayer()
        emitAuthoritativeState()
    }

    fun restoreExplicitQueue(tracks: List<DownloadedTrack>) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.addToExplicitQueue(tracks)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun addTracksToNextQueue(tracks: List<DownloadedTrack>) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.addToExplicitQueueNext(tracks)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun addToQueue(tracks: List<DownloadedTrack>) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.addToExplicitQueue(tracks)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun moveQueueItem(from: Int, to: Int) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.moveQueueItem(from, to)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun reorderUpcomingTrack(fromIndex: Int, toIndex: Int) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.reorderUpcomingTrack(fromIndex, toIndex)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun replaceExplicitQueueOrder(entries: List<QueueEntry>) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.replaceExplicitQueueEntries(entries)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun replaceUpcomingOrder(entries: List<QueueEntry>) {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.replaceUpcomingEntries(entries, currentPlayingTrackProvider())
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun clearUpcomingTracks() {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.clearUpcomingTracks()
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun clearAllQueueAndUpcoming() {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.clearAllQueueAndUpcoming()
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun reshuffle() {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.reshuffle(currentPlayingTrackProvider())
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun clearQueue() {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            shuffleManager.clearQueue()
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun removeFromQueue(index: Int): DownloadedTrack? {
        val (removed, queueSnapshot, cb) = synchronized(playerLock) {
            val t = shuffleManager.removeFromQueue(index)
            Triple(t, shuffleManager.getExplicitQueue(), onQueueChangedCallbackProvider())
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
        return removed
    }

    fun removeQueueEntriesByIds(
        entryIds: Set<String>,
        fallbackTrackByEntryId: Map<String, DownloadedTrack> = emptyMap()
    ): Int {
        if (entryIds.isEmpty()) return 0
        val (removedCount, queueSnapshot, cb) = synchronized(playerLock) {
            val count = shuffleManager.removeQueueEntriesByIds(entryIds, fallbackTrackByEntryId)
            Triple(count, shuffleManager.getExplicitQueue(), onQueueChangedCallbackProvider())
        }
        if (removedCount > 0) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return removedCount
    }

    fun clearExcludedAutoplayTracks() {
        synchronized(playerLock) {
            shuffleManager.clearExcludedAutoplayTracks()
        }
    }

    fun playQueueIndex(index: Int): DownloadedTrack? {
        val (entry, queueSnapshot, cb) = synchronized(playerLock) {
            val played = shuffleManager.playQueueIndex(index)
            Triple(played, shuffleManager.getExplicitQueue(), onQueueChangedCallbackProvider())
        }
        if (entry != null) {
            internalPlayQueueEntry(entry, 0f, true)
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
        }
        emitAuthoritativeState()
        return entry?.track
    }

    fun shuffleExplicitQueue() {
        val (queueSnapshot, cb) = synchronized(playerLock) {
            val q = shuffleManager.getExplicitQueueEntries().toMutableList()
            SmartShuffleAlgorithms.shuffleUniformInPlace(q)
            shuffleManager.bumpReshuffleSequence()
            shuffleManager.clearQueue()
            shuffleManager.addToExplicitQueueEntries(q)
            shuffleManager.getExplicitQueue() to onQueueChangedCallbackProvider()
        }
        updateNextMediaItemInExoPlayer()
        cb?.invoke(queueSnapshot)
        emitAuthoritativeState()
    }

    fun reshuffleUpcoming() {
        val current = synchronized(playerLock) {
            val cur = currentPlayingTrackProvider()
            shuffleManager.reshuffle(cur)
            cur
        }
        withPlayer { shuffleModeEnabled = false }
        updateNextMediaItemInExoPlayer()
        current?.let { onTrackTransitionedCallbackProvider()?.invoke(it) }
        ObsidianPlaybackService.updateNotification()
        emitAuthoritativeState()
    }

    fun restoreShuffledState(tracks: List<DownloadedTrack>, index: Int) {
        synchronized(playerLock) {
            shuffleManager.restoreShuffledTracksState(tracks, index)
        }
        updateNextMediaItemInExoPlayer()
    }

    fun getAuthoritativeState(): AuthoritativePlaybackState {
        val currentPosMs = getCurrentPositionMs()
        val previewAnchorId = currentPlayingTrackProvider()?.id
        val prev = getPreviousTrackPreview()
        val next = getNextTrackPreview()
        return synchronized(playerLock) {
            val current = currentPlayingTrackProvider()
            // A transition between preview computation and this lock makes the
            // previews stale for the new current track; drop them rather than
            // emit prev/next belonging to the previous track.
            val previewsStale = current?.id != previewAnchorId
            AuthoritativePlaybackState(
                currentTrack = current,
                currentQueueEntry = currentQueueEntryProvider(),
                currentSongId = current?.id,
                playbackContext = shuffleManager.getPlaybackContext(),
                contextPosition = shuffleManager.getPlaybackContext().contextPosition,
                shuffleEnabled = shuffleManager.isShuffleEnabled(),
                shuffleTraversal = shuffleManager.getShuffleTraversal(),
                shufflePosition = shuffleManager.getShuffleTraversal().shufflePosition,
                explicitQueue = shuffleManager.getExplicitQueueEntries(),
                isPlayingFromExplicitQueue = shuffleManager.isPlayingFromExplicitQueue(),
                repeatMode = currentRepeatModeProvider(),
                isPlaying = isPlayingStateProvider(),
                currentPositionMs = currentPosMs,
                loadingType = currentLoadingTypeProvider(),
                previousTrack = if (previewsStale) null else prev,
                nextTrack = if (previewsStale) null else next,
                queueRevision = shuffleManager.getQueueRevision()
            )
        }
    }

    fun insertTrackAtIndex(track: DownloadedTrack, index: Int): Boolean {
        val (result, queueSnapshot, cb) = synchronized(playerLock) {
            val r = shuffleManager.insertTrackAtIndex(track, index)
            Triple(r, if (r) shuffleManager.getExplicitQueue() else emptyList(), onQueueChangedCallbackProvider())
        }
        if (result) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return result
    }

    fun removeTrackAtIndex(index: Int): DownloadedTrack? {
        val (removed, queueSnapshot, cb) = synchronized(playerLock) {
            val rem = shuffleManager.removeTrackAtIndex(index)
            Triple(rem, if (rem != null) shuffleManager.getExplicitQueue() else emptyList(), onQueueChangedCallbackProvider())
        }
        if (removed != null) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return removed
    }

    fun moveTrackInQueue(fromIndex: Int, toIndex: Int): Boolean {
        val (result, queueSnapshot, cb) = synchronized(playerLock) {
            val r = shuffleManager.moveTrackInQueue(fromIndex, toIndex)
            Triple(r, if (r) shuffleManager.getExplicitQueue() else emptyList(), onQueueChangedCallbackProvider())
        }
        if (result) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return result
    }

    fun swapQueueTracks(index1: Int, index2: Int): Boolean {
        val (result, queueSnapshot, cb) = synchronized(playerLock) {
            val r = shuffleManager.swapQueueTracks(index1, index2)
            Triple(r, if (r) shuffleManager.getExplicitQueue() else emptyList(), onQueueChangedCallbackProvider())
        }
        if (result) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return result
    }

    fun clearQueueAfterIndex(index: Int): List<DownloadedTrack> {
        val (removed, queueSnapshot, cb) = synchronized(playerLock) {
            val rem = shuffleManager.clearQueueAfterIndex(index)
            Triple(rem, if (rem.isNotEmpty()) shuffleManager.getExplicitQueue() else emptyList(), onQueueChangedCallbackProvider())
        }
        if (removed.isNotEmpty()) {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
        }
        return removed
    }

    fun clearQueueAfterCurrentTrack(): List<DownloadedTrack> {
        val (idx, directRemoved, queueSnapshot, cb) = synchronized(playerLock) {
            val entry = currentQueueEntryProvider() ?: return emptyList()
            val explicitEntries = shuffleManager.getExplicitQueueEntries()
            val foundIdx = explicitEntries.indexOfFirst { it.entryId == entry.entryId }
            if (foundIdx >= 0) {
                Quadruple(foundIdx, emptyList<DownloadedTrack>(), emptyList<DownloadedTrack>(), null)
            } else {
                val rem = shuffleManager.clearQueueAfterEntry(entry)
                Quadruple(-1, rem, shuffleManager.getExplicitQueue(), onQueueChangedCallbackProvider())
            }
        }
        return if (idx >= 0) {
            clearQueueAfterIndex(idx)
        } else {
            updateNextMediaItemInExoPlayer()
            cb?.invoke(queueSnapshot)
            emitAuthoritativeState()
            directRemoved
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
