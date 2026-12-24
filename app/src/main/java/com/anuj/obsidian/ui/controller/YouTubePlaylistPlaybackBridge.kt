package com.anuj.obsidian.ui.controller

import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.youtubeplaylist.YouTubePlaylistEntry
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.viewmodel.YouTubePlaylistPlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turns explicit playlist-browser actions into the app's existing playback operations:
 * Play All/Shuffle reuse [playWholePlaylist], Add to Queue reuses the album queue path, and a
 * tapped row starts a playlist playback context at that row. Browsing itself never calls this.
 */
internal class YouTubePlaylistPlaybackBridge(
    private val scope: CoroutineScope,
    private val searchPlaybackCoordinator: SearchPlaybackCoordinator,
    private val playerManager: AudioPlayerManager,
    private val queueController: QueueController,
    private val playWholePlaylist: (List<SearchResultItem>, Boolean) -> Unit,
    private val queueAlbum: (List<SearchResultItem>) -> Unit,
    private val showFullPlayer: (Boolean) -> Unit,
    private val syncPlayerState: () -> Unit,
    private val showToast: (String) -> Unit
) : YouTubePlaylistPlayback {

    /**
     * Maps playable rows (native OR revived through another provider) to playback items.
     * Substituted rows keep their original metadata and carry the alternate provider's stream.
     */
    private suspend fun toItems(entries: List<YouTubePlaylistEntry>): List<SearchResultItem> =
        withContext(Dispatchers.IO) {
            val playable = entries.filter { it.isPlayable }
            if (playable.isEmpty()) return@withContext emptyList()
            val enabledIds = MusicApiService.getEnabledExtensionIds()
            val nativeEntries = playable.filter { it.alternate == null }
            val nativeItems = if (nativeEntries.isEmpty()) {
                emptyList()
            } else {
                UnifiedTrackCandidateStore.registerYtDlpTracks(
                    tracks = nativeEntries.map { it.track },
                    enabledIds = enabledIds
                )
            }
            var nativeIndex = 0
            playable.map { entry ->
                val alternate = entry.alternate
                if (alternate != null) alternate.playableItem else nativeItems[nativeIndex++]
            }
        }

    override fun playAll(entries: List<YouTubePlaylistEntry>, playlistId: String) {
        scope.launch(Dispatchers.Main) {
            val items = toItems(entries)
            if (items.isEmpty()) {
                showToast("No playable tracks in this playlist")
                return@launch
            }
            playWholePlaylist(items, false)
        }
    }

    override fun shuffle(entries: List<YouTubePlaylistEntry>, playlistId: String) {
        scope.launch(Dispatchers.Main) {
            val items = toItems(entries)
            if (items.isEmpty()) {
                showToast("No playable tracks in this playlist")
                return@launch
            }
            // Existing shuffle semantics; the browser's stored order is never rewritten.
            playWholePlaylist(items, true)
        }
    }

    override fun addToQueue(entries: List<YouTubePlaylistEntry>, playlistId: String) {
        scope.launch(Dispatchers.Main) {
            val items = toItems(entries)
            if (items.isEmpty()) {
                showToast("No tracks to add")
                return@launch
            }
            val existingIds = buildSet {
                queueController.explicitQueue.value.forEach { add(it.id) }
                playerManager.getUpcomingTracks(maxCount = 500).forEach { add(it.id) }
            }
            val fresh = items
                .map { item ->
                    item to DownloadedTrack.generatePseudoId(
                        title = item.title,
                        artist = item.artist,
                        key = item.id.ifBlank { item.streamUrl }
                    )
                }
                .filter { (_, pseudoId) -> pseudoId !in existingIds }
                .distinctBy { (_, pseudoId) -> pseudoId }
                .map { (item, _) -> item }
            if (fresh.isEmpty()) {
                showToast("Already in queue")
                return@launch
            }
            // Appends to the explicit queue only; never interrupts what is playing.
            queueAlbum(fresh)
        }
    }

    override fun playEntry(
        entry: YouTubePlaylistEntry,
        context: List<YouTubePlaylistEntry>,
        playlistId: String
    ) {
        scope.launch(Dispatchers.Main) {
            val available = context.filter { it.isPlayable }
            val targetIndex = available.indexOfFirst { it.stableKey == entry.stableKey }
            if (targetIndex < 0) return@launch
            val items = toItems(available)
            val target = items.getOrNull(targetIndex) ?: return@launch
            val streamUrl = withContext(Dispatchers.IO) {
                searchPlaybackCoordinator.resolveStreamUrl(target)
            }
            if (streamUrl.isNullOrBlank()) {
                showToast("Could not resolve a stream for ${target.title}")
                return@launch
            }
            val track = searchPlaybackCoordinator.convertSearchResultToTrack(target, streamUrl)
            playerManager.registerDirectStreamUrl(track, streamUrl)
            val contextTracks = items.mapIndexed { index, item ->
                if (index == targetIndex) {
                    // Keep the already-resolved stream at the tapped position so context entry == target.
                    track
                } else {
                    val direct = item.streamUrl
                        .split(",")
                        .map { it.trim() }
                        .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                        .orEmpty()
                    searchPlaybackCoordinator.convertSearchResultToTrack(item, direct)
                }
            }
            showFullPlayer(true)
            playerManager.playTrack(
                track = track,
                directStreamUrl = streamUrl,
                contextTracks = contextTracks,
                sourceType = PlaybackSourceType.PLAYLIST,
                sourceId = "yt_playlist_$playlistId"
            )
            syncPlayerState()
        }
    }
}
