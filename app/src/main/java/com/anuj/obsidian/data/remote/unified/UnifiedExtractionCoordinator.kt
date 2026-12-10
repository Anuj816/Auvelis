package com.anuj.obsidian.data.remote.unified

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.MusicApiMatchScoring
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpErrorKind
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs

/**
 * Provider-agnostic audio resolution coordinator supporting bidirectional fallback between
 * existing Auvelis catalog/stream providers (JioSaavn, SoundCloud, etc.) and credential-free
 * embedded `yt-dlp`.
 */
object UnifiedExtractionCoordinator {
    private const val TAG = "UnifiedExtraction"

    sealed class PlaybackResolution {
        data class Success(
            val playableUriOrUrl: String,
            val providerLabel: String,
            val durationSeconds: Int = 0,
            val fromCache: Boolean = false
        ) : PlaybackResolution()

        data class Failure(
            val errorKind: YtDlpErrorKind,
            val message: String
        ) : PlaybackResolution()
    }

    data class DownloadResolutionResult(
        val success: Boolean,
        val downloadedFile: File? = null,
        val resolvedProviderLabel: String = "",
        val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
        val errorMessage: String = ""
    )

    private const val URL_EXPIRY_SAFETY_MARGIN_SECONDS = 120L

    /**
     * Checks whether a signed remote stream URL (e.g., YouTube `expire=`, CDN `exp=`/`Expires=`)
     * has expired or will expire within [safetyMarginSeconds].
     * Local file/content URIs never expire.
     */
    fun isStreamUrlExpired(
        url: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
        safetyMarginSeconds: Long = URL_EXPIRY_SAFETY_MARGIN_SECONDS
    ): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return true
        if (trimmed.startsWith("file:", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return false
        }
        val query = trimmed.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return false
        for (pair in query.split('&')) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val key = pair.substring(0, eqIdx).lowercase()
            if (key == "expire" || key == "exp" || key == "expires") {
                val rawVal = pair.substring(eqIdx + 1).trim()
                val parsed = rawVal.toLongOrNull() ?: continue
                val expirySec = if (parsed > 1_000_000_000_000L) parsed / 1000L else parsed
                if (expirySec > 1_000_000_000L && expirySec <= nowEpochSeconds + safetyMarginSeconds) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Returns true iff [url] is non-blank, is not a preview/30s clip URL, and is not expired.
     */
    fun isUsablePlaybackStreamUrl(
        url: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        if (trimmed.startsWith("file:", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
        ) {
            return true
        }
        return MusicApiService.isSafeFullLengthUrl(trimmed) &&
            !isStreamUrlExpired(trimmed, nowEpochSeconds)
    }

    private fun cleanupStemArtifacts(dir: File, stem: String, keepFile: File? = null) {
        if (!dir.exists() || !dir.isDirectory) return
        val keepPath = keepFile?.absolutePath
        dir.listFiles()?.forEach { child ->
            if (child.isFile &&
                child.name.startsWith(stem) &&
                child.absolutePath != keepPath &&
                !TempAudioCacheManager.isFileProtected(child)
            ) {
                runCatching { child.delete() }
            }
        }
    }

    suspend fun resolveForPlayback(
        context: Context,
        item: SearchResultItem,
        ytDlpEngine: YtDlpEngine = ChaquopyYtDlpEngine.getInstance(context),
        audioQualityId: String = "hi_res_96",
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore,
        enabledIdsOverride: Set<String>? = null,
        catalogStreamOverride: (suspend (SearchResultItem) -> String)? = null
    ): PlaybackResolution = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val enabledIds = enabledIdsOverride ?: MusicApiService.getEnabledExtensionIds()
        val catalogStreamEnabled = "jiosaavn" in enabledIds || "soundcloud" in enabledIds
        val ytDlpEnabled = "ytmusic-spotiflac" in enabledIds || "yt-dlp" in enabledIds

        val candidates = candidateStore.getCandidatesForItem(item)
        val ytCandidate = candidates.firstOrNull {
            it.providerType == ExtractionProviderType.YT_DLP ||
                it.youtubeVideoId.isNotBlank() ||
                UnifiedTrackNormalizer.isYouTubeUrl(it.sourceUrl)
        }
        val directCatalogCandidate = candidates.firstOrNull {
            it.providerType == ExtractionProviderType.CATALOG_DIRECT && it.directStreamUrls.isNotEmpty()
        }

        // 1. Reuse existing valid TempMusic file immediately if present
        val initialCacheKey = TempAudioCacheManager.buildCacheKey(
            videoId = ytCandidate?.youtubeVideoId.orEmpty(),
            title = item.title,
            artist = item.artist,
            qualityId = audioQualityId
        )
        TempAudioCacheManager.findReusableCachedFile(context, initialCacheKey, item.durationSeconds)?.let { cached ->
            Log.i(TAG, "resolveForPlayback('${item.title}'): reusing TempMusic cache ${cached.name}")
            return@withContext PlaybackResolution.Success(
                playableUriOrUrl = cached.toURI().toString(),
                providerLabel = item.provider.ifBlank { "Cached Audio" },
                durationSeconds = item.durationSeconds,
                fromCache = true
            )
        }

        val itemOriginatedFromYt = item.provider.contains("YouTube", true) ||
            item.provider.contains("yt-dlp", true) ||
            item.id.startsWith("yt_", true) ||
            item.id.startsWith("ytm_", true)

        var lastErrorKind = YtDlpErrorKind.UNKNOWN
        var lastErrorMessage = ""

        suspend fun tryCatalogPlayback(): PlaybackResolution.Success? {
            currentCoroutineContext().ensureActive()
            if (catalogStreamOverride != null) {
                val overridden = catalogStreamOverride.invoke(item).trim()
                if (overridden.isNotBlank() && isUsablePlaybackStreamUrl(overridden)) {
                    return PlaybackResolution.Success(
                        playableUriOrUrl = overridden,
                        providerLabel = directCatalogCandidate?.providerLabel?.ifBlank { "Catalog Stream" } ?: "Catalog Stream",
                        durationSeconds = item.durationSeconds
                    )
                }
                return null
            }
            if (!catalogStreamEnabled && item.streamUrl.isBlank()) return null
            val directUrls = (directCatalogCandidate?.directStreamUrls.orEmpty() +
                item.streamUrl.split(",").map { it.trim() })
                .filter { isUsablePlaybackStreamUrl(it) }
                .distinct()

            if (directUrls.isNotEmpty()) {
                val chosen = withTimeoutOrNull(8500L) {
                    MusicApiService.selectFirstWorkingStreamUrl(
                        item.copy(streamUrl = directUrls.joinToString(","), isMetadataOnly = false)
                    )
                }.orEmpty()
                if (isUsablePlaybackStreamUrl(chosen)) {
                    return PlaybackResolution.Success(
                        playableUriOrUrl = chosen,
                        providerLabel = directCatalogCandidate?.providerLabel?.ifBlank { item.provider } ?: item.provider,
                        durationSeconds = item.durationSeconds
                    )
                }
            }

            if (catalogStreamEnabled) {
                val resolved = withTimeoutOrNull(9500L) {
                    MusicApiService.resolveFullLengthStreamUrl(
                        title = item.title,
                        artist = item.artist,
                        album = item.album,
                        durationSeconds = item.durationSeconds,
                        artistId = item.artistId,
                        trackId = item.id,
                        isrc = item.isrc,
                        providerSource = item.provider
                    )
                }.orEmpty()
                val firstValid = resolved.split(",")
                    .map { it.trim() }
                    .firstOrNull { isUsablePlaybackStreamUrl(it) }
                    .orEmpty()
                if (firstValid.isNotBlank()) {
                    val working = withTimeoutOrNull(6500L) {
                        MusicApiService.selectFirstWorkingStreamUrl(
                            item.copy(streamUrl = firstValid, isMetadataOnly = false)
                        )
                    }?.takeIf { isUsablePlaybackStreamUrl(it) } ?: firstValid
                    return PlaybackResolution.Success(
                        playableUriOrUrl = working,
                        providerLabel = "Catalog Stream",
                        durationSeconds = item.durationSeconds
                    )
                }
            }
            return null
        }

        suspend fun tryYtDlpPlayback(): PlaybackResolution.Success? {
            if (!ytDlpEnabled) return null
            currentCoroutineContext().ensureActive()

            val targetUrlAndId = resolveTargetYouTubeUrlAndId(item, ytCandidate, ytDlpEngine)
            if (targetUrlAndId == null) {
                lastErrorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE
                lastErrorMessage = "No matching YouTube source found for '${item.title}'."
                return null
            }
            val (ytUrl, ytVideoId) = targetUrlAndId
            val ytCacheKey = TempAudioCacheManager.buildCacheKey(
                videoId = ytVideoId,
                title = item.title,
                artist = item.artist,
                qualityId = audioQualityId
            )

            // Deduplicate concurrent playback download requests for the same track/quality
            return TempAudioCacheManager.withSingleFlight(ytCacheKey) {
                currentCoroutineContext().ensureActive()
                TempAudioCacheManager.findReusableCachedFile(context, ytCacheKey, item.durationSeconds)?.let { cached ->
                    return@withSingleFlight PlaybackResolution.Success(
                        playableUriOrUrl = cached.toURI().toString(),
                        providerLabel = "YouTube (yt-dlp)",
                        durationSeconds = item.durationSeconds,
                        fromCache = true
                    )
                }

                val stagingDir = TempAudioCacheManager.getPlaybackStageDir(context)
                val stem = "play_${ytCacheKey}_${System.currentTimeMillis()}"
                var committedFile: File? = null
                TempAudioCacheManager.acquireActiveStageStem(stem)
                try {
                    val dlResult = ytDlpEngine.downloadAudio(
                        url = ytUrl,
                        outputDir = stagingDir,
                        fileStem = stem,
                        audioQualityId = audioQualityId,
                        preferredExt = "M4A"
                    )
                    val downloaded = dlResult.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
                    val effectiveExpectedDuration = dlResult.durationSeconds.takeIf { it > 0 } ?: item.durationSeconds
                    if (dlResult.ok &&
                        downloaded != null &&
                        TempAudioCacheManager.validateCachedAudioFile(downloaded, effectiveExpectedDuration)
                    ) {
                        val cachedFile = TempAudioCacheManager.commitToCache(
                            context = context,
                            sourceFile = downloaded,
                            cacheKey = ytCacheKey,
                            preferredExt = dlResult.ext.ifBlank { "m4a" },
                            expectedDurationSec = effectiveExpectedDuration,
                            alreadyValidated = true,
                            moveSource = true
                        )
                        if (cachedFile != null) {
                            committedFile = cachedFile
                            return@withSingleFlight PlaybackResolution.Success(
                                playableUriOrUrl = cachedFile.toURI().toString(),
                                providerLabel = "YouTube (yt-dlp)",
                                durationSeconds = effectiveExpectedDuration
                            )
                        } else {
                            lastErrorKind = YtDlpErrorKind.UNKNOWN
                            lastErrorMessage = "Downloaded audio failed cache validation."
                            return@withSingleFlight null
                        }
                    } else {
                        lastErrorKind = dlResult.errorKind
                        lastErrorMessage = dlResult.errorMessage.ifBlank { dlResult.errorKind.userMessage }
                        return@withSingleFlight null
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } finally {
                    TempAudioCacheManager.releaseActiveStageStem(stem)
                    // Always remove staging/partial files matching this stem; never delete committed TempMusic file
                    cleanupStemArtifacts(stagingDir, stem, keepFile = committedFile)
                }
            }
        }

        // Order depends on origin & availability, always attempting bidirectional fallback cleanly
        if (itemOriginatedFromYt && ytDlpEnabled) {
            tryYtDlpPlayback()?.let { return@withContext it }
            tryCatalogPlayback()?.let { return@withContext it }
        } else {
            tryCatalogPlayback()?.let { return@withContext it }
            tryYtDlpPlayback()?.let { return@withContext it }
        }

        val finalMsg = lastErrorMessage.ifBlank {
            if (!catalogStreamEnabled && !ytDlpEnabled) {
                "No active streaming provider enabled in Extensions"
            } else {
                "No playable stream available from active providers"
            }
        }
        PlaybackResolution.Failure(errorKind = lastErrorKind, message = finalMsg)
    }

    suspend fun downloadTrackUsingUnifiedProviders(
        context: Context,
        title: String,
        artist: String,
        album: String,
        streamUrl: String,
        durationSeconds: Int,
        isrc: String,
        providerSource: String,
        sourceTrackId: String = "",
        audioQualityId: String = "hi_res_96",
        preferredFormat: String = "m4a",
        destinationTempFile: File,
        estimatedTotalBytes: Long,
        ytDlpEngine: YtDlpEngine = ChaquopyYtDlpEngine.getInstance(context),
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore,
        enabledIdsOverride: Set<String>? = null,
        catalogDownloadOverride: (suspend (File) -> File?)? = null,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit
    ): DownloadResolutionResult = withContext(Dispatchers.IO) {
        val enabledIds = enabledIdsOverride ?: MusicApiService.getEnabledExtensionIds()
        val catalogStreamEnabled = "jiosaavn" in enabledIds || "soundcloud" in enabledIds
        val ytDlpEnabled = "ytmusic-spotiflac" in enabledIds || "yt-dlp" in enabledIds

        val probeItem = SearchResultItem(
            id = sourceTrackId.ifBlank { "${title}_$artist".hashCode().toString() },
            title = title,
            artist = artist,
            album = album,
            durationSeconds = durationSeconds,
            coverUrl = "",
            provider = providerSource,
            isrc = isrc,
            streamUrl = streamUrl
        )
        val candidates = candidateStore.getCandidatesForItem(probeItem)
        val ytCandidate = candidates.firstOrNull {
            it.providerType == ExtractionProviderType.YT_DLP ||
                it.youtubeVideoId.isNotBlank() ||
                UnifiedTrackNormalizer.isYouTubeUrl(it.sourceUrl)
        }
        val directUrlsFromStore = candidates
            .flatMap { it.directStreamUrls }
            .filter { isUsablePlaybackStreamUrl(it) }
        val explicitYtInStream = streamUrl.split(",")
            .map { it.trim() }
            .firstOrNull { UnifiedTrackNormalizer.isYouTubeUrl(it) }
            .orEmpty()
        val explicitDirectUrls = streamUrl.split(",")
            .map { it.trim() }
            .filter { !UnifiedTrackNormalizer.isYouTubeUrl(it) && isUsablePlaybackStreamUrl(it) }
        val allDirectUrls = (explicitDirectUrls + directUrlsFromStore).distinct()

        val originatedFromYt = explicitYtInStream.isNotBlank() ||
            providerSource.contains("YouTube", true) ||
            providerSource.contains("yt-dlp", true) ||
            sourceTrackId.startsWith("yt_", true) ||
            sourceTrackId.startsWith("ytm_", true)

        var lastErrorKind = YtDlpErrorKind.UNKNOWN
        var lastErrorMsg = ""

        suspend fun tryCatalogDownload(): DownloadResolutionResult? {
            currentCoroutineContext().ensureActive()
            if (catalogDownloadOverride != null) {
                val downloaded = catalogDownloadOverride.invoke(destinationTempFile)
                if (downloaded != null && TempAudioCacheManager.validateCachedAudioFile(downloaded, durationSeconds)) {
                    return DownloadResolutionResult(
                        success = true,
                        downloadedFile = downloaded,
                        resolvedProviderLabel = providerSource.ifBlank { "Catalog Stream" }
                    )
                }
                return null
            }
            var urlsToTry = allDirectUrls
            if (urlsToTry.isEmpty() && catalogStreamEnabled) {
                val resolved = withTimeoutOrNull(12_000L) {
                    MusicApiService.resolveFullLengthStreamUrl(
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = durationSeconds,
                        trackId = sourceTrackId,
                        isrc = isrc,
                        providerSource = providerSource
                    )
                }.orEmpty()
                urlsToTry = resolved.split(",")
                    .map { it.trim() }
                    .filter { isUsablePlaybackStreamUrl(it) }
                    .distinct()
            }
            if (urlsToTry.isEmpty()) return null

            val downloaded = MusicApiService.downloadAudioStream(
                title = title,
                artist = artist,
                album = album,
                streamUrl = urlsToTry.joinToString(","),
                durationSeconds = durationSeconds,
                destinationFile = destinationTempFile,
                estimatedTotalBytes = estimatedTotalBytes,
                onProgress = onProgress
            )
            if (downloaded != null && TempAudioCacheManager.validateCachedAudioFile(downloaded, durationSeconds)) {
                return DownloadResolutionResult(
                    success = true,
                    downloadedFile = downloaded,
                    resolvedProviderLabel = providerSource.ifBlank { "Catalog Stream" }
                )
            }
            return null
        }

        suspend fun tryYtDlpDownload(): DownloadResolutionResult? {
            if (!ytDlpEnabled) return null
            currentCoroutineContext().ensureActive()

            val ytHintCandidate = if (explicitYtInStream.isNotBlank()) {
                val vid = UnifiedTrackNormalizer.extractYouTubeVideoId(explicitYtInStream)
                ExtractionCandidate(
                    providerId = "yt-dlp",
                    providerLabel = "YouTube (yt-dlp)",
                    providerType = ExtractionProviderType.YT_DLP,
                    sourceTrackId = sourceTrackId,
                    sourceUrl = explicitYtInStream,
                    youtubeVideoId = vid,
                    title = title,
                    artist = artist,
                    durationSeconds = durationSeconds
                )
            } else {
                ytCandidate
            }

            val resolvedTarget = resolveTargetYouTubeUrlAndId(probeItem, ytHintCandidate, ytDlpEngine)
            if (resolvedTarget == null) {
                lastErrorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE
                lastErrorMsg = "Could not locate a public YouTube audio source for '$title'."
                return null
            }
            val (ytUrl, _) = resolvedTarget
            val outDir = destinationTempFile.parentFile ?: context.cacheDir
            val stem = destinationTempFile.nameWithoutExtension
            var keepOutputFile: File? = null
            TempAudioCacheManager.acquireActiveStageStem(stem)
            try {
                val ytResult = ytDlpEngine.downloadAudio(
                    url = ytUrl,
                    outputDir = outDir,
                    fileStem = stem,
                    audioQualityId = audioQualityId,
                    preferredExt = preferredFormat,
                    onProgress = { prog ->
                        val speedKbps = (prog.speedBytesPerSec * 8f) / 1000f
                        val total = prog.totalBytes.takeIf { it > 0L } ?: estimatedTotalBytes
                        onProgress(prog.downloadedBytes, total, speedKbps.coerceAtLeast(0f))
                    }
                )
                val resultFile = ytResult.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
                val effectiveDuration = ytResult.durationSeconds.takeIf { it > 0 } ?: durationSeconds
                if (ytResult.ok &&
                    resultFile != null &&
                    TempAudioCacheManager.validateCachedAudioFile(resultFile, effectiveDuration)
                ) {
                    keepOutputFile = resultFile
                    return DownloadResolutionResult(
                        success = true,
                        downloadedFile = resultFile,
                        resolvedProviderLabel = "YouTube (yt-dlp)"
                    )
                } else {
                    lastErrorKind = ytResult.errorKind
                    lastErrorMsg = ytResult.errorMessage.ifBlank { ytResult.errorKind.userMessage }
                    return null
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                TempAudioCacheManager.releaseActiveStageStem(stem)
                // Clean up partial/temp files matching this download stem without ever deleting a valid completed result
                cleanupStemArtifacts(outDir, stem, keepFile = keepOutputFile)
            }
        }

        if (originatedFromYt && explicitDirectUrls.isEmpty()) {
            tryYtDlpDownload()?.let { return@withContext it }
            tryCatalogDownload()?.let { return@withContext it }
        } else {
            tryCatalogDownload()?.let { return@withContext it }
            tryYtDlpDownload()?.let { return@withContext it }
        }

        DownloadResolutionResult(
            success = false,
            errorKind = lastErrorKind,
            errorMessage = lastErrorMsg.ifBlank { "Unable to fetch or validate complete audio stream." }
        )
    }

    internal suspend fun resolveTargetYouTubeUrlAndId(
        item: SearchResultItem,
        ytCandidate: ExtractionCandidate?,
        ytDlpEngine: YtDlpEngine
    ): Pair<String, String>? {
        val candidateVideoId = ytCandidate?.youtubeVideoId?.takeIf { it.isNotBlank() }
            ?: UnifiedTrackNormalizer.extractYouTubeVideoId(ytCandidate?.sourceUrl.orEmpty())
            .ifBlank { UnifiedTrackNormalizer.extractYouTubeVideoId(item.id) }
            .ifBlank { UnifiedTrackNormalizer.extractYouTubeVideoId(item.streamUrl) }
        val candidateUrl = ytCandidate?.sourceUrl?.takeIf { UnifiedTrackNormalizer.isYouTubeUrl(it) }
            ?: if (candidateVideoId.isNotBlank()) "https://www.youtube.com/watch?v=$candidateVideoId" else ""

        if (candidateUrl.isNotBlank()) {
            return candidateUrl to candidateVideoId
        }

        // Catalog track with no known YouTube URL yet -> query YouTube cleanly via yt-dlp
        val artistQuery = if (!MusicApiMatchScoring.isPlaceholderArtist(item.artist)) item.artist else ""
        val searchQuery = "$artistQuery ${item.title}".trim()
        if (searchQuery.isBlank()) return null

        val searchResp = try {
            ytDlpEngine.searchYouTube(searchQuery, limit = 6)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "yt-dlp fallback search error: ${t.message}")
            return null
        }
        if (!searchResp.ok || searchResp.tracks.isEmpty()) return null

        val bestMatch = selectBestYouTubeMatchForCatalogItem(item, searchResp.tracks) ?: return null
        val url = bestMatch.webpageUrl.ifBlank {
            if (bestMatch.videoId.isNotBlank()) "https://www.youtube.com/watch?v=${bestMatch.videoId}" else ""
        }
        return if (url.isNotBlank()) url to bestMatch.videoId else null
    }

    internal fun selectBestYouTubeMatchForCatalogItem(
        item: SearchResultItem,
        ytTracks: List<YtDlpTrackInfo>
    ): YtDlpTrackInfo? {
        val targetMeta = UnifiedTrackNormalizer.normalizeItem(item)
        var best: YtDlpTrackInfo? = null
        var bestScore = -1.0
        for (track in ytTracks) {
            if (track.isLive || track.isUpcoming) continue
            val (ytTitle, ytArtist) = UnifiedTrackNormalizer.cleanYouTubeTitleAndArtist(
                track.title,
                track.artist.ifBlank { track.channel }
            )
            val ytQualifiers = UnifiedTrackNormalizer.extractVersionQualifiers("$ytTitle ${track.title}")
            if (targetMeta.editionQualifiers != ytQualifiers) continue

            val ytCoreTitle = UnifiedTrackNormalizer.normalizeCoreTitle(ytTitle)
            val titleScore = MusicApiMatchScoring.calculateTrackTitleMatchScore(targetMeta.coreTitle, ytCoreTitle)
            if (titleScore < 0.72) continue

            val artistKnown = !MusicApiMatchScoring.isPlaceholderArtist(targetMeta.displayArtist)
            val artistScore = if (artistKnown) {
                MusicApiMatchScoring.matchArtistsWithSingerId(targetMeta.displayArtist, item.artistId, ytArtist, "")
            } else 0.75
            if (artistKnown && artistScore < 0.55) continue

            val durPenalty = if (item.durationSeconds > 15 && track.durationSeconds > 15) {
                val diff = abs(item.durationSeconds - track.durationSeconds)
                if (diff > 25) continue
                (diff / 40.0).coerceAtMost(0.35)
            } else 0.0

            val score = (titleScore * 0.55) + (artistScore * 0.45) - durPenalty
            if (score > bestScore) {
                bestScore = score
                best = track
            }
        }
        return best
    }

    internal fun validateAudioFileCompleteness(file: File, expectedDurationSec: Int): Boolean {
        return TempAudioCacheManager.validateCachedAudioFile(file, expectedDurationSec)
    }
}
