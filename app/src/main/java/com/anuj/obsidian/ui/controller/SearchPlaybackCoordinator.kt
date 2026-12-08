package com.anuj.obsidian.ui.controller

import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class SearchPlaybackCoordinator {
    private val streamCache = ConcurrentHashMap<String, String>()

    internal fun cacheSize(): Int = streamCache.size

    private fun putStreamCache(key: String, value: String) {
        if (streamCache.size >= MAX_STREAM_CACHE_ENTRIES && !streamCache.containsKey(key)) {
            val iterator = streamCache.keys.iterator()
            var removed = 0
            val targetRemovals = MAX_STREAM_CACHE_ENTRIES / 4
            while (iterator.hasNext() && removed < targetRemovals) {
                iterator.next()
                iterator.remove()
                removed++
            }
        }
        streamCache[key] = value
    }

    fun prewarmStreamUrl(item: SearchResultItem, primaryUrl: String) {
        if (primaryUrl.isNotBlank()) {
            val cacheKey = "${item.id}_${item.title}_${item.artist}"
            putStreamCache(cacheKey, primaryUrl)
        }
    }

    fun invalidateStreamCache(item: SearchResultItem) {
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        streamCache.remove(cacheKey)
    }

    suspend fun resolveStreamUrl(
        item: SearchResultItem
    ): String? = withContext(Dispatchers.IO) {
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        streamCache[cacheKey]?.let { cached ->
            if (cached.isNotBlank()) {
                Log.d("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): streamUrl=SET (cached)")
                return@withContext cached
            }
        }

        val immediateCandidate = item.streamUrl
            .split(",")
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }

        if (!immediateCandidate.isNullOrBlank() &&
            (immediateCandidate.contains("saavncdn.com") || immediateCandidate.contains("jamendo.com"))
        ) {
            putStreamCache(cacheKey, immediateCandidate)
            return@withContext immediateCandidate
        }

        val enabledIds = MusicApiService.getEnabledExtensionIds()
        val hasPlayableProvider = "jiosaavn" in enabledIds || "soundcloud" in enabledIds
        val isRestrictedYouTubeOnly = item.id.startsWith("ytm_") && !hasPlayableProvider
        if (item.isMetadataOnly && item.streamUrl.isBlank() && (isRestrictedYouTubeOnly || !hasPlayableProvider)) {
            Log.w("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): item is metadata-only without active stream provider, streamUrl=EMPTY")
            return@withContext null
        }

        // Try candidate stream URLs or on-demand verified resolution for catalog/playlist tracks
        val workingUrl = withTimeoutOrNull(9500L) {
            try {
                val selected = MusicApiService.selectFirstWorkingStreamUrl(item.copy(isMetadataOnly = false))
                if (selected.isNotBlank() && MusicApiService.isSafeFullLengthUrl(selected)) {
                    selected
                } else {
                    MusicApiService.resolveFullLengthStreamUrl(
                        title = item.title,
                        artist = item.artist,
                        album = item.album,
                        durationSeconds = item.durationSeconds,
                        artistId = item.artistId,
                        trackId = item.id,
                        isrc = item.isrc,
                        providerSource = item.provider
                    ).split(",")
                        .map { it.trim() }
                        .firstOrNull { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                }
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SearchPlaybackCoordinator.resolveStreamUrl")
                null
            }
        }

        val finalUrl = workingUrl?.takeIf { it.isNotBlank() } ?: immediateCandidate

        if (!finalUrl.isNullOrBlank()) {
            putStreamCache(cacheKey, finalUrl)
            Log.i("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): streamUrl=SET (host=${runCatching { java.net.URI(finalUrl).host }.getOrNull() ?: "local"})")
        } else {
            Log.w("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): streamUrl=EMPTY")
        }
        finalUrl
    }

    fun convertSearchResultToTrack(item: SearchResultItem, streamUrl: String): DownloadedTrack {
        val primaryUrl = streamUrl
            .split(",")
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() }
            ?: ""
        val generatedId = DownloadedTrack.generatePseudoId(item.title, item.artist, item.id.ifBlank { primaryUrl })
        return DownloadedTrack(
            id = generatedId,
            title = item.title,
            artist = item.artist,
            album = item.album.ifBlank { "Single / Stream" },
            durationSeconds = if (item.durationSeconds > 0) item.durationSeconds else 0,
            format = if (primaryUrl.endsWith(".flac", ignoreCase = true)) "FLAC" else if (primaryUrl.endsWith(".mp3", ignoreCase = true)) "MP3" else "FLAC",
            bitDepth = item.bitDepth.ifBlank { "16-bit" },
            sampleRate = item.sampleRate.ifBlank { "44.1 kHz" },
            bitrateKbps = 0,
            albumArtUrl = item.coverUrl,
            localFilePath = primaryUrl,
            fileSizeMb = 0f,
            lyrics = "",
            isrc = item.isrc,
            releaseDate = item.releaseYear,
            genre = "UNKNOWN",
            trackNumber = item.trackNumber,
            discNumber = 1,
            providerSource = item.provider.ifBlank { "Lossless" },
            isFavorite = false,
            dateAddedTimestamp = System.currentTimeMillis(),
            tagsLoaded = true
        )
    }

    fun clearCache() {
        streamCache.clear()
    }

    companion object {
        const val MAX_STREAM_CACHE_ENTRIES = 256
    }
}
