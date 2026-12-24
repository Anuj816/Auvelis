package com.anuj.obsidian.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry

/**
 * Dedicated factory for constructing Media3 [MediaItem] instances with artwork resolution,
 * HTTPS artwork upgrading, adaptive stream MIME type inference (HLS `.m3u8` / DASH `.mpd`),
 * and virtual CUE sheet sub-track clipping configurations.
 */
@OptIn(UnstableApi::class)
object ObsidianMediaItemFactory {

    fun inferStreamMimeType(uri: Uri): String? {
        val uriString = uri.toString().lowercase()
        return when {
            uriString.contains(".m3u8") || uriString.contains("mpegurl") ->
                MimeTypes.APPLICATION_M3U8
            uriString.contains(".mpd") || uriString.contains("dash+xml") ->
                MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    fun buildCanonicalArtworkUri(track: DownloadedTrack): String {
        // No path/art params: this URI is exposed to every browsing MediaSession client,
        // so it must not leak absolute file paths or signed art URLs. The bitmap loader
        // resolves the track by id from the DB.
        return "obsidian://art?trackId=${track.id}" +
            "&title=${Uri.encode(track.title)}" +
            "&artist=${Uri.encode(track.artist)}"
    }

    fun resolveArtworkUriString(context: Context, track: DownloadedTrack): String {
        return buildCanonicalArtworkUri(track)
    }

    fun buildMediaItem(context: Context, entry: QueueEntry, uri: Uri): MediaItem {
        val track = entry.track
        val mediaId = entry.entryId
        val resolvedArtUri = buildCanonicalArtworkUri(track)

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)

        try {
            metadataBuilder.setArtworkUri(Uri.parse(resolvedArtUri))
        } catch (e: Exception) {
            ObsidianCrashLogger.logWarning("ObsidianMediaItemFactory", "Failed to set artworkUri for ${track.title}: ${e.message}")
        }

        val mediaItemBuilder = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(mediaId)
            .setMediaMetadata(metadataBuilder.build())
            .setTag(entry)

        if (ObsidianCacheDataSourceFactory.shouldUseDiskCacheForUri(uri)) {
            mediaItemBuilder.setCustomCacheKey(ObsidianCacheDataSourceFactory.buildTrackCacheKey(track))
        }

        inferStreamMimeType(uri)?.let { mimeType ->
            mediaItemBuilder.setMimeType(mimeType)
        }

        if (track.isVirtualCueTrack && (track.cueDurationMs > 0L || track.cueStartOffsetMs > 0L)) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(track.cueStartOffsetMs.coerceAtLeast(0L))
                .setStartsAtKeyFrame(false)
            if (track.cueDurationMs > 0L) {
                clipBuilder.setEndPositionMs(track.cueStartOffsetMs.coerceAtLeast(0L) + track.cueDurationMs)
            }
            mediaItemBuilder.setClippingConfiguration(clipBuilder.build())
        }

        return mediaItemBuilder.build()
    }

    fun buildMediaItem(
        context: Context,
        track: DownloadedTrack,
        uri: Uri,
        existingEntry: QueueEntry? = null
    ): MediaItem {
        val entry = existingEntry?.takeIf { it.track.id == track.id } ?: track.toQueueEntry()
        return buildMediaItem(context, entry, uri)
    }
}
