package com.anuj.obsidian.data.remote.youtubeplaylist

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.YouTubePlaylistLink
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo

/**
 * Same song found on another enabled provider when the native YouTube entry is dead.
 * [playableItem] keeps the entry's original title/artist/album metadata and carries the
 * substituted provider + stream honestly.
 */
internal data class YouTubePlaylistAlternateMatch(
    val playableItem: SearchResultItem
) {
    val providerLabel: String get() = playableItem.provider
}

/**
 * One row of a YouTube playlist in its original position. Unavailable rows stay in the list
 * (marked with [unavailableReason]) so the displayed order never silently changes; every
 * playback action filters them out instead.
 */
internal data class YouTubePlaylistEntry(
    val position: Int,
    val track: YtDlpTrackInfo,
    val unavailableReason: String = "",
    val alternate: YouTubePlaylistAlternateMatch? = null
) {
    val isAvailable: Boolean
        get() = unavailableReason.isBlank() &&
            track.title.isNotBlank() &&
            (track.videoId.isNotBlank() || track.webpageUrl.isNotBlank())

    /** Native availability OR a verified same-song substitute from another provider. */
    val isPlayable: Boolean
        get() = isAvailable || alternate != null

    val stableKey: String
        get() = if (track.videoId.isNotBlank()) "yt_${track.videoId}" else "pos_$position"

    val displayTitle: String
        get() = track.title.ifBlank { "Unavailable video" }

    val displayArtist: String
        get() = track.artist.ifBlank { track.channel }
}

internal data class YouTubePlaylistDetails(
    val playlistId: String,
    val title: String,
    val channel: String = "",
    val description: String = "",
    val thumbnailUrl: String = "",
    val trackCount: Int = 0,
    val lastUpdatedEpochSeconds: Long = 0L,
    val providerLabel: String = "YouTube"
)

internal data class YouTubePlaylistPage(
    val details: YouTubePlaylistDetails,
    val entries: List<YouTubePlaylistEntry>,
    val pageStart: Int,
    val hasMore: Boolean,
    val isEmpty: Boolean = false
)

internal sealed interface YouTubePlaylistLoadResult {
    data class Success(val page: YouTubePlaylistPage) : YouTubePlaylistLoadResult
    data class Failure(val message: String, val isTransient: Boolean = true) : YouTubePlaylistLoadResult
    data object Cancelled : YouTubePlaylistLoadResult
}

/** Loads one page of a playlist. Implemented over the existing yt-dlp extraction pipeline. */
internal interface YouTubePlaylistPageSource {
    suspend fun loadPage(link: YouTubePlaylistLink, pageStart: Int, pageSize: Int): YouTubePlaylistLoadResult
}

internal data class YouTubePlaylistSnapshot(
    val details: YouTubePlaylistDetails,
    val entries: List<YouTubePlaylistEntry>,
    val nextPageStart: Int,
    val hasMore: Boolean,
    val savedAtMillis: Long
)

/**
 * Per-playlist cache so reopening a playlist paints instantly and a failed refresh keeps the
 * last good data. In-memory (process lifetime) is enough for browsing; see the shortcut note
 * in [InMemoryYouTubePlaylistCache].
 */
internal interface YouTubePlaylistCache {
    fun get(playlistId: String): YouTubePlaylistSnapshot?
    fun put(snapshot: YouTubePlaylistSnapshot)
}

internal class InMemoryYouTubePlaylistCache(
    private val maxPlaylists: Int = 8
) : YouTubePlaylistCache {
    // shortcut: session-scoped cache only; add disk persistence if playlists must survive process death.
    private val store = object : LinkedHashMap<String, YouTubePlaylistSnapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, YouTubePlaylistSnapshot>?): Boolean =
            size > maxPlaylists
    }

    override fun get(playlistId: String): YouTubePlaylistSnapshot? =
        synchronized(store) { store[playlistId] }

    override fun put(snapshot: YouTubePlaylistSnapshot) {
        synchronized(store) { store[snapshot.details.playlistId] = snapshot }
    }
}

internal object UnavailableYouTubePlaylistPageSource : YouTubePlaylistPageSource {
    override suspend fun loadPage(
        link: YouTubePlaylistLink,
        pageStart: Int,
        pageSize: Int
    ): YouTubePlaylistLoadResult =
        YouTubePlaylistLoadResult.Failure("YouTube extraction is unavailable right now.", isTransient = true)
}
