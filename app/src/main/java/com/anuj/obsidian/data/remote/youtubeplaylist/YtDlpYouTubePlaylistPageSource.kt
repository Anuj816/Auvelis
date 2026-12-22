package com.anuj.obsidian.data.remote.youtubeplaylist

import com.anuj.obsidian.data.remote.YouTubePlaylistLink
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpExtractResponse
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import kotlinx.coroutines.CancellationException

/**
 * Bridges the playlist browser to the existing embedded yt-dlp extractor. No new YouTube
 * extraction is implemented here: it only maps [YtDlpEngine.extractPlaylistPage] output.
 */
internal class YtDlpYouTubePlaylistPageSource(
    private val engine: YtDlpEngine
) : YouTubePlaylistPageSource {

    override suspend fun loadPage(
        link: YouTubePlaylistLink,
        pageStart: Int,
        pageSize: Int
    ): YouTubePlaylistLoadResult {
        val response = try {
            engine.extractPlaylistPage(
                url = link.playlistUrl,
                startIndex = pageStart,
                limit = pageSize
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return YouTubePlaylistLoadResult.Failure(
                message = e.message?.takeIf { it.isNotBlank() } ?: "Could not load playlist",
                isTransient = true
            )
        }

        if (response.errorKind == YtDlpErrorKind.CANCELLED) {
            return YouTubePlaylistLoadResult.Cancelled
        }
        if (!response.ok) {
            return failureFor(response)
        }
        if (!response.isPlaylist) {
            return YouTubePlaylistLoadResult.Failure(
                message = "This link did not resolve to a playlist.",
                isTransient = false
            )
        }

        val details = YouTubePlaylistDetails(
            playlistId = response.playlistId.ifBlank { link.playlistId },
            title = response.playlistTitle.ifBlank { "YouTube Playlist" },
            channel = response.playlistChannel,
            description = response.playlistDescription,
            thumbnailUrl = response.playlistThumbnailUrl,
            trackCount = response.playlistTrackCount,
            lastUpdatedEpochSeconds = response.playlistLastUpdatedEpochSeconds,
            providerLabel = link.providerLabel
        )
        val entries = response.tracks.mapIndexed { index, track ->
            YouTubePlaylistEntry(
                position = track.playlistIndex.takeIf { it > 0 } ?: (pageStart + index),
                track = track,
                unavailableReason = unavailableReason(track)
            )
        }

        if (entries.isEmpty() && !response.playlistEmpty) {
            // A page past the end ends the list; page 1 with nothing is a failed extraction,
            // never a successfully loaded empty playlist.
            return if (pageStart > 1) {
                YouTubePlaylistLoadResult.Success(
                    YouTubePlaylistPage(
                        details = details,
                        entries = emptyList(),
                        pageStart = pageStart,
                        hasMore = false
                    )
                )
            } else {
                YouTubePlaylistLoadResult.Failure(
                    message = "No tracks could be loaded from this playlist.",
                    isTransient = true
                )
            }
        }

        return YouTubePlaylistLoadResult.Success(
            YouTubePlaylistPage(
                details = details,
                entries = entries,
                pageStart = response.playlistPageStart.takeIf { it > 0 } ?: pageStart,
                hasMore = response.playlistHasMore,
                isEmpty = response.playlistEmpty
            )
        )
    }

    private fun failureFor(response: YtDlpExtractResponse): YouTubePlaylistLoadResult.Failure {
        val message = when (response.errorKind) {
            YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE -> "This playlist is private, deleted, or unavailable."
            YtDlpErrorKind.HTTP_404 -> "This playlist was not found."
            YtDlpErrorKind.AUTH_REQUIRED -> "This playlist requires sign-in and cannot be browsed."
            YtDlpErrorKind.AGE_RESTRICTED -> "This playlist is age-restricted and cannot be browsed."
            YtDlpErrorKind.GEO_RESTRICTED -> "This playlist is not available in your region."
            YtDlpErrorKind.RUNTIME_UNAVAILABLE -> "YouTube extraction is unavailable right now."
            YtDlpErrorKind.HTTP_429 -> "YouTube rate-limited the request. Try again in a moment."
            else -> response.errorMessage
                .takeIf { it.isNotBlank() }
                ?: response.errorKind.userMessage.takeIf { it.isNotBlank() }
                ?: "Could not load playlist"
        }
        val retryable = when (response.errorKind) {
            YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE,
            YtDlpErrorKind.AUTH_REQUIRED,
            YtDlpErrorKind.AGE_RESTRICTED,
            YtDlpErrorKind.GEO_RESTRICTED,
            YtDlpErrorKind.DRM_PROTECTED,
            YtDlpErrorKind.LIVE_UNSUPPORTED,
            YtDlpErrorKind.HTTP_404 -> false
            else -> true
        }
        return YouTubePlaylistLoadResult.Failure(message = message, isTransient = retryable)
    }

    private fun unavailableReason(track: YtDlpTrackInfo): String {
        val title = track.title.trim()
        val bracketedUnavailable = title.startsWith("[") && title.endsWith("]") &&
            (title.contains("private", true) || title.contains("deleted", true) ||
                title.contains("unavailable", true) || title.contains("removed", true))
        return when {
            bracketedUnavailable -> "Unavailable"
            track.isLive -> "Live stream"
            track.isUpcoming -> "Upcoming"
            track.availability.equals("private", true) -> "Private"
            track.availability.equals("premium", true) ||
                track.availability.equals("subscriber_only", true) -> "Members only"
            track.availability.equals("needs_auth", true) -> "Sign-in required"
            track.title.isBlank() -> "Unavailable"
            track.videoId.isBlank() && track.webpageUrl.isBlank() -> "Unavailable"
            else -> ""
        }
    }
}
