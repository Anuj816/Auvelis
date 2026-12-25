package com.anuj.obsidian.ui.controller

import android.util.Log
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

class SearchPlaybackCoordinator {
    private data class CachedStreamEntry(
        val url: String,
        val cachedAtMs: Long
    )

    private val streamCache = ConcurrentHashMap<String, CachedStreamEntry>()

    private sealed interface SharedResolution {
        data class Success(val url: String) : SharedResolution
        data object RetryIndependently : SharedResolution
    }

    // Single-flight: concurrent resolutions of the same item (same exclusions) share one in-flight
    // result instead of running the same provider probes twice. Only successes are shared; a
    // failure or a cancelled owner is marked RetryIndependently so no caller inherits another
    // caller's transient error.
    private val inFlightResolutions = ConcurrentHashMap<String, CompletableDeferred<SharedResolution>>()

    @Volatile
    var lastResolutionError: String? = null
        private set

    internal fun cacheSize(): Int = streamCache.size

    private fun putStreamCache(key: String, value: String, nowMs: Long = System.currentTimeMillis()) {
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
        streamCache[key] = CachedStreamEntry(url = value, cachedAtMs = nowMs)
    }

    internal fun putStreamCacheForTesting(item: SearchResultItem, url: String, cachedAtMs: Long) {
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        putStreamCache(cacheKey, url, cachedAtMs)
    }

    /**
     * Best already-known stream URL (valid cache entry or the item's own
     * immediate candidate) with zero network work — lets queue/play-next
     * enqueue instantly; full resolution upgrades the registered URL in
     * the background and playback re-resolves at play time regardless.
     */
    fun immediateStreamUrl(item: SearchResultItem): String? {
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        val nowMs = System.currentTimeMillis()
        streamCache[cacheKey]?.let { entry ->
            val cached = entry.url.trim()
            if (cached.isNotBlank()) {
                val valid = if (cached.startsWith("file:", ignoreCase = true)) {
                    val file = runCatching { File(URI(cached)) }.getOrNull()
                    file != null && TempAudioCacheManager.validateCachedAudioFile(file, item.durationSeconds)
                } else {
                    (nowMs - entry.cachedAtMs) < streamCacheTtlFor(cached) &&
                        UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(cached, nowMs / 1000L)
                }
                if (valid) return cached
            }
        }
        return item.streamUrl.split(",")
            .map { it.trim() }
            .firstOrNull {
                it.isNotBlank() && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it, nowMs / 1000L)
            }
    }

    // googlevideo URL expiry is carried in the URL itself (validated on
    // every cache hit), so YT entries can safely live far longer than
    // generic CDN URLs — avoids 20-min forced re-extractions abroad.
    private fun streamCacheTtlFor(url: String): Long =
        if (url.contains("googlevideo.com", ignoreCase = true)) YOUTUBE_STREAM_CACHE_TTL_MS
        else REMOTE_STREAM_CACHE_TTL_MS

    fun prewarmStreamUrl(item: SearchResultItem, primaryUrl: String) {
        val trimmed = primaryUrl.trim()
        if (trimmed.isNotBlank() && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(trimmed)) {
            val cacheKey = "${item.id}_${item.title}_${item.artist}"
            putStreamCache(cacheKey, trimmed)
        }
    }

    fun invalidateStreamCache(item: SearchResultItem) {
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        streamCache.remove(cacheKey)
    }

    fun invalidateStreamUrl(failedUrl: String) {
        val target = failedUrl.trim()
        if (target.isBlank()) return
        streamCache.entries.removeIf { it.value.url.trim() == target }
        com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.invalidateStreamUrl(target)
    }

    suspend fun resolveStreamUrl(
        item: SearchResultItem,
        excludedUrls: Set<String> = emptySet(),
        excludedProviders: Set<String> = emptySet()
    ): String? {
        val normalizedExcludedForKey = excludedUrls.map { it.trim() }.filter { it.isNotBlank() }.sorted()
        val flightKey = "${item.id}_${item.title}_${item.artist}\u0000" +
            normalizedExcludedForKey.joinToString(",") + "\u0000" +
            excludedProviders.map { it.trim().lowercase() }.filter { it.isNotBlank() }.sorted().joinToString(",")
        var isOwner = false
        val shared = inFlightResolutions.computeIfAbsent(flightKey) {
            isOwner = true
            CompletableDeferred()
        }
        if (!isOwner) {
            val sharedOutcome = shared.await()
            if (sharedOutcome is SharedResolution.Success) {
                return sharedOutcome.url
            }
        }
        try {
            val resolved = resolveStreamUrlInternal(item, excludedUrls, excludedProviders)
            shared.complete(
                if (resolved != null) SharedResolution.Success(resolved) else SharedResolution.RetryIndependently
            )
            return resolved
        } catch (ce: CancellationException) {
            shared.complete(SharedResolution.RetryIndependently)
            throw ce
        } catch (t: Throwable) {
            shared.complete(SharedResolution.RetryIndependently)
            throw t
        } finally {
            inFlightResolutions.remove(flightKey, shared)
        }
    }

    private suspend fun resolveStreamUrlInternal(
        item: SearchResultItem,
        excludedUrls: Set<String>,
        excludedProviders: Set<String>
    ): String? = withContext(Dispatchers.IO) {
        lastResolutionError = null
        val normalizedExcluded = excludedUrls.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val cacheKey = "${item.id}_${item.title}_${item.artist}"
        val nowMs = System.currentTimeMillis()
        streamCache[cacheKey]?.let { entry ->
            val cached = entry.url.trim()
            if (cached.isNotBlank() && cached !in normalizedExcluded) {
                val validCache = if (cached.startsWith("file:", ignoreCase = true)) {
                    val file = runCatching { File(URI(cached)) }.getOrNull()
                    file != null && TempAudioCacheManager.validateCachedAudioFile(file, item.durationSeconds)
                } else {
                    val withinTtl = (nowMs - entry.cachedAtMs) < streamCacheTtlFor(cached)
                    withinTtl && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(cached, nowMs / 1000L)
                }
                if (validCache) {
                    Log.d("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl(trackId=${item.id}): streamUrl=SET (cached)")
                    return@withContext cached
                } else {
                    streamCache.remove(cacheKey)
                }
            } else if (cached in normalizedExcluded) {
                streamCache.remove(cacheKey)
            }
        }

        val immediateCandidate = item.streamUrl
            .split(",")
            .map { it.trim() }
            .firstOrNull {
                it !in normalizedExcluded &&
                    UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it, nowMs / 1000L)
            }

        if (!immediateCandidate.isNullOrBlank() &&
            excludedProviders.isEmpty() &&
            (immediateCandidate.contains("saavncdn.com") || immediateCandidate.contains("jamendo.com"))
        ) {
            putStreamCache(cacheKey, immediateCandidate)
            return@withContext immediateCandidate
        }

        if (ObsidianApplication.isInitialized) {
            val outcome = UnifiedExtractionCoordinator.resolveForPlayback(
                context = ObsidianApplication.instance,
                item = item,
                excludedUrls = normalizedExcluded,
                excludedProviders = excludedProviders
            )
            when (outcome) {
                is UnifiedExtractionCoordinator.PlaybackResolution.Success -> {
                    if (outcome.playableUriOrUrl.isNotBlank()) {
                        putStreamCache(cacheKey, outcome.playableUriOrUrl)
                        Log.i("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl(trackId=${item.id}): resolved via ${outcome.providerLabel} (cached=${outcome.fromCache})")
                        return@withContext outcome.playableUriOrUrl
                    }
                }
                is UnifiedExtractionCoordinator.PlaybackResolution.Failure -> {
                    val safeMsg = com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier.sanitizeDiagnosticMessage(outcome.message)
                    lastResolutionError = safeMsg.ifBlank { outcome.errorCategory.userMessage }
                    Log.w("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl(trackId=${item.id}) failed (${outcome.errorCategory.code}): $lastResolutionError")
                    if (immediateCandidate.isNullOrBlank()) {
                        return@withContext null
                    }
                }
            }
        }

        val enabledIds = MusicApiService.getEnabledExtensionIds()
        val hasPlayableProvider = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        if (item.isMetadataOnly && item.streamUrl.isBlank() && !hasPlayableProvider) {
            Log.w("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): item is metadata-only without active stream provider, streamUrl=EMPTY")
            lastResolutionError = "No playable stream from this source"
            return@withContext null
        }

        // Fallback path (also used in headless JVM unit tests without ObsidianApplication)
        val workingUrl = withTimeoutOrNull(9500L) {
            try {
                val selected = if (normalizedExcluded.isEmpty()) {
                    MusicApiService.selectFirstWorkingStreamUrl(item.copy(isMetadataOnly = false))
                } else {
                    val allowedImmediate = item.streamUrl.split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() && it !in normalizedExcluded }
                        .joinToString(",")
                    if (allowedImmediate.isBlank()) "" else MusicApiService.selectFirstWorkingStreamUrl(
                        item.copy(streamUrl = allowedImmediate, isMetadataOnly = false)
                    )
                }
                if (selected !in normalizedExcluded && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(selected)) {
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
                        .firstOrNull {
                            it !in normalizedExcluded &&
                                UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it)
                        }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SearchPlaybackCoordinator.resolveStreamUrl")
                null
            }
        }

        val finalUrl = workingUrl?.takeIf {
            it !in normalizedExcluded && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it)
        } ?: immediateCandidate

        if (!finalUrl.isNullOrBlank()) {
            putStreamCache(cacheKey, finalUrl)
            Log.i("ObsidianApi", "SearchPlaybackCoordinator.resolveStreamUrl('${item.title}'): streamUrl=SET (host=${runCatching { URI(finalUrl).host }.getOrNull() ?: "local"})")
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
        val lowerUrl = primaryUrl.lowercase()
        val resolvedFormat = when {
            lowerUrl.endsWith(".flac") -> "FLAC"
            lowerUrl.endsWith(".m4a") || lowerUrl.endsWith(".mp4") -> "M4A"
            lowerUrl.endsWith(".opus") -> "OPUS"
            lowerUrl.endsWith(".ogg") -> "OGG"
            lowerUrl.endsWith(".webm") -> "WEBM"
            lowerUrl.endsWith(".mp3") -> "MP3"
            lowerUrl.endsWith(".wav") -> "WAV"
            item.provider.contains("YouTube", true) || item.provider.contains("yt-dlp", true) -> "M4A"
            else -> "FLAC"
        }
        return DownloadedTrack(
            id = generatedId,
            title = item.title,
            artist = item.artist,
            album = item.album.ifBlank { "Single / Stream" },
            durationSeconds = if (item.durationSeconds > 0) item.durationSeconds else 0,
            format = resolvedFormat,
            bitDepth = item.bitDepth.ifBlank { if (resolvedFormat == "FLAC") "16-bit" else "" },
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
        const val REMOTE_STREAM_CACHE_TTL_MS = 20L * 60L * 1000L
        const val YOUTUBE_STREAM_CACHE_TTL_MS = 3L * 60L * 60L * 1000L
    }
}
