package com.anuj.obsidian.data.repository

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.remote.MusicApiService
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
 * embedded audio metadata tags, and multi-provider online lyric engines.
 *
 * Uses per-track single-flight coalescing so concurrent requests for the same track
 * share a single lookup while distinct tracks proceed independently in parallel.
 */
class LyricsRepository(
    private val context: Context,
    private val trackDao: TrackDao,
    private val cachedLyricDao: com.anuj.obsidian.data.local.CachedLyricDao? = null,
    private val settingsStateFlow: StateFlow<AppSettings>,
    private val onlineLyricsFetcher: suspend (title: String, artist: String, album: String, durationSeconds: Int) -> String = { t, a, alb, dur ->
        MusicApiService.fetchLyrics(title = t, artist = a, album = alb, durationSeconds = dur)
    },
    private val isNetworkAvailableProvider: () -> Boolean = {
        com.anuj.obsidian.util.NetworkReachabilityObserver.isNetworkAvailable
    }
) {
    private class InFlightLyricFetch(
        val isForceRefresh: Boolean,
        val deferred: CompletableDeferred<String> = CompletableDeferred(),
        val waiters: AtomicInteger = AtomicInteger(0)
    ) {
        @Volatile
        var job: Job? = null
    }

    companion object {
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
    }

    private val inFlightByTrackKey = ConcurrentHashMap<String, InFlightLyricFetch>()
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isPlaceholderLyrics(lyrics: String): Boolean {
        if (lyrics.isBlank()) return true
        if (lyrics.contains("Streaming Master", ignoreCase = true)) return true
        if (lyrics.contains("Lossless FLAC Engine", ignoreCase = true)) return true
        if (lyrics.contains("Direct Decoding", ignoreCase = true)) return true
        if (lyrics.contains("Decentralized Stream", ignoreCase = true)) return true
        return false
    }

    private fun generateLyricKey(title: String, artist: String, localPath: String): String {
        return if (localPath.isNotBlank()) {
            "path_${localPath.hashCode()}"
        } else {
            val cleanArtist = artist.trim().lowercase().replace(NON_ALNUM_REGEX, "")
            val cleanTitle = title.trim().lowercase().replace(NON_ALNUM_REGEX, "")
            "track_${cleanArtist}_${cleanTitle}"
        }
    }

    private fun generateFlightKey(track: DownloadedTrack): String {
        return if (track.localFilePath.isNotBlank()) {
            "path:${track.localFilePath.trim()}"
        } else {
            val cleanArtist = track.artist.trim().lowercase()
            val cleanTitle = track.title.trim().lowercase()
            val cleanIsrc = track.isrc.trim().lowercase()
            "track:$cleanArtist|$cleanTitle|$cleanIsrc|${track.durationSeconds}"
        }
    }

    suspend fun fetchAndSaveLyricsForTrack(track: DownloadedTrack, forceRefresh: Boolean = false): String {
        currentCoroutineContext().ensureActive()

        // 0. Fast path: if track already carries non-placeholder lyrics and refresh is not forced, return immediately.
        if (!forceRefresh && track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) {
            return track.lyrics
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

    private suspend fun executeLyricsLookup(track: DownloadedTrack, forceRefresh: Boolean): String = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val lookupKey = generateLyricKey(track.title, track.artist, track.localFilePath)

        if (!forceRefresh) {
            // 1. Check dedicated CachedLyricDao table before expensive disk/tag/network work
            val dbCached = cachedLyricDao?.getLyricByKey(lookupKey)
                ?: if (track.isrc.isNotBlank()) cachedLyricDao?.getLyricByIsrc(track.isrc) else null
            if (dbCached != null && dbCached.lyrics.isNotBlank() && !isPlaceholderLyrics(dbCached.lyrics)) {
                if (track.id > 0) {
                    trackDao.updateLyrics(track.id, dbCached.lyrics)
                }
                return@withContext dbCached.lyrics
            }

            currentCoroutineContext().ensureActive()

            // 2. Check local companion .lrc file first if localFilePath exists (including MediaStore content:// URIs)
            if (track.localFilePath.isNotBlank()) {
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
                        if (lrcFile.exists() && lrcFile.length() > 5) {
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
                                cachedLyricDao?.insertLyric(
                                    com.anuj.obsidian.data.model.CachedLyric(
                                        lookupKey = lookupKey,
                                        isrc = track.isrc,
                                        lyrics = localLrc,
                                        isSynced = true,
                                        source = "companion_lrc"
                                    )
                                )
                                return@withContext localLrc
                            }
                        }
                    }
                }
            }

            currentCoroutineContext().ensureActive()

            // 3. Check embedded lyrics tags inside the local audio file using Jaudiotagger
            if (track.localFilePath.isNotBlank()) {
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
                            cachedLyricDao?.insertLyric(
                                com.anuj.obsidian.data.model.CachedLyric(
                                    lookupKey = lookupKey,
                                    isrc = track.isrc,
                                    lyrics = meta.lyrics,
                                    isSynced = meta.lyrics.contains("[0"),
                                    source = "embedded_tag"
                                )
                            )
                            return@withContext meta.lyrics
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
            return@withContext if (track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) track.lyrics else ""
        }

        // 4. Fall back to multi-provider online lyrics engine (LRCLIB, Netease, JioSaavn, Lyrist, Musixmatch, etc.)
        val onlineLyrics = try {
            onlineLyricsFetcher(track.title, track.artist, track.album, track.durationSeconds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LyricsRepo", "Online lyrics fetch failed for ${track.title}: ${e.message}")
            ""
        }

        // Only cache non-empty, non-placeholder results so failed lookups are never permanently cached.
        if (onlineLyrics.isNotBlank() && !isPlaceholderLyrics(onlineLyrics)) {
            if (track.id > 0) trackDao.updateLyrics(track.id, onlineLyrics)

            cachedLyricDao?.insertLyric(
                com.anuj.obsidian.data.model.CachedLyric(
                    lookupKey = lookupKey,
                    isrc = track.isrc,
                    lyrics = onlineLyrics,
                    isSynced = onlineLyrics.contains("[0"),
                    source = "online_network"
                )
            )

            // Embed fetched lyrics directly into local file if settings allow
            if (settingsStateFlow.value.embedLyrics && track.localFilePath.isNotBlank()) {
                try {
                    com.anuj.obsidian.data.local.ModernAudioTagger.embedLyrics(context, track.localFilePath, onlineLyrics)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LyricsRepo", "Failed to embed fetched lyrics: ${e.message}")
                }
            }

            // Optionally save companion .lrc if local file exists
            if (settingsStateFlow.value.generateLrcFile && track.localFilePath.isNotBlank() && !track.localFilePath.startsWith("content://")) {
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
            return@withContext onlineLyrics
        }
        return@withContext if (track.lyrics.isNotBlank() && !isPlaceholderLyrics(track.lyrics)) track.lyrics else ""
    }
}
