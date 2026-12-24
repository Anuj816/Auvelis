package com.anuj.obsidian.util

import android.content.Intent
import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.ObsidianViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Parses Auvelis deep links and routes them to the appropriate ViewModel action.
 *
 * Supported schemes:
 *   auvelis://track/<trackId>        -> play a specific track by its DownloadedTrack id
 *   auvelis://playlist/<playlistId>  -> open/play a specific playlist
 *   auvelis://album/<albumName>      -> search/open an album
 *   auvelis://artist/<artistName>    -> search/open an artist
 *   https://auvelis.app/track/<id>   -> web equivalent of auvelis://track/<id>
 *   https://auvelis.app/playlist/<id>-> web equivalent of auvelis://playlist/<id>
 *
 * The handler is intentionally side-effect free: it returns a [DeepLinkAction] enum that
 * the caller (ObsidianIntentHandlerEffect or ObsidianViewModel) executes against the UI layer.
 */
sealed class DeepLinkAction {
    data class PlayTrack(val trackId: Long, val showFullPlayer: Boolean = true) : DeepLinkAction()
    data class OpenPlaylist(val playlistId: Long) : DeepLinkAction()
    data class SearchAlbum(val albumName: String) : DeepLinkAction()
    data class SearchArtist(val artistName: String) : DeepLinkAction()
    object Invalid : DeepLinkAction()
}

object DeepLinkHandler {
    private const val TAG = "DeepLinkHandler"

    /**
     * Parses an incoming [Intent] and returns the matching [DeepLinkAction], or
     * [DeepLinkAction.Invalid] if the intent is not an Auvelis deep link.
     */
    fun parseIntent(intent: Intent?): DeepLinkAction {
        val uri = intent?.data ?: return DeepLinkAction.Invalid
        val scheme = uri.scheme ?: return DeepLinkAction.Invalid
        val host = uri.host ?: return DeepLinkAction.Invalid
        val segments = uri.pathSegments

        // auvelis://track/<id>  vs  https://auvelis.app/track/<id>
        val kind: String
        val rawValue: String?
        when (scheme) {
            "auvelis" -> {
                kind = host
                rawValue = segments.firstOrNull()
            }
            "https", "http" -> {
                if (host != "auvelis.app" && host != "www.auvelis.app") return DeepLinkAction.Invalid
                kind = segments.getOrNull(0) ?: return DeepLinkAction.Invalid
                rawValue = segments.getOrNull(1)
            }
            else -> return DeepLinkAction.Invalid
        }

        val value = rawValue ?: return DeepLinkAction.Invalid
        return when (kind) {
            "track" -> value.toLongOrNull()?.takeIf { it > 0L }
                ?.let { DeepLinkAction.PlayTrack(trackId = it) } ?: DeepLinkAction.Invalid
            "playlist" -> value.toLongOrNull()?.takeIf { it > 0L }
                ?.let { DeepLinkAction.OpenPlaylist(playlistId = it) } ?: DeepLinkAction.Invalid
            "album" -> value.trim().takeIf { it.length in 1..200 }
                ?.let { DeepLinkAction.SearchAlbum(albumName = it) } ?: DeepLinkAction.Invalid
            "artist" -> value.trim().takeIf { it.length in 1..200 }
                ?.let { DeepLinkAction.SearchArtist(artistName = it) } ?: DeepLinkAction.Invalid
            else -> DeepLinkAction.Invalid
        }
    }

    /**
     * Executes a parsed [DeepLinkAction] against the [ObsidianViewModel].
     */
    fun execute(
        action: DeepLinkAction,
        viewModel: ObsidianViewModel
    ) {
        when (action) {
            is DeepLinkAction.PlayTrack -> {
                fun playNow(track: DownloadedTrack) {
                    viewModel.playTrack(track)
                    if (action.showFullPlayer) {
                        viewModel.showFullPlayer(true)
                    }
                }
                val track = viewModel.tracks.value.firstOrNull { it.id == action.trackId }
                when {
                    track != null -> playNow(track)
                    // Cold start: tracks flow is still empty (stateIn Lazily before Room
                    // emits). Defer instead of silently dropping the intent.
                    viewModel.tracks.value.isEmpty() -> {
                        com.anuj.obsidian.ObsidianApplication.applicationScope.launch {
                            val loaded = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                                viewModel.tracks.first { it.isNotEmpty() }
                            }
                            val deferred = loaded?.firstOrNull { it.id == action.trackId }
                            if (deferred != null) {
                                playNow(deferred)
                            } else {
                                Log.w(TAG, "Deep link: track id=${action.trackId} not in library (after load)")
                            }
                        }
                    }
                    else -> Log.w(TAG, "Deep link: track id=${action.trackId} not in library")
                }
                Log.i(TAG, "Deep link: play track id=${action.trackId}")
            }
            is DeepLinkAction.OpenPlaylist -> {
                val playlist = viewModel.playlists.value.firstOrNull { it.id == action.playlistId }
                when {
                    playlist != null -> {
                        viewModel.playPlaylist(action.playlistId)
                        viewModel.setTab(AppTab.LIBRARY)
                    }
                    viewModel.playlists.value.isEmpty() -> {
                        com.anuj.obsidian.ObsidianApplication.applicationScope.launch {
                            val loaded = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                                viewModel.playlists.first { it.isNotEmpty() }
                            }
                            if (loaded?.any { it.id == action.playlistId } == true) {
                                viewModel.playPlaylist(action.playlistId)
                                viewModel.setTab(AppTab.LIBRARY)
                            } else {
                                Log.w(TAG, "Deep link: playlist id=${action.playlistId} not found (after load)")
                            }
                        }
                    }
                    else -> Log.w(TAG, "Deep link: playlist id=${action.playlistId} not found")
                }
            }
            is DeepLinkAction.SearchAlbum -> {
                viewModel.setGlobalSearchQuery(action.albumName)
                viewModel.executeSearch()
                viewModel.setTab(AppTab.HOME)
                Log.i(TAG, "Deep link: searching album '${action.albumName}'")
            }
            is DeepLinkAction.SearchArtist -> {
                viewModel.setGlobalSearchQuery(action.artistName)
                viewModel.executeSearch()
                viewModel.setTab(AppTab.HOME)
                Log.i(TAG, "Deep link: searching artist '${action.artistName}'")
            }
            DeepLinkAction.Invalid -> {
                Log.w(TAG, "Deep link: invalid or unsupported intent")
            }
        }
    }
}

/**
 * Builds an Auvelis deep link URL for a track, suitable for sharing to social apps
 * (Discord, WhatsApp, Instagram, etc.) so recipients can open the track directly.
 */
fun buildTrackDeepLink(trackId: Long): String {
    return "auvelis://track/$trackId"
}

/**
 * Builds an Auvelis deep link URL for a playlist, suitable for sharing.
 */
fun buildPlaylistDeepLink(playlistId: Long): String {
    return "auvelis://playlist/$playlistId"
}
