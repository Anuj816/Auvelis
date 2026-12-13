package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.FileNodeItem

/**
 * Screen-scoped ViewModel for folder hierarchy browsing so directory caches
 * stay decoupled from the root player ViewModel lifecycle.
 */
class FolderBrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val coordinator = DirectoryBrowserCoordinator(application)

    suspend fun getDirectoryContents(
        path: String,
        libraryTracks: List<DownloadedTrack>,
        forceRefresh: Boolean = false
    ): Pair<List<FileNodeItem>, List<DownloadedTrack>> =
        coordinator.getDirectoryContents(path, libraryTracks, forceRefresh)

    fun invalidateCache() {
        coordinator.invalidateCache()
    }
}
