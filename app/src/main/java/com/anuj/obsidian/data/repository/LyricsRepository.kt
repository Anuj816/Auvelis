package com.anuj.obsidian.data.repository

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.CachedLyric
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryResult
import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryStatus
import com.anuj.obsidian.data.remote.lyrics.LyricsMatchVerifier
import com.anuj.obsidian.data.remote.lyrics.LyricsMetadataNormalizer
import com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * LyricsRepository: Manages lyrics retrieval from local companion .lrc files,
 * embedded audio metadata tags, Room persistent cache, and the multi-provider
 * discovery & verification engine.
 *
 * Uses per-track single-flight coalescing so concurrent requests for the same track
 * share a single lookup while distinct tracks proceed independently in parallel.
 */
class LyricsRepository(
    private val context: Context,
    private val trackDao: TrackDao,
    private val cachedLyricDao: com.anuj.obsidian.data.local.CachedLyricDao? = null,
    private val settingsStateFlow: StateFlow<AppSettings>,
    private val onlineLyricsFetcher: suspend (title: String, artist: String, album: String, durationSeconds: Int) -> String = DEFAULT_ONLINE_LYRICS_FETCHER,
    private val isNetworkAvailableProvider: () -> Boolean = {
        com.anuj.obsidian.util.NetworkReachabilityObserver.isNetworkAvailable
    }
) {
    private class InFlightLyricFetch(
        val isForceRefresh: Boolean,
        val deferred: CompletableDeferred<LyricsDiscoveryResult> = CompletableDeferred(),
        val waiters: AtomicInteger = AtomicInteger(0)
    ) {
        @Volatile
        var job: Job? = null
    }

    companion object {
        val DEFAULT_ONLINE_LYRICS_FETCHER: suspend (String, String, String, Int) -> String = { t, a, alb, dur ->
            MusicApiService.fetchLyrics(title = t, artist = a, album = alb, durationSeconds = dur)
        }
    }

    private val inFlightByTrackKey = ConcurrentHashMap<String, InFlightLyricFetch>()
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isPlaceholderLyrics(lyrics: String): Boolean {
        if (lyrics.isBlank()) return true
        if (lyrics.contains("Streaming Master", ignoreCase = true)) return true
        if (lyrics.contains("Lossless FLAC Engine", ignoreCase = true)) return true
        if (lyrics.contains("Direct Decoding", ignoreCase = true)) return true
        if (lyrics.contains("Decentralized Stream", ignoreCase = true)) return true
        if (lyrics.contains("This Lyrics is NOT for Commercial use", ignoreCase = true)) return true
        return false
    }

    private fun isActualLocalAudioPath(path: String): Boolean {
        val trimmed = path.trim()
        return trimmed.isNotBlank() &&
            !trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("obsidian://", ignoreCase = true)
    }

    private fun generateLyricKey(title: String, artist: String, localPath: String, isrc: String = ""): String {
        return if (isActualLocalAudioPath(localPath)) {
            // Include file identity so replacing the file in place cannot serve the old
            // song's lyrics from cache.
            val f = java.io.File(localPath)
            val stamp = runCatching { "${f.length()}:${f.lastModified()}" }.getOrDefault("")
            "path_${localPath.hashCode()}_$stamp"
        } else {
            val normalized = LyricsMetadataNormalizer.normalize(
                LyricsTrackInput(title = title, artist = artist, isrc = isrc)
            )
            normalized.canonicalCacheKey
        }
    }

    private fun generateFlightKey(track: DownloadedTrack): String {
        return if (isActualLocalAudioPath(track.localFilePath)) {
            "path:${track.localFilePath.trim()}"
        } else {
            val normalized = LyricsMetadataNormalizer.normalize(
                LyricsTrackInput(
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationSeconds = track.durationSeconds,
                    isrc = track.isrc
                )
            )
            "online:${normalized.canonicalCacheKey}|${track.durationSeconds}"
        }
    }

    suspend fun fetchAndSaveLyricsForTrack(track: DownloadedTrack, forceRefresh: Boolean = false): String =
        fetchAndSaveLyricsDetailed(track, forceRefresh).lyrics

    suspend fun fetchAndSaveLyricsDetailed(
        track: DownloadedTrack,
        forceRefresh: Boolean = false
    ): LyricsDiscoveryResult {
        currentCoroutineContext().ensureActive()

        if (!forceRefresh && track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) {
            val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(track.lyrics) != null
            return LyricsDiscoveryResult(
                lyrics = track.lyrics,
                isSynced = isSynced,
                providerId = "track_embedded_cache",
                status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
            )
        }

        val flightKey = generateFlightKey(track)
        val flight = acquireOrJoinFlight(flightKey, track, forceRefresh)
        return try {
            flight.deferred.await()
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (flight.waiters.decrementAndGet() <= 0) {
                inFlightByTrackKey.remove(flightKey, flight)
                flight.job?.cancel()
            }
        }
    }

    private fun acquireOrJoinFlight(
        flightKey: String,
        track: DownloadedTrack,
        forceRefresh: Boolean
    ): InFlightLyricFetch {
        synchronized(inFlightByTrackKey) {
            val existing = inFlightByTrackKey[flightKey]
            if (existing != null && !existing.deferred.isCompleted && (existing.isForceRefresh || !forceRefresh)) {
                existing.waiters.incrementAndGet()
                return existing
            }
            val created = InFlightLyricFetch(isForceRefresh = forceRefresh)
            created.waiters.incrementAndGet()
            inFlightByTrackKey[flightKey] = created
            created.job = flightScope.launch {
                try {
                    val resolved = executeLyricsLookup(track, forceRefresh)
                    created.deferred.complete(resolved)
                } catch (e: CancellationException) {
                    created.deferred.cancel(e)
                    throw e
                } catch (t: Throwable) {
                    created.deferred.completeExceptionally(t)
                } finally {
                    inFlightByTrackKey.remove(flightKey, created)
                }
            }
            return created
        }
    }

    private suspend fun executeLyricsLookup(track: DownloadedTrack, forceRefresh: Boolean): LyricsDiscoveryResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val lookupKey = generateLyricKey(track.title, track.artist, track.localFilePath, track.isrc)
        val normalizedMeta = LyricsMetadataNormalizer.normalize(
            LyricsTrackInput(title = track.title, artist = track.artist, album = track.album, isrc = track.isrc)
        )
        val canonicalKey = normalizedMeta.canonicalCacheKey

        if (!forceRefresh) {
            // 0. Saved DB-row lyrics by id: a stale/blank in-memory track copy
            // (list flows, queue conversions) must not force companion-file
            // or network discovery when the database already has the lyrics.
            // This is also the read path that lets list flows drop the lyrics
            // column later without losing saved lyrics.
            if (track.id > 0L) {
                val dbLyrics = try {
                    trackDao.getTrackById(track.id)?.lyrics.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    ""
                }
                if (dbLyrics.isNotBlank() && !isPlaceholderLyrics(dbLyrics)) {
                    val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(dbLyrics) != null
                    return@withContext LyricsDiscoveryResult(
                        lyrics = dbLyrics,
                        isSynced = isSynced,
                        providerId = "track_db_cache",
                        status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                    )
                }
            }
            // 1. Check local companion .lrc file first if localFilePath is a local audio file
            if (isActualLocalAudioPath(track.localFilePath)) {
                val resolvedAudioPath = if (track.localFilePath.startsWith("content://")) {
                    try {
                        var foundPath: String? = null
                        context.contentResolver.query(
                            android.net.Uri.parse(track.localFilePath),
                            arrayOf(android.provider.MediaStore.Audio.Media.DATA),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            val idx = cursor.getColumnIndex(android.provider.MediaStore.Audio.Media.DATA)
                            if (idx != -1 && cursor.moveToFirst()) {
                                foundPath = cursor.getString(idx)
                            }
                        }
                        foundPath
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    track.localFilePath
                }

                if (!resolvedAudioPath.isNullOrBlank()) {
                    val file = File(resolvedAudioPath)
                    if (file.exists()) {
                        val lrcFile = File(file.parentFile, file.nameWithoutExtension + ".lrc")
                        if (lrcFile.exists() && lrcFile.length() in 6..(512L * 1024L)) {
                            val localLrc = try {
                                lrcFile.readText(Charsets.UTF_8)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                ObsidianCrashLogger.logException(e, "LyricsRepository.fetchAndSaveLyricsForTrack - lrc companion")
                                ""
                            }
                            if (localLrc.isNotBlank() && !isPlaceholderLyrics(localLrc)) {
                                if (track.id > 0) trackDao.updateLyrics(track.id, localLrc)
                                val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(localLrc) != null
                                cachedLyricDao?.insertLyric(
                                    CachedLyric(
                                        lookupKey = lookupKey,
                                        isrc = normalizedMeta.isrc.ifBlank { track.isrc },
                                        lyrics = localLrc,
                                        isSynced = isSynced,
                                        source = "companion_lrc"
                                    )
                                )
                                return@withContext LyricsDiscoveryResult(
                                    lyrics = localLrc,
                                    isSynced = isSynced,
                                    providerId = "companion_lrc",
                                    status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                                )
                            }
                        }
                    }
                }
            }

            currentCoroutineContext().ensureActive()

            // 2. Check dedicated CachedLyricDao table (by primary lookupKey, canonical normalized key, or real ISRC)
            val dbCached = cachedLyricDao?.getLyricByKey(lookupKey)
                ?: (if (canonicalKey != lookupKey) cachedLyricDao?.getLyricByKey(canonicalKey) else null)
                ?: if (normalizedMeta.isrc.isNotBlank()) cachedLyricDao?.getLyricByIsrc(normalizedMeta.isrc) else null
            if (dbCached != null && dbCached.lyrics.isNotBlank() && !isPlaceholderLyrics(dbCached.lyrics)) {
                if (track.id > 0) {
                    trackDao.updateLyrics(track.id, dbCached.lyrics)
                }
                val isSynced = dbCached.isSynced || LyricsMatchVerifier.validateAndCleanSyncedLrc(dbCached.lyrics) != null
                return@withContext LyricsDiscoveryResult(
                    lyrics = dbCached.lyrics,
                    isSynced = isSynced,
                    providerId = dbCached.source,
                    status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                )
            }

            currentCoroutineContext().ensureActive()

            // 3. Check embedded lyrics tags inside local audio file using Jaudiotagger
            if (isActualLocalAudioPath(track.localFilePath)) {
                val isContentUri = track.localFilePath.startsWith("content://")
                val localFile = if (!isContentUri) File(track.localFilePath) else null
                if (isContentUri || (localFile != null && localFile.exists() && localFile.length() > 0)) {
                    try {
                        val meta = com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                            context = context,
                            filePathOrUri = track.localFilePath,
                            decodeArtworkBitmap = false,
                            extractArtworkBytes = false
                        )
                        if (meta.lyrics.isNotBlank() && !isPlaceholderLyrics(meta.lyrics)) {
                            if (track.id > 0) trackDao.updateLyrics(track.id, meta.lyrics)
                            val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(meta.lyrics) != null
                            cachedLyricDao?.insertLyric(
                                CachedLyric(
                                    lookupKey = lookupKey,
                                    isrc = normalizedMeta.isrc.ifBlank { track.isrc },
                                    lyrics = meta.lyrics,
                                    isSynced = isSynced,
                                    source = "embedded_tag"
                                )
                            )
                            return@withContext LyricsDiscoveryResult(
                                lyrics = meta.lyrics,
                                isSynced = isSynced,
                                providerId = "embedded_tag",
                                status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                            )
                        }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        if (e !is java.io.FileNotFoundException && e !is SecurityException) {
                            ObsidianCrashLogger.logException(e, "LyricsRepository.fetchAndSaveLyricsForTrack - embedded tag")
                        } else {
                            Log.d("LyricsRepo", "Lyrics tag file missing or moved: ${track.localFilePath}")
                        }
                    }
                }
            }
        }

        currentCoroutineContext().ensureActive()

        // Respect strict Offline Mode and real-time offline reachability (skip online fetch immediately)
        if (settingsStateFlow.value.offlineMode || !isNetworkAvailableProvider()) {
            val fallbackExisting = if (track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) track.lyrics else ""
            return@withContext if (fallbackExisting.isNotBlank()) {
                val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(fallbackExisting) != null
                LyricsDiscoveryResult(
                    lyrics = fallbackExisting,
                    isSynced = isSynced,
                    providerId = "offline_existing",
                    status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                )
            } else {
                LyricsDiscoveryResult(
                    status = LyricsDiscoveryStatus.OFFLINE,
                    failureSummary = "Offline mode or no internet connection"
                )
            }
        }

        // 4. Multi-provider verified discovery engine (with custom test fetcher compatibility)
        val discoveryResult: LyricsDiscoveryResult = try {
            if (onlineLyricsFetcher === DEFAULT_ONLINE_LYRICS_FETCHER) {
                MusicApiService.discoverLyrics(
                    LyricsTrackInput(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationSeconds = track.durationSeconds,
                        isrc = normalizedMeta.isrc.ifBlank { track.isrc },
                        trackId = track.id,
                        localFilePath = track.localFilePath,
                        albumArtUrl = track.albumArtUrl
                    ),
                    forceRefresh = forceRefresh
                )
            } else {
                val raw = onlineLyricsFetcher(track.title, track.artist, track.album, track.durationSeconds)
                if (raw.isNotBlank() && !isPlaceholderLyrics(raw)) {
                    val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(raw) != null
                    LyricsDiscoveryResult(
                        lyrics = raw,
                        isSynced = isSynced,
                        providerId = "custom_online",
                        status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
                    )
                } else {
                    LyricsDiscoveryResult(status = LyricsDiscoveryStatus.NOT_FOUND)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LyricsRepo", "Online lyrics fetch failed for ${track.title}: ${e.message}")
            LyricsDiscoveryResult(status = LyricsDiscoveryStatus.NOT_FOUND, failureSummary = e.message.orEmpty())
        }

        val onlineLyrics = discoveryResult.lyrics
        // Only persist high/medium verified non-placeholder results; never cache NOT_FOUND/LOW matches in Room
        if (discoveryResult.isSuccess && onlineLyrics.isNotBlank() && !isPlaceholderLyrics(onlineLyrics)) {
            if (track.id > 0) trackDao.updateLyrics(track.id, onlineLyrics)

            val attribution = buildString {
                append(discoveryResult.providerId.ifBlank { "online" })
                append(if (discoveryResult.isSynced) "_synced" else "_plain")
            }

            cachedLyricDao?.insertLyric(
                CachedLyric(
                    lookupKey = lookupKey,
                    isrc = normalizedMeta.isrc.ifBlank { track.isrc },
                    lyrics = onlineLyrics,
                    isSynced = discoveryResult.isSynced,
                    source = attribution
                )
            )
            if (canonicalKey != lookupKey) {
                cachedLyricDao?.insertLyric(
                    CachedLyric(
                        lookupKey = canonicalKey,
                        isrc = normalizedMeta.isrc.ifBlank { track.isrc },
                        lyrics = onlineLyrics,
                        isSynced = discoveryResult.isSynced,
                        source = attribution
                    )
                )
            }

            // Embed fetched lyrics directly into local file if settings allow
            if (settingsStateFlow.value.embedLyrics && isActualLocalAudioPath(track.localFilePath)) {
                try {
                    com.anuj.obsidian.data.local.ModernAudioTagger.embedLyrics(context, track.localFilePath, onlineLyrics)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LyricsRepo", "Failed to embed fetched lyrics: ${e.message}")
                }
            }

            // Optionally save companion .lrc if local file exists
            if (settingsStateFlow.value.generateLrcFile && isActualLocalAudioPath(track.localFilePath) && !track.localFilePath.startsWith("content://")) {
                try {
                    val file = File(track.localFilePath)
                    if (file.exists() && file.parentFile != null) {
                        val companionLrc = File(file.parentFile, file.nameWithoutExtension + ".lrc")
                        companionLrc.writeText(onlineLyrics, Charsets.UTF_8)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "LyricsRepository.fetchAndSaveLyricsForTrack - save companion")
                }
            }
            return@withContext discoveryResult
        }

        val fallbackExisting = if (track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) track.lyrics else ""
        return@withContext if (fallbackExisting.isNotBlank()) {
            val isSynced = LyricsMatchVerifier.validateAndCleanSyncedLrc(fallbackExisting) != null
            LyricsDiscoveryResult(
                lyrics = fallbackExisting,
                isSynced = isSynced,
                providerId = "existing_track",
                status = if (isSynced) LyricsDiscoveryStatus.FOUND_SYNCED else LyricsDiscoveryStatus.FOUND_PLAIN
            )
        } else {
            discoveryResult
        }
    }
}
