package com.anuj.obsidian.ui.viewmodel

import android.widget.Toast
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.PlayerState
import com.anuj.obsidian.ui.controller.QueueController
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.QueueUndoSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

internal fun favoriteTrackMatches(candidate: DownloadedTrack, target: DownloadedTrack): Boolean {
    if (target.id > 0L && candidate.id > 0L) {
        if (target.id == candidate.id) return true
    }
    if (target.localFilePath.isNotBlank() && candidate.localFilePath.isNotBlank() &&
        target.localFilePath == candidate.localFilePath
    ) {
        return true
    }
    if (target.id > 0L && candidate.id > 0L) return false
    return target.title.equals(candidate.title, ignoreCase = true) &&
        target.artist.equals(candidate.artist, ignoreCase = true)
}

internal fun favoriteMetaKey(track: DownloadedTrack): String =
    if (track.localFilePath.isNotBlank()) "path:${track.localFilePath}"
    else if (track.id > 0L) "id:${track.id}"
    else "meta:${track.title.trim().lowercase()}\u0000${track.artist.trim().lowercase()}"

internal fun interface FavoriteOverrideLookup {
    fun favoriteFor(track: DownloadedTrack): Boolean?
}

internal class FavoriteTrackLookup(
    private val overrides: List<Pair<DownloadedTrack, Boolean>>
) : FavoriteOverrideLookup {
    override fun favoriteFor(track: DownloadedTrack): Boolean? {
        for ((target, favorite) in overrides) {
            if (favoriteTrackMatches(track, target)) return favorite
        }
        return null
    }
}

internal fun patchTrackFavorite(track: DownloadedTrack, lookup: FavoriteOverrideLookup): DownloadedTrack {
    val favorite = lookup.favoriteFor(track) ?: return track
    return if (track.isFavorite == favorite) track else track.copy(isFavorite = favorite)
}

internal fun patchQueueEntriesFavorites(
    entries: List<QueueEntry>,
    lookup: FavoriteOverrideLookup
): List<QueueEntry> {
    if (entries.isEmpty()) return entries
    var result: ArrayList<QueueEntry>? = null
    for (i in entries.indices) {
        val entry = entries[i]
        val patchedTrack = patchTrackFavorite(entry.track, lookup)
        if (patchedTrack !== entry.track) {
            if (result == null) result = ArrayList(entries)
            result[i] = entry.copy(track = patchedTrack)
        }
    }
    return result ?: entries
}

internal fun patchTracksFavorites(
    tracks: List<DownloadedTrack>,
    lookup: FavoriteOverrideLookup
): List<DownloadedTrack> {
    if (tracks.isEmpty()) return tracks
    var result: ArrayList<DownloadedTrack>? = null
    for (i in tracks.indices) {
        val patched = patchTrackFavorite(tracks[i], lookup)
        if (patched !== tracks[i]) {
            if (result == null) result = ArrayList(tracks)
            result[i] = patched
        }
    }
    return result ?: tracks
}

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
    private val showToast: (String, Int) -> Unit,
    private val setPendingFavorites: (List<DownloadedTrack>, Boolean) -> Long,
    private val clearPendingFavorites: (List<DownloadedTrack>, Long) -> Unit,
    private val pendingFavoriteFor: (DownloadedTrack) -> Boolean?,
    private val restoreFavoriteCaches: (List<Pair<DownloadedTrack, Boolean>>) -> Unit
) {
    private var queueUndoDismissJob: Job? = null
    private val queueUndoIdGenerator = AtomicLong(1L)
    private var favoriteSaveTail: Job? = null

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

    private fun resolveFavorite(track: DownloadedTrack): Boolean {
        pendingFavoriteFor(track)?.let { return it }
        val state = playerStateFlow.value
        state.currentTrack?.takeIf { favoriteTrackMatches(it, track) }?.let { return it.isFavorite }
        state.previousTrack?.takeIf { favoriteTrackMatches(it, track) }?.let { return it.isFavorite }
        state.nextTrack?.takeIf { favoriteTrackMatches(it, track) }?.let { return it.isFavorite }
        state.tagInspectorTrack?.takeIf { favoriteTrackMatches(it, track) }?.let { return it.isFavorite }
        for (entry in state.queueEntries) {
            if (favoriteTrackMatches(entry.track, track)) return entry.track.isFavorite
        }
        for (entry in state.upcomingEntries) {
            if (favoriteTrackMatches(entry.track, track)) return entry.track.isFavorite
        }
        return track.isFavorite
    }

    private fun applyFavoriteOptimistic(updates: List<Pair<DownloadedTrack, Boolean>>) {
        if (updates.isEmpty()) return
        val lookup = FavoriteTrackLookup(updates)
        val managerUpdates = updates.map { (track, favorite) ->
            if (track.isFavorite == favorite) track else track.copy(isFavorite = favorite)
        }
        playerManager.updateTracksFavoriteOnly(managerUpdates)
        playerStateFlow.update { state ->
            state.copy(
                currentTrack = state.currentTrack?.let { patchTrackFavorite(it, lookup) },
                previousTrack = state.previousTrack?.let { patchTrackFavorite(it, lookup) },
                nextTrack = state.nextTrack?.let { patchTrackFavorite(it, lookup) },
                tagInspectorTrack = state.tagInspectorTrack?.let { patchTrackFavorite(it, lookup) },
                queueEntries = patchQueueEntriesFavorites(state.queueEntries, lookup),
                upcomingEntries = patchQueueEntriesFavorites(state.upcomingEntries, lookup)
            )
        }
    }

    private fun rollbackFavorites(
        originals: List<Pair<DownloadedTrack, Boolean>>,
        attempted: List<DownloadedTrack>,
        generation: Long
    ) {
        clearPendingFavorites(attempted, generation)
        val toRestore = originals.filter { (track, _) -> pendingFavoriteFor(track) == null }
        if (toRestore.isEmpty()) return
        restoreFavoriteCaches(toRestore)
        applyFavoriteOptimistic(toRestore)
    }

    private fun enqueueFavoriteSave(work: suspend () -> Unit): Job {
        val previous = favoriteSaveTail
        val job = scope.launch {
            previous?.join()
            withContext(Dispatchers.IO) { work() }
        }
        favoriteSaveTail = job
        return job
    }

    fun toggleFavorite(track: DownloadedTrack) {
        val originalFavorite = resolveFavorite(track)
        val targetFavorite = !originalFavorite
        val optimistic = track.copy(isFavorite = targetFavorite)
        val generation = setPendingFavorites(listOf(optimistic), targetFavorite)
        applyFavoriteOptimistic(listOf(optimistic to targetFavorite))
        enqueueFavoriteSave {
            val saved = try {
                repository.setFavoriteTrack(optimistic, targetFavorite)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    rollbackFavorites(
                        originals = listOf(track to originalFavorite),
                        attempted = listOf(optimistic),
                        generation = generation
                    )
                }
                return@enqueueFavoriteSave
            }
            if (saved.isFavorite) {
                runCatching {
                    repository.personalizationFeedbackStore.recordSessionInteraction(
                        track = saved,
                        interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.FAVORITED
                    )
                }
            }
        }
    }

    fun setFavoriteBatch(tracksToUpdate: List<DownloadedTrack>, isFavorite: Boolean = true) {
        if (tracksToUpdate.isEmpty()) return
        val originals = tracksToUpdate.map { track -> track to resolveFavorite(track) }
        val optimisticPairs = tracksToUpdate.map { track -> track.copy(isFavorite = isFavorite) to isFavorite }
        val optimisticTracks = optimisticPairs.map { it.first }
        val generation = setPendingFavorites(optimisticTracks, isFavorite)
        applyFavoriteOptimistic(optimisticPairs)
        enqueueFavoriteSave {
            val savedList = try {
                repository.setFavoriteTracksBatch(optimisticTracks, isFavorite)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    rollbackFavorites(originals, optimisticTracks, generation)
                }
                return@enqueueFavoriteSave
            }
            if (isFavorite) {
                savedList.forEach { saved ->
                    runCatching {
                        repository.personalizationFeedbackStore.recordSessionInteraction(
                            track = saved,
                            interaction = com.anuj.obsidian.data.repository.discovery.SessionInteractionType.FAVORITED
                        )
                    }
                }
            }
            val label = if (isFavorite) "Added ${savedList.size} tracks to Favorites" else "Removed ${savedList.size} tracks from Favorites"
            showToast(label, Toast.LENGTH_SHORT)
        }
    }
}
