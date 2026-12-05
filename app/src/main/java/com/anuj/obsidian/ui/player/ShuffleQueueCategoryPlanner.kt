package com.anuj.obsidian.ui.player

import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackContext
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import java.io.File

/**
 * Stateless/explicit helper routines for explicit queue CRUD mutations and category-level
 * skip planning extracted from [ShuffleManager].
 */
internal object ShuffleQueueCategoryHelper {
    private const val TAG = "ShuffleManager"

    fun getCategoryKey(context: PlaybackContext, track: DownloadedTrack): String {
        return when (context.sourceType) {
            PlaybackSourceType.ALBUM -> track.album.ifBlank { "Unknown Album" }
            PlaybackSourceType.ARTIST -> track.artist.ifBlank { "Unknown Artist" }
            PlaybackSourceType.FOLDER -> {
                val path = track.localFilePath
                if (path.isNotBlank()) {
                    val file = File(path)
                    file.parentFile?.name ?: "Unknown Folder"
                } else "Unknown Folder"
            }
            PlaybackSourceType.GENRE -> track.genre.ifBlank { "Unknown Genre" }
            else -> track.album.ifBlank { track.artist.ifBlank { "Unknown Category" } }
        }
    }

    fun planNextCategoryEntry(context: PlaybackContext, currentEntry: QueueEntry?): QueueEntry? {
        val entries = context.entries
        if (entries.isEmpty()) return null
        val cur = currentEntry?.track ?: context.currentTrack ?: return null
        val curCat = getCategoryKey(context, cur)
        val curIdx = (if (currentEntry != null) context.indexOfEntryId(currentEntry.entryId) else context.contextPosition).coerceAtLeast(0)

        var targetEntry = entries.drop(curIdx + 1).firstOrNull { getCategoryKey(context, it.track) != curCat }
        if (targetEntry == null) {
            targetEntry = entries.firstOrNull { getCategoryKey(context, it.track) != curCat }
        }
        return targetEntry
    }

    fun planPreviousCategoryEntry(context: PlaybackContext, currentEntry: QueueEntry?): QueueEntry? {
        val entries = context.entries
        if (entries.isEmpty()) return null
        val cur = currentEntry?.track ?: context.currentTrack ?: return null
        val curCat = getCategoryKey(context, cur)
        val curIdx = (if (currentEntry != null) context.indexOfEntryId(currentEntry.entryId) else context.contextPosition).coerceAtLeast(0)

        for (i in (curIdx - 1) downTo 0) {
            val e = entries[i]
            if (getCategoryKey(context, e.track) != curCat) {
                val prevCat = getCategoryKey(context, e.track)
                return entries.firstOrNull { getCategoryKey(context, it.track) == prevCat } ?: e
            }
        }
        return null
    }

    fun skipToNextCategory(context: PlaybackContext, currentTrack: DownloadedTrack?): DownloadedTrack? {
        val curEntry = context.currentEntry?.takeIf { currentTrack == null || it.track.id == currentTrack.id }
            ?: (if (currentTrack != null) context.entries.find { it.track.id == currentTrack.id } else null)
            ?: context.currentEntry
        return planNextCategoryEntry(context, curEntry)?.track
    }

    fun skipToPreviousCategory(context: PlaybackContext, currentTrack: DownloadedTrack?): DownloadedTrack? {
        val curEntry = context.currentEntry?.takeIf { currentTrack == null || it.track.id == currentTrack.id }
            ?: (if (currentTrack != null) context.entries.find { it.track.id == currentTrack.id } else null)
            ?: context.currentEntry
        return planPreviousCategoryEntry(context, curEntry)?.track
    }

    /** Caller must hold [ShuffleManager]'s monitor. */
    fun insertTrackAtIndex(explicitQueue: MutableList<QueueEntry>, track: DownloadedTrack, index: Int): Boolean {
        if (index < 0 || index > explicitQueue.size) return false
        explicitQueue.add(index, track.toQueueEntry())
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(TAG, "Inserted ${track.title} at index $index in explicit queue")
        return true
    }

    /** Caller must hold [ShuffleManager]'s monitor. */
    fun removeTrackAtIndex(explicitQueue: MutableList<QueueEntry>, index: Int): DownloadedTrack? {
        if (index !in explicitQueue.indices) return null
        val removed = explicitQueue.removeAt(index)
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(TAG, "Removed ${removed.track.title} from explicit queue at index $index")
        return removed.track
    }

    /** Caller must hold [ShuffleManager]'s monitor. */
    fun moveTrackInQueue(explicitQueue: MutableList<QueueEntry>, fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in explicitQueue.indices || toIndex !in explicitQueue.indices) return false
        val entry = explicitQueue.removeAt(fromIndex)
        explicitQueue.add(toIndex, entry)
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(TAG, "Moved ${entry.track.title} from $fromIndex to $toIndex")
        return true
    }

    /** Caller must hold [ShuffleManager]'s monitor. */
    fun swapQueueTracks(explicitQueue: MutableList<QueueEntry>, index1: Int, index2: Int): Boolean {
        if (index1 !in explicitQueue.indices || index2 !in explicitQueue.indices) return false
        val temp = explicitQueue[index1]
        explicitQueue[index1] = explicitQueue[index2]
        explicitQueue[index2] = temp
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(TAG, "Swapped queue tracks at $index1 and $index2")
        return true
    }

    /** Caller must hold [ShuffleManager]'s monitor. */
    fun clearQueueAfterIndex(explicitQueue: MutableList<QueueEntry>, index: Int): List<DownloadedTrack> {
        if (index < 0 || index >= explicitQueue.size) return emptyList()
        val removed = explicitQueue.drop(index + 1)
        while (explicitQueue.size > index + 1) {
            explicitQueue.removeAt(explicitQueue.size - 1)
        }
        if (com.anuj.obsidian.BuildConfig.DEBUG) Log.d(TAG, "Cleared ${removed.size} tracks after index $index")
        return removed.map { it.track }
    }
}
