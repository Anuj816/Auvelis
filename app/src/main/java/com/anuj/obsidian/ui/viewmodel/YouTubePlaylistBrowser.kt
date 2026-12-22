package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.remote.YouTubePlaylistLink
import com.anuj.obsidian.data.remote.youtubeplaylist.UnavailableYouTubePlaylistPageSource
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistEntry
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistPageSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide bridge between the link handler (which opens a playlist) and the Compose host
 * that renders it. Browsing state lives here; playback stays with the player/queue owners.
 */
internal object YouTubePlaylistBrowser {
    private var pageSource: YouTubePlaylistPageSource = UnavailableYouTubePlaylistPageSource
    private val controller = YouTubePlaylistBrowserController(
        pageSourceProvider = { pageSource }
    )

    val state: StateFlow<YouTubePlaylistUiState> = controller.state

    fun open(
        link: YouTubePlaylistLink,
        scope: CoroutineScope,
        pageSource: YouTubePlaylistPageSource,
        playback: YouTubePlaylistPlayback
    ) {
        this.pageSource = pageSource
        controller.open(link, scope, playback)
    }

    fun close() = controller.close()
    fun retry() = controller.retry()
    fun loadMore() = controller.loadMore()
    fun setFilter(query: String) = controller.setFilter(query)
    fun playAll() = controller.playAll()
    fun shuffle() = controller.shuffle()
    fun addToQueue() = controller.addToQueue()
    fun addEntryToQueue(entry: YouTubePlaylistEntry) = controller.addEntryToQueue(entry)
    fun playEntry(entry: YouTubePlaylistEntry) = controller.playEntry(entry)
}
