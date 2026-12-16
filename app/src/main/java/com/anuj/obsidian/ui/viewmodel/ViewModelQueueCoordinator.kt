package com.anuj.obsidian.ui.viewmodel

import android.widget.Toast
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.controller.QueueController
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.QueueUndoSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

internal class ViewModelQueueCoordinator(
    private val scope: CoroutineScope,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val queueController: QueueController,
    private val playerStateFlow: MutableStateFlow<PlayerState>,
    private val queueUndoBannerFlow: MutableStateFlow<QueueUndoSnapshot?>,
    private val queueShuffleScrollRevisionFlow: MutableStateFlow<Int>,
    private val invalidateUpcomingCache: () -> Unit,
    private val syncPlayerState: () -> Unit,
    private val showToast: (String, Int) -> Unit
) {
    private var queueUndoDismissJob: Job? = null
    private val queueUndoIdGenerator = AtomicLong(1L)

    fun captureQueueUndo(actionLabel: String) {
        val state = playerStateFlow.value
        if (state.queueEntries.isEmpty() && state.upcomingEntries.isEmpty()) return
        val snapshot = QueueUndoSnapshot(
            id = queueUndoIdGenerator.getAndIncrement(),
            actionLabel = actionLabel,
            explicitQueue = state.queueEntries,
            upcomingQueue = state.upcomingEntries
        )
        queueUndoBannerFlow.value = snapshot
        queueUndoDismissJob?.cancel()
        queueUndoDismissJob = scope.launch {
            delay(7000L)
            if (queueUndoBannerFlow.value?.id == snapshot.id) {
                queueUndoBannerFlow.value = null
            }
        }
    }

    fun dismissQueueUndo() {
        queueUndoDismissJob?.cancel()
        queueUndoBannerFlow.value = null
    }

    fun undoLastQueueAction(): Boolean {
        val snapshot = queueUndoBannerFlow.value ?: return false
        queueUndoDismissJob?.cancel()
        queueUndoBannerFlow.value = null
        playerManager.clearExcludedAutoplayTracks()
        commitExplicitQueueOrder(snapshot.explicitQueue)
        commitUpcomingOrder(snapshot.upcomingQueue)
        showToast("Restored queue", Toast.LENGTH_SHORT)
        return true
    }

    fun removeFromQueue(index: Int) {
        val explicit = playerStateFlow.value.queueEntries
        if (index in explicit.indices) {
            val removedTitle = explicit[index].track.title
            captureQueueUndo("Removed \"$removedTitle\"")
        }
        queueController.removeExplicitQueueItem(index)
        syncPlayerState()
    }

    fun removeQueueEntriesByIds(entryIds: Set<String>): Int {
        if (entryIds.isEmpty()) return 0
        val state = playerStateFlow.value
        val fallbackById = LinkedHashMap<String, DownloadedTrack>(entryIds.size)
        for (entry in state.queueEntries) {
            if (entry.entryId in entryIds) {
                fallbackById[entry.entryId] = entry.track
            }
        }
        for (entry in state.upcomingEntries) {
            if (entry.entryId in entryIds && !fallbackById.containsKey(entry.entryId)) {
                fallbackById[entry.entryId] = entry.track
            }
        }
        if (fallbackById.isEmpty()) return 0

        val count = fallbackById.size
        val label = if (count == 1) "Removed 1 song" else "Removed $count songs"
        captureQueueUndo(label)

        val removed = queueController.removeEntriesByIds(
            entryIds = entryIds,
            fallbackTrackByEntryId = fallbackById
        )
        invalidateUpcomingCache()
        syncPlayerState()
        if (removed > 0) {
            showToast(
                "Removed $removed song${if (removed == 1) "" else "s"} from queue",
                Toast.LENGTH_SHORT
            )
        }
        return removed
    }

    fun commitExplicitQueueOrder(entries: List<QueueEntry>) {
        invalidateUpcomingCache()
        playerStateFlow.update { it.copy(queueEntries = entries) }
        queueController.replaceExplicitQueue(entries)
        syncPlayerState()
    }

    fun commitUpcomingOrder(entries: List<QueueEntry>) {
        invalidateUpcomingCache()
        playerStateFlow.update { it.copy(upcomingEntries = entries) }
        playerManager.replaceUpcomingOrder(entries)
        syncPlayerState()
    }

    fun reverseQueueOrder(): Boolean {
        val state = playerStateFlow.value
        val hasQueue = state.queueEntries.size > 1
        val hasUpcoming = state.upcomingEntries.size > 1
        if (!hasQueue && !hasUpcoming) return false
        captureQueueUndo("Reversed queue")
        if (hasQueue) {
            val reversedQueue = state.queueEntries.filter { it.isPlayNext }.asReversed() +
                state.queueEntries.filterNot { it.isPlayNext }.asReversed()
            commitExplicitQueueOrder(reversedQueue)
        }
        if (hasUpcoming) {
            commitUpcomingOrder(state.upcomingEntries.asReversed())
        }
        return true
    }

    fun clearQueue() {
        if (playerStateFlow.value.queueEntries.isNotEmpty()) {
            captureQueueUndo("Cleared queue")
        }
        queueController.clearExplicitQueue()
        syncPlayerState()
    }

    fun clearUpcomingTracks() {
        if (playerStateFlow.value.upcomingEntries.isNotEmpty()) {
            captureQueueUndo("Cleared upcoming")
        }
        playerManager.clearQueueAfterCurrentTrack()
        syncPlayerState()
    }

    fun clearAllQueueAndUpcoming() {
        val state = playerStateFlow.value
        if (state.queueEntries.isNotEmpty() || state.upcomingEntries.isNotEmpty()) {
            captureQueueUndo("Cleared queue & upcoming")
        }
        queueController.clearExplicitQueue()
        playerManager.clearQueueAfterCurrentTrack()
        syncPlayerState()
    }

    /**
     * Full playback queue reset for "remove queue completely".
     * Dismisses undo, clears explicit queue and all playback/shuffle/session state,
     * and invalidates upcoming cache. Preserves library/track history.
     */
    fun clearPlaybackQueueCompletely() {
        dismissQueueUndo()
        queueController.clearExplicitQueue()
        playerManager.clearAllForFullPlaybackReset()
        invalidateUpcomingCache()
    }

    fun shuffleExplicitQueue() {
        playerManager.shuffleExplicitQueue()
        invalidateUpcomingCache()
        syncPlayerState()
        queueShuffleScrollRevisionFlow.value = queueShuffleScrollRevisionFlow.value + 1
    }

    fun reshuffle() {
        playerManager.reshuffleUpcoming()
        val advMode = playerManager.getAdvancedShuffleMode()
        val smartMode = playerManager.getSmartShuffleMode()
        repository.persistAdvancedShuffleMode(advMode.name)
        repository.persistSmartShuffleMode(smartMode.name)
        invalidateUpcomingCache()
        syncPlayerState()
        queueShuffleScrollRevisionFlow.value = queueShuffleScrollRevisionFlow.value + 1
    }

    fun removeDuplicateQueueTracks(): Int {
        val state = playerStateFlow.value
        val seenKeys = HashSet<String>(64)
        state.currentTrack?.let { cur ->
            seenKeys.add(if (cur.id > 0L) "id_${cur.id}" else "${cur.title.lowercase()}::${cur.artist.lowercase()}")
        }

        val dedupedQueue = ArrayList<QueueEntry>(state.queueEntries.size)
        var removedCount = 0
        for (entry in state.queueEntries) {
            val t = entry.track
            val key = if (t.id > 0L) "id_${t.id}" else "${t.title.lowercase()}::${t.artist.lowercase()}"
            if (seenKeys.add(key)) {
                dedupedQueue.add(entry)
            } else {
                removedCount++
            }
        }

        val dedupedUpcoming = ArrayList<QueueEntry>(state.upcomingEntries.size)
        for (entry in state.upcomingEntries) {
            val t = entry.track
            val key = if (t.id > 0L) "id_${t.id}" else "${t.title.lowercase()}::${t.artist.lowercase()}"
            if (seenKeys.add(key)) {
                dedupedUpcoming.add(entry)
            } else {
                removedCount++
            }
        }

        if (removedCount > 0) {
            captureQueueUndo("Removed $removedCount duplicate${if (removedCount == 1) "" else "s"}")
            commitExplicitQueueOrder(dedupedQueue)
            commitUpcomingOrder(dedupedUpcoming)
        }
        return removedCount
    }

    fun toggleFavorite(track: DownloadedTrack) {
        val optimistic = track.copy(isFavorite = !track.isFavorite)
        playerManager.updateTrackMetadataOnly(optimistic)
        playerStateFlow.update { state ->
            val cur = state.currentTrack
            val nextCurrent = if (cur != null && (
                    (optimistic.id > 0L && cur.id == optimistic.id) ||
                        (optimistic.localFilePath.isNotBlank() && cur.localFilePath == optimistic.localFilePath) ||
                        (cur.title == optimistic.title && cur.artist == optimistic.artist)
                    )
            ) optimistic else cur
            state.copy(currentTrack = nextCurrent)
        }
        scope.launch {
            val saved = repository.toggleFavorite(track)
            if (saved.isFavorite) {
                repository.personalizationFeedbackStore.recordSessionInteraction(
                    track = saved,
                    interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.FAVORITED
                )
            }
            playerManager.updateTrackMetadataOnly(saved)
            invalidateUpcomingCache()
            syncPlayerState()
        }
    }

    fun setFavoriteBatch(tracksToUpdate: List<DownloadedTrack>, isFavorite: Boolean = true) {
        if (tracksToUpdate.isEmpty()) return
        val cur = playerStateFlow.value.currentTrack
        val optimisticMatches = tracksToUpdate.map { it.copy(isFavorite = isFavorite) }
        optimisticMatches.forEach { optimistic ->
            playerManager.updateTrackMetadataOnly(optimistic)
        }
        if (cur != null) {
            val matchedCurrent = optimisticMatches.firstOrNull { optimistic ->
                (optimistic.id > 0L && cur.id == optimistic.id) ||
                    (optimistic.localFilePath.isNotBlank() && cur.localFilePath == optimistic.localFilePath) ||
                    (cur.title == optimistic.title && cur.artist == optimistic.artist)
            }
            if (matchedCurrent != null) {
                playerStateFlow.update { it.copy(currentTrack = matchedCurrent) }
            }
        }
        scope.launch {
            val savedList = repository.setFavoriteTracksBatch(tracksToUpdate, isFavorite)
            if (isFavorite) {
                savedList.forEach { saved ->
                    repository.personalizationFeedbackStore.recordSessionInteraction(
                        track = saved,
                        interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.FAVORITED
                    )
                }
            }
            savedList.forEach { playerManager.updateTrackMetadataOnly(it) }
            invalidateUpcomingCache()
            syncPlayerState()
            val label = if (isFavorite) "Added ${savedList.size} tracks to Favorites" else "Removed ${savedList.size} tracks from Favorites"
            showToast(label, Toast.LENGTH_SHORT)
        }
    }
}
