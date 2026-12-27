package com.anuj.obsidian.data.remote.unified

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.MusicApiMatchScoring
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.MusicApiStreamResolver
import com.anuj.obsidian.data.remote.ObsidianHttpClient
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
import java.net.URI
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
            val message: String,
            val errorCategory: DownloadErrorCategory = errorKind.toDownloadErrorCategory()
        ) : PlaybackResolution()
    }

    data class DownloadResolutionResult(
        val success: Boolean,
        val downloadedFile: File? = null,
        val resolvedProviderLabel: String = "",
        val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
        val errorMessage: String = "",
        val errorCategory: DownloadErrorCategory = errorKind.toDownloadErrorCategory()
    )

    data class ExtractionProfileSnapshot(
        val trackTitle: String,
        val cacheLookupMs: Long = 0L,
        val candidateLookupMs: Long = 0L,
        val fallbackSearchMs: Long = 0L,
        val runtimeInitMs: Long = 0L,
        val extractionAndDownloadMs: Long = 0L,
        val totalMs: Long = 0L,
        val fromCache: Boolean = false,
        val reusedCandidate: Boolean = false,
        val providerLabel: String = "",
        val recoveryAttempts: Int = 0
    )

    @Volatile
    var lastPlaybackProfile: ExtractionProfileSnapshot? = null
        private set

    private const val MAX_FRESH_EXTRACTION_ATTEMPTS = 2
    private const val MAX_HTTP_404_FRESH_ATTEMPTS = 1
    private const val MAX_FORMATS_PER_EXTRACTION = 2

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

    /**
     * Invalidates a source that failed during Media3 initialization or playback:
     * - Remote HTTP(S) URLs are purged from [UnifiedTrackCandidateStore] so they are never reused.
     * - Temporary cache files strictly inside `context.cacheDir` are deleted without touching
     *   permanent user downloads.
     */
    fun invalidateFailedPlaybackSource(
        context: Context,
        failingUriOrPath: String,
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore
    ) {
        val raw = failingUriOrPath.trim()
        if (raw.isBlank()) return
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            candidateStore.invalidateStreamUrl(raw)
            MusicApiStreamResolver.invalidateCachedStreamUrl(raw)
            return
        }
        val file = when {
            raw.startsWith("file:", ignoreCase = true) -> runCatching { File(URI(raw)) }.getOrNull()
                ?: File(raw.removePrefix("file://").removePrefix("file:"))
            raw.startsWith("/") -> File(raw)
            else -> return
        }
        val cacheRoot = runCatching { context.cacheDir.canonicalPath }.getOrNull() ?: return
        val targetCanonical = runCatching { file.canonicalPath }.getOrNull() ?: return
        if (!targetCanonical.startsWith(cacheRoot + File.separator)) {
            return
        }
        val name = file.name
        val inAllowedCacheFolder = targetCanonical.contains("${File.separator}TempMusic${File.separator}") ||
            targetCanonical.contains("${File.separator}ytdlp_playback_stage${File.separator}") ||
            targetCanonical.contains("${File.separator}PrefetchAudioCache${File.separator}") ||
            targetCanonical.contains("${File.separator}StreamMasterBuffer${File.separator}") ||
            name.startsWith("recovered_stream_") ||
            name.startsWith("alac_dec_")
        if (!inAllowedCacheFolder) return

        TempAudioCacheManager.setActivePlaybackUri(null)
        TempAudioCacheManager.releasePlaybackPin(raw)
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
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

    internal data class YtDlpRecoveryOutcome(
        val success: Boolean,
        val file: File? = null,
        val ext: String = "",
        val durationSeconds: Int = 0,
        val errorKind: YtDlpErrorKind = YtDlpErrorKind.NONE,
        val errorCategory: DownloadErrorCategory = DownloadErrorCategory.NONE,
        val errorMessage: String = "",
        val failureStage: String = "",
        val httpStatus: Int = 0,
        val recoveryAttempts: Int = 0
    )

    private fun isNonRetryableAccessOrUnavailableError(
        errorKind: YtDlpErrorKind,
        category: DownloadErrorCategory,
        failureStage: String
    ): Boolean {
        if (errorKind == YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE ||
            errorKind == YtDlpErrorKind.PO_TOKEN_REQUIRED ||
            errorKind == YtDlpErrorKind.AUTH_REQUIRED ||
            errorKind == YtDlpErrorKind.AGE_RESTRICTED ||
            errorKind == YtDlpErrorKind.GEO_RESTRICTED ||
            errorKind == YtDlpErrorKind.DRM_PROTECTED ||
            errorKind == YtDlpErrorKind.LIVE_UNSUPPORTED ||
            errorKind == YtDlpErrorKind.INSUFFICIENT_STORAGE ||
            errorKind == YtDlpErrorKind.CANCELLED ||
            category == DownloadErrorCategory.USER_CANCELLED ||
            category == DownloadErrorCategory.INSUFFICIENT_STORAGE
        ) {
            return true
        }
        // Canonical watch URL 404 or DNS outage during metadata lookup means host/video itself is unreachable -> fail fast.
        if ((errorKind == YtDlpErrorKind.HTTP_404 ||
                category == DownloadErrorCategory.HTTP_404 ||
                errorKind == YtDlpErrorKind.DNS_FAILURE ||
                category == DownloadErrorCategory.DNS_FAILURE) &&
            failureStage.equals("metadata", ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    private fun shouldAttemptFreshExtractionRecovery(
        errorKind: YtDlpErrorKind,
        category: DownloadErrorCategory,
        failureStage: String = ""
    ): Boolean {
        if (isNonRetryableAccessOrUnavailableError(errorKind, category, failureStage)) {
            return false
        }
        // Respect provider rate limits: do not hammer the same provider with fresh extraction retries after HTTP 429;
        // fail over immediately to an alternate provider instead.
        if (errorKind == YtDlpErrorKind.HTTP_429 || category == DownloadErrorCategory.HTTP_429) {
            return false
        }
        if (category == DownloadErrorCategory.EXTRACTION_FAILURE) {
            return failureStage.equals("download", ignoreCase = true)
        }
        return category == DownloadErrorCategory.HTTP_403 ||
            category == DownloadErrorCategory.HTTP_404 ||
            category == DownloadErrorCategory.HTTP_5XX ||
            category == DownloadErrorCategory.CLIENT_RELOAD_REQUIRED ||
            category == DownloadErrorCategory.INVALID_MEDIA_URL ||
            category == DownloadErrorCategory.UNSUPPORTED_FORMAT ||
            category == DownloadErrorCategory.CONNECTION_TIMEOUT ||
            category == DownloadErrorCategory.DNS_FAILURE ||
            errorKind == YtDlpErrorKind.HTTP_403 ||
            errorKind == YtDlpErrorKind.HTTP_404 ||
            errorKind == YtDlpErrorKind.HTTP_5XX ||
            errorKind == YtDlpErrorKind.CLIENT_RELOAD_REQUIRED ||
            errorKind == YtDlpErrorKind.JS_CHALLENGE_FAILED
    }

    /**
     * Resilient bounded `yt-dlp` transfer with automatic HTTP 403 recovery:
     * 1. Attempts primary `ytDlpEngine.downloadAudio(...)` (fast path when healthy).
     * 2. On HTTP 403 / stale URL / transient failure, invalidates any failed temporary URL so
     *    the exact same failed URL is NEVER retried, waits with bounded exponential backoff,
     *    performs fresh `ytDlpEngine.extractInfo(...)`, and transfers newly generated candidate
     *    format URLs while preserving all required `http_headers`.
     * 3. Validates the resulting audio container before committing.
     * 4. Immediately propagates [CancellationException] and stops early on [DownloadErrorCategory.INSUFFICIENT_STORAGE].
     */
    internal suspend fun executeYtDlpDownloadWith403Recovery(
        ytUrl: String,
        outputDir: File,
        stem: String,
        audioQualityId: String,
        preferredExt: String,
        expectedDurationSec: Int,
        ytDlpEngine: YtDlpEngine,
        candidateStore: UnifiedTrackCandidateStore,
        failedUrls: MutableSet<String>,
        urlTransferFn: suspend (
            url: String,
            headers: Map<String, String>,
            destFile: File,
            onProgress: (Long, Long, Float) -> Unit
        ) -> FlacStreamBufferManager.StreamDownloadAttemptResult = { url, headers, dest, prog ->
            FlacStreamBufferManager.downloadUrlWithHeaders(
                targetUrl = url,
                outputFile = dest,
                httpHeaders = headers,
                onProgress = prog
            )
        },
        backoffDelayFn: suspend (Long) -> Unit = { ms -> kotlinx.coroutines.delay(ms) },
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedKbps: Float) -> Unit = { _, _, _ -> }
    ): YtDlpRecoveryOutcome {
        currentCoroutineContext().ensureActive()
        val primary = ytDlpEngine.downloadAudio(
            url = ytUrl,
            outputDir = outputDir,
            fileStem = stem,
            audioQualityId = audioQualityId,
            preferredExt = preferredExt,
            onProgress = { prog ->
                val speedKbps = (prog.speedBytesPerSec * 8f) / 1000f
                val total = prog.totalBytes.takeIf { it > 0L } ?: prog.downloadedBytes
                onProgress(prog.downloadedBytes, total, speedKbps.coerceAtLeast(0f))
            }
        )
        val primaryFile = primary.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
        val primaryDuration = primary.durationSeconds.takeIf { it > 0 } ?: expectedDurationSec
        if (primary.ok &&
            primaryFile != null &&
            TempAudioCacheManager.validateCachedAudioFile(primaryFile, primaryDuration)
        ) {
            return YtDlpRecoveryOutcome(
                success = true,
                file = primaryFile,
                ext = primary.ext.ifBlank { preferredExt.lowercase() },
                durationSeconds = primaryDuration
            )
        }

        if (primary.failedUrls.isNotEmpty()) {
            primary.failedUrls.forEach { badUrl ->
                val cleanBad = badUrl.trim()
                if (cleanBad.isNotBlank()) {
                    failedUrls.add(cleanBad)
                    candidateStore.invalidateStreamUrl(cleanBad)
                }
            }
        }

        val initialKind = if (primary.errorKind != YtDlpErrorKind.NONE) {
            primary.errorKind
        } else {
            YtDlpErrorKind.fromCode(null, primary.errorMessage)
        }
        val initialCategory = when {
            initialKind == YtDlpErrorKind.CANCELLED -> DownloadErrorCategory.USER_CANCELLED
            initialKind != YtDlpErrorKind.UNKNOWN && initialKind != YtDlpErrorKind.NONE -> initialKind.toDownloadErrorCategory()
            else -> DownloadErrorClassifier.classifyFromMessage(primary.errorMessage)
        }
        val initialFailureStage = primary.failureStage.trim()
        val initialHttpStatus = primary.httpStatus
        val initialSanitizedMsg = DownloadErrorClassifier.sanitizeDiagnosticMessage(primary.errorMessage)
            .ifBlank { DownloadErrorClassifier.formatUserError(initialCategory, primary.errorMessage) }

        if (initialCategory == DownloadErrorCategory.USER_CANCELLED) {
            throw CancellationException("Download cancelled")
        }
        if (!shouldAttemptFreshExtractionRecovery(initialKind, initialCategory, initialFailureStage)) {
            return YtDlpRecoveryOutcome(
                success = false,
                errorKind = initialKind,
                errorCategory = initialCategory,
                errorMessage = initialSanitizedMsg,
                failureStage = initialFailureStage,
                httpStatus = initialHttpStatus,
                recoveryAttempts = 0
            )
        }

        val maxAttemptsForError = when {
            initialKind == YtDlpErrorKind.HTTP_404 ||
                initialCategory == DownloadErrorCategory.HTTP_404 ||
                initialKind == YtDlpErrorKind.HTTP_5XX ||
                initialCategory == DownloadErrorCategory.HTTP_5XX ||
                initialKind == YtDlpErrorKind.CLIENT_RELOAD_REQUIRED ||
                initialCategory == DownloadErrorCategory.CLIENT_RELOAD_REQUIRED ||
                initialCategory == DownloadErrorCategory.DNS_FAILURE ||
                initialCategory == DownloadErrorCategory.EXTRACTION_FAILURE -> MAX_HTTP_404_FRESH_ATTEMPTS
            else -> MAX_FRESH_EXTRACTION_ATTEMPTS
        }

        val engineVer = primary.extractorVersion.ifBlank { ytDlpEngine.status.value.ytDlpVersion }
        val ejsVer = primary.ejsVersion.ifBlank { ytDlpEngine.status.value.ytDlpEjsVersion }
        var lastKind = initialKind
        var lastCategory = initialCategory
        var lastMessage = initialSanitizedMsg
        var lastStage = initialFailureStage
        var lastHttpStatus = initialHttpStatus
        var recoveryAttempts = 0

        for (attempt in 1..maxAttemptsForError) {
            currentCoroutineContext().ensureActive()
            recoveryAttempts = attempt
            val delayMs = DownloadErrorClassifier.computeBackoffMs(attempt)
            Log.i(
                TAG,
                "yt-dlp recovery attempt=$attempt/$maxAttemptsForError provider=yt-dlp stage=${lastStage.ifBlank { "download" }} " +
                    "category=${lastCategory.code} http=$lastHttpStatus ytDlp=$engineVer ejs=$ejsVer " +
                    "clientProfile=${primary.clientProfile.ifBlank { "default" }} backoffMs=$delayMs"
            )
            backoffDelayFn(delayMs)
            currentCoroutineContext().ensureActive()

            val freshExtract = try {
                ytDlpEngine.extractInfoFresh(ytUrl, audioQualityId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val cat = DownloadErrorClassifier.classifyThrowable(t)
                lastCategory = cat
                lastKind = YtDlpErrorKind.fromCode(cat.code, t.message)
                lastMessage = DownloadErrorClassifier.formatUserError(cat, t.message)
                lastStage = "metadata"
                if (!cat.isRetryable || cat == DownloadErrorCategory.HTTP_429) break
                continue
            }

            if (!freshExtract.ok || freshExtract.tracks.isEmpty()) {
                val errKind = if (freshExtract.errorKind != YtDlpErrorKind.NONE) {
                    freshExtract.errorKind
                } else {
                    YtDlpErrorKind.fromCode(null, freshExtract.errorMessage)
                }
                val errCat = if (errKind != YtDlpErrorKind.UNKNOWN && errKind != YtDlpErrorKind.NONE) {
                    errKind.toDownloadErrorCategory()
                } else {
                    DownloadErrorClassifier.classifyFromMessage(freshExtract.errorMessage)
                }
                if (errCat == DownloadErrorCategory.USER_CANCELLED) {
                    throw CancellationException("Fresh extraction cancelled")
                }
                val errStage = freshExtract.failureStage.ifBlank { "metadata" }
                lastKind = errKind
                lastCategory = errCat
                lastStage = errStage
                lastHttpStatus = freshExtract.httpStatus
                lastMessage = DownloadErrorClassifier.formatUserError(errCat, freshExtract.errorMessage)
                Log.w(
                    TAG,
                    "yt-dlp fresh extract failed provider=yt-dlp stage=$errStage kind=${errKind.code} " +
                        "http=${freshExtract.httpStatus} ytDlp=${freshExtract.extractorVersion.ifBlank { engineVer }} " +
                        "ejs=${freshExtract.ejsVersion.ifBlank { ejsVer }} clientProfile=${freshExtract.clientProfile}"
                )
                if (!errCat.isRetryable ||
                    errCat == DownloadErrorCategory.HTTP_429 ||
                    isNonRetryableAccessOrUnavailableError(errKind, errCat, errStage)
                ) break
                continue
            }

            // A "successful" extract can still return zero tracks (live/geo oddities); treat it
            // like the retryable-error path above instead of crashing on first().
            val freshTrack = freshExtract.tracks.firstOrNull() ?: break
            if (freshTrack.videoId.isNotBlank()) {
                candidateStore.putCachedMetadata(
                    videoId = freshTrack.videoId,
                    webpageUrl = freshTrack.webpageUrl.ifBlank { ytUrl },
                    title = freshTrack.title,
                    artist = freshTrack.artist,
                    durationSeconds = freshTrack.durationSeconds,
                    thumbnailUrl = freshTrack.thumbnailUrl
                )
            }
            val candidateFormats = freshTrack.formats
                .filter { fmt ->
                    val u = fmt.url.trim()
                    u.isNotBlank() &&
                        u !in failedUrls &&
                        !isStreamUrlExpired(u)
                }
                .take(MAX_FORMATS_PER_EXTRACTION)

            if (candidateFormats.isEmpty()) {
                if (lastCategory != DownloadErrorCategory.HTTP_403 && lastCategory != DownloadErrorCategory.HTTP_404) {
                    lastCategory = DownloadErrorCategory.INVALID_MEDIA_URL
                    lastKind = YtDlpErrorKind.INVALID_MEDIA_URL
                    lastMessage = DownloadErrorCategory.INVALID_MEDIA_URL.userMessage
                }
                continue
            }

            for (fmt in candidateFormats) {
                currentCoroutineContext().ensureActive()
                val freshUrl = fmt.url.trim()
                val fmtExt = fmt.ext.lowercase().ifBlank { preferredExt.lowercase().ifBlank { "m4a" } }
                val destFile = File(outputDir, "${stem}_rec_${attempt}.${fmtExt}")
                val transfer = urlTransferFn(freshUrl, fmt.httpHeaders, destFile, onProgress)
                val effectiveDur = freshTrack.durationSeconds.takeIf { it > 0 } ?: expectedDurationSec
                if (transfer.success &&
                    transfer.file != null &&
                    TempAudioCacheManager.validateCachedAudioFile(transfer.file, effectiveDur)
                ) {
                    return YtDlpRecoveryOutcome(
                        success = true,
                        file = transfer.file,
                        ext = fmtExt,
                        durationSeconds = effectiveDur,
                        recoveryAttempts = recoveryAttempts
                    )
                }

                runCatching { if (destFile.exists()) destFile.delete() }
                if (transfer.errorCategory == DownloadErrorCategory.USER_CANCELLED) {
                    throw CancellationException("Recovered stream transfer cancelled")
                }
                if (transfer.errorCategory == DownloadErrorCategory.HTTP_403 ||
                    transfer.errorCategory == DownloadErrorCategory.HTTP_404 ||
                    transfer.errorCategory == DownloadErrorCategory.HTTP_429 ||
                    transfer.errorCategory == DownloadErrorCategory.INVALID_MEDIA_URL ||
                    transfer.errorCategory == DownloadErrorCategory.UNSUPPORTED_FORMAT ||
                    transfer.httpCode in setOf(401, 403, 404, 410, 415)
                ) {
                    failedUrls.add(freshUrl)
                    candidateStore.invalidateStreamUrl(freshUrl)
                }
                lastCategory = transfer.errorCategory.takeIf { it != DownloadErrorCategory.NONE }
                    ?: DownloadErrorCategory.EXTRACTION_FAILURE
                lastKind = YtDlpErrorKind.fromCode(lastCategory.code, transfer.diagnosticMessage)
                lastMessage = DownloadErrorClassifier.formatUserError(lastCategory, transfer.diagnosticMessage)
                lastStage = "download"
                lastHttpStatus = transfer.httpCode
                if (lastCategory == DownloadErrorCategory.INSUFFICIENT_STORAGE) {
                    return YtDlpRecoveryOutcome(
                        success = false,
                        errorKind = YtDlpErrorKind.INSUFFICIENT_STORAGE,
                        errorCategory = DownloadErrorCategory.INSUFFICIENT_STORAGE,
                        errorMessage = DownloadErrorCategory.INSUFFICIENT_STORAGE.userMessage,
                        failureStage = "download",
                        httpStatus = transfer.httpCode,
                        recoveryAttempts = recoveryAttempts
                    )
                }
            }
        }

        return YtDlpRecoveryOutcome(
            success = false,
            errorKind = lastKind,
            errorCategory = lastCategory,
            errorMessage = lastMessage,
            failureStage = lastStage,
            httpStatus = lastHttpStatus,
            recoveryAttempts = recoveryAttempts
        )
    }

    // Playback callers never pass a quality; honor the persisted setting instead of
    // the hardcoded default so the user's quality choice actually applies to playback.
    private fun readSavedAudioQualityId(context: Context): String {
        val saved = runCatching {
            context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
                .getString("audioQualityId", null)
        }.getOrNull()
        return if (saved in setOf("hi_res_192", "hi_res_96", "cd_44", "high_320")) saved!! else "hi_res_96"
    }

    suspend fun resolveForPlayback(
        context: Context,
        item: SearchResultItem,
        ytDlpEngine: YtDlpEngine = ChaquopyYtDlpEngine.getInstance(context),
        audioQualityId: String? = null,
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore,
        enabledIdsOverride: Set<String>? = null,
        catalogStreamOverride: (suspend (SearchResultItem) -> String)? = null,
        urlTransferOverride: (suspend (String, Map<String, String>, File, (Long, Long, Float) -> Unit) -> FlacStreamBufferManager.StreamDownloadAttemptResult)? = null,
        backoffDelayOverride: (suspend (Long) -> Unit)? = null,
        excludedUrls: Set<String> = emptySet(),
        excludedProviders: Set<String> = emptySet()
    ): PlaybackResolution = withContext(Dispatchers.IO) {
        val totalStartNs = System.nanoTime()
        val effectiveAudioQualityId = audioQualityId ?: readSavedAudioQualityId(context)
        currentCoroutineContext().ensureActive()
        val enabledIds = enabledIdsOverride ?: MusicApiService.getEnabledExtensionIds()
        val catalogStreamEnabled = "jiosaavn" in enabledIds || "soundcloud" in enabledIds
        val ytDlpEnabled = "ytmusic-spotiflac" in enabledIds || "yt-dlp" in enabledIds
        val normalizedExcludedProviders = excludedProviders
            .map { ProviderPerformanceTracker.inferProviderId(it) }
            .toSet()
        val attemptedProviders = LinkedHashSet<String>(normalizedExcludedProviders)
        val engineStatus = ytDlpEngine.status.value

        val candStartNs = System.nanoTime()
        val candidates = candidateStore.getCandidatesForItem(item)
        val ytCandidates = candidates.filter {
            it.providerType == ExtractionProviderType.YT_DLP ||
                it.youtubeVideoId.isNotBlank() ||
                UnifiedTrackNormalizer.isYouTubeUrl(it.sourceUrl)
        }
        val ytCandidate = ytCandidates.firstOrNull()
        val directCatalogCandidate = candidates.firstOrNull {
            it.providerType == ExtractionProviderType.CATALOG_DIRECT && it.directStreamUrls.isNotEmpty()
        }
        val candidateLookupMs = (System.nanoTime() - candStartNs) / 1_000_000L

        val normalizedExcluded = excludedUrls.map { it.trim() }.filter { it.isNotBlank() }.toSet()

        // 1. Reuse existing valid TempMusic file immediately if present (check videoId key AND canonical title/artist key)
        val cacheStartNs = System.nanoTime()
        val initialCacheKey = TempAudioCacheManager.buildCacheKey(
            videoId = ytCandidate?.youtubeVideoId.orEmpty(),
            title = item.title,
            artist = item.artist,
            qualityId = effectiveAudioQualityId,
            durationSeconds = item.durationSeconds
        )
        val fallbackMetaCacheKey = if (!ytCandidate?.youtubeVideoId.isNullOrBlank()) {
            TempAudioCacheManager.buildCacheKey(
                videoId = "",
                title = item.title,
                artist = item.artist,
                qualityId = effectiveAudioQualityId,
                durationSeconds = item.durationSeconds
            )
        } else {
            ""
        }
        val reusedCachedFile = (TempAudioCacheManager.findReusableCachedFile(context, initialCacheKey, item.durationSeconds)
            ?: fallbackMetaCacheKey.takeIf { it.isNotBlank() }?.let {
                TempAudioCacheManager.findReusableCachedFile(context, it, item.durationSeconds)
            })?.takeIf { candidateFile ->
                val uriStr = candidateFile.toURI().toString()
                uriStr !in normalizedExcluded && candidateFile.absolutePath !in normalizedExcluded
            }
        val cacheLookupMs = (System.nanoTime() - cacheStartNs) / 1_000_000L
        if (reusedCachedFile != null) {
            val totalMs = (System.nanoTime() - totalStartNs) / 1_000_000L
            lastPlaybackProfile = ExtractionProfileSnapshot(
                trackTitle = item.title,
                cacheLookupMs = cacheLookupMs,
                candidateLookupMs = candidateLookupMs,
                totalMs = totalMs,
                fromCache = true,
                reusedCandidate = ytCandidate != null,
                providerLabel = item.provider.ifBlank { "Cached Audio" }
            )
            Log.i(TAG, "resolveForPlayback('${item.title}'): TempMusic cache HIT ${reusedCachedFile.name} (${totalMs}ms)")
            return@withContext PlaybackResolution.Success(
                playableUriOrUrl = reusedCachedFile.toURI().toString(),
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
        var lastErrorCategory = DownloadErrorCategory.UNKNOWN
        var lastErrorMessage = ""
        var fallbackSearchMs = 0L
        var extractionAndDownloadMs = 0L
        var reusedCandidate = ytCandidates.isNotEmpty()
        var totalRecoveryAttempts = 0
        val failedUrls = LinkedHashSet<String>(normalizedExcluded)

        fun recordProfile(providerLabel: String, fromCache: Boolean = false) {
            val totalMs = (System.nanoTime() - totalStartNs) / 1_000_000L
            lastPlaybackProfile = ExtractionProfileSnapshot(
                trackTitle = item.title,
                cacheLookupMs = cacheLookupMs,
                candidateLookupMs = candidateLookupMs,
                fallbackSearchMs = fallbackSearchMs,
                extractionAndDownloadMs = extractionAndDownloadMs,
                totalMs = totalMs,
                fromCache = fromCache,
                reusedCandidate = reusedCandidate,
                providerLabel = providerLabel,
                recoveryAttempts = totalRecoveryAttempts
            )
        }

        suspend fun tryCatalogPlayback(): PlaybackResolution.Success? {
            currentCoroutineContext().ensureActive()
            if (!attemptedProviders.add(ProviderPerformanceTracker.PROVIDER_CATALOG)) {
                Log.d(TAG, "resolveForPlayback(trackId=${item.id}): skipping already-attempted/excluded provider=catalog")
                return null
            }
            if (catalogStreamOverride != null) {
                val overridden = catalogStreamOverride.invoke(item).trim()
                if (overridden.isNotBlank() &&
                    overridden !in failedUrls &&
                    isUsablePlaybackStreamUrl(overridden)
                ) {
                    val label = directCatalogCandidate?.providerLabel?.ifBlank { "Catalog Stream" } ?: "Catalog Stream"
                    recordProfile(providerLabel = label)
                    return PlaybackResolution.Success(
                        playableUriOrUrl = overridden,
                        providerLabel = label,
                        durationSeconds = item.durationSeconds
                    )
                }
                return null
            }
            if (!catalogStreamEnabled && item.streamUrl.isBlank()) return null
            val directUrls = (directCatalogCandidate?.directStreamUrls.orEmpty() +
                item.streamUrl.split(",").map { it.trim() })
                .filter { it !in failedUrls && isUsablePlaybackStreamUrl(it) }
                .distinct()

            // Lossless-first probing, but phased so a dead/slow lossless URL can never
            // starve normal (lossy) playback: lossless gets a short probe window, then
            // the lossy candidates run with the original full timeout, exactly as before.
            // Only the phase that actually failed has its URLs invalidated.
            val (losslessUrls, lossyUrls) = if (effectiveAudioQualityId == "high_320") {
                emptyList<String>() to directUrls
            } else {
                directUrls.partition { url ->
                    val path = url.substringBefore('?').lowercase()
                    path.endsWith(".flac") || path.endsWith(".wav") ||
                        path.endsWith(".alac") || path.endsWith(".dsf") || path.endsWith(".dff")
                }
            }
            val probePhases = ArrayList<Pair<List<String>, Long>>(2)
            if (losslessUrls.isNotEmpty()) probePhases.add(losslessUrls to 7_500L)
            if (lossyUrls.isNotEmpty()) probePhases.add(lossyUrls to 4_500L)
            for ((phaseUrls, phaseTimeoutMs) in probePhases) {
                currentCoroutineContext().ensureActive()
                val catDirectStartNs = System.nanoTime()
                val chosenResult = withTimeoutOrNull(phaseTimeoutMs) {
                    MusicApiService.selectFirstWorkingStreamUrl(
                        item.copy(streamUrl = phaseUrls.joinToString(","), isMetadataOnly = false)
                    )
                }
                val chosen = chosenResult.orEmpty()
                val catDirectElapsedMs = (System.nanoTime() - catDirectStartNs) / 1_000_000L
                if (chosen !in failedUrls && isUsablePlaybackStreamUrl(chosen)) {
                    ProviderPerformanceTracker.recordSuccess(ProviderPerformanceTracker.PROVIDER_CATALOG, catDirectElapsedMs)
                    val label = directCatalogCandidate?.providerLabel?.ifBlank { item.provider } ?: item.provider
                    recordProfile(providerLabel = label)
                    return PlaybackResolution.Success(
                        playableUriOrUrl = chosen,
                        providerLabel = label,
                        durationSeconds = item.durationSeconds
                    )
                }
                // null result = phase timed out with probes unresolved: those URLs
                // are unproven, not bad — leave them for the catalog fallback
                // below instead of poisoning the candidate store. Only a
                // completed empty result (every probe finished unreachable)
                // earns invalidation.
                if (chosenResult != null) {
                    phaseUrls.forEach { bad ->
                        failedUrls.add(bad)
                        candidateStore.invalidateStreamUrl(bad)
                    }
                }
            }

            if (catalogStreamEnabled) {
                val catStartNs = System.nanoTime()
                val resolved = withTimeoutOrNull(7500L) {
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
                val catElapsedMs = (System.nanoTime() - catStartNs) / 1_000_000L
                val resolvedUrls = resolved.split(",")
                    .map { it.trim() }
                    .filter { it !in failedUrls && isUsablePlaybackStreamUrl(it) }
                    .distinct()
                // Lossless first priority (unless 320k tier selected): stable-
                // partition true-lossless extensions ahead for probing.
                val candidateUrls = if (effectiveAudioQualityId == "high_320") {
                    resolvedUrls
                } else {
                    val (losslessCands, restCands) = resolvedUrls.partition { url ->
                        val path = url.substringBefore('?').lowercase()
                        path.endsWith(".flac") || path.endsWith(".wav") ||
                            path.endsWith(".alac") || path.endsWith(".dsf") || path.endsWith(".dff")
                    }
                    if (losslessCands.isEmpty() || restCands.isEmpty()) resolvedUrls else losslessCands + restCands
                }
                var probeErrCategory = DownloadErrorCategory.HTTP_404
                for (candUrl in candidateUrls) {
                    currentCoroutineContext().ensureActive()
                    val probe = withTimeoutOrNull(4500L) {
                        MusicApiStreamResolver.probeStreamUrlReachable(candUrl)
                    }
                    if (probe?.reachable == true) {
                        val totalCatMs = (System.nanoTime() - catStartNs) / 1_000_000L
                        ProviderPerformanceTracker.recordSuccess(ProviderPerformanceTracker.PROVIDER_CATALOG, totalCatMs)
                        recordProfile(providerLabel = "Catalog Stream")
                        return PlaybackResolution.Success(
                            playableUriOrUrl = candUrl,
                            providerLabel = "Catalog Stream",
                            durationSeconds = item.durationSeconds
                        )
                    } else {
                        failedUrls.add(candUrl)
                        candidateStore.invalidateStreamUrl(candUrl)
                        if (probe != null && probe.errorCategory != DownloadErrorCategory.NONE) {
                            probeErrCategory = probe.errorCategory
                        } else if (probe == null) {
                            probeErrCategory = DownloadErrorCategory.CONNECTION_TIMEOUT
                        }
                    }
                }
                if (candidateUrls.isEmpty()) {
                    probeErrCategory = DownloadErrorCategory.EXTRACTION_FAILURE
                }
                lastErrorCategory = probeErrCategory
                ProviderPerformanceTracker.recordFailure(
                    ProviderPerformanceTracker.PROVIDER_CATALOG,
                    catElapsedMs,
                    probeErrCategory
                )
            }
            return null
        }

        suspend fun tryYtDlpPlayback(): PlaybackResolution.Success? {
            if (!ytDlpEnabled) return null
            currentCoroutineContext().ensureActive()
            if (!attemptedProviders.add(ProviderPerformanceTracker.PROVIDER_YT_DLP)) {
                Log.d(TAG, "resolveForPlayback(trackId=${item.id}): skipping already-attempted/excluded provider=yt-dlp")
                return null
            }

            val searchStartNs = System.nanoTime()
            val targetsToTry = resolveTargetYouTubeCandidates(
                item = item,
                ytCandidates = ytCandidates,
                ytDlpEngine = ytDlpEngine,
                candidateStore = candidateStore
            )
            val searchElapsedMs = (System.nanoTime() - searchStartNs) / 1_000_000L
            if (ytCandidates.isEmpty()) {
                fallbackSearchMs += searchElapsedMs
            }

            if (targetsToTry.isEmpty()) {
                lastErrorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE
                lastErrorCategory = DownloadErrorCategory.EXTRACTION_FAILURE
                lastErrorMessage = "No matching YouTube source found for '${item.title}'."
                return null
            }

            for ((ytUrl, ytVideoId) in targetsToTry) {
                currentCoroutineContext().ensureActive()
                val ytCacheKey = TempAudioCacheManager.buildCacheKey(
                    videoId = ytVideoId,
                    title = item.title,
                    artist = item.artist,
                    qualityId = effectiveAudioQualityId
                )

                // Deduplicate concurrent playback download requests for the same track/quality
                val resolved = TempAudioCacheManager.withSingleFlight(ytCacheKey) {
                    currentCoroutineContext().ensureActive()
                    TempAudioCacheManager.findReusableCachedFile(context, ytCacheKey, item.durationSeconds)?.let { cached ->
                        recordProfile(providerLabel = "YouTube (yt-dlp)", fromCache = true)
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
                    val dlStartNs = System.nanoTime()
                    try {
                        val outcome = executeYtDlpDownloadWith403Recovery(
                            ytUrl = ytUrl,
                            outputDir = stagingDir,
                            stem = stem,
                            audioQualityId = effectiveAudioQualityId,
                            preferredExt = "M4A",
                            expectedDurationSec = item.durationSeconds,
                            ytDlpEngine = ytDlpEngine,
                            candidateStore = candidateStore,
                            failedUrls = failedUrls,
                            urlTransferFn = urlTransferOverride ?: { u, h, f, p ->
                                FlacStreamBufferManager.downloadUrlWithHeaders(u, f, h, onProgress = p)
                            },
                            backoffDelayFn = backoffDelayOverride ?: { ms -> kotlinx.coroutines.delay(ms) }
                        )
                        extractionAndDownloadMs += (System.nanoTime() - dlStartNs) / 1_000_000L
                        totalRecoveryAttempts += outcome.recoveryAttempts
                        val downloaded = outcome.file
                        val effectiveExpectedDuration = outcome.durationSeconds.takeIf { it > 0 } ?: item.durationSeconds
                        if (outcome.success &&
                            downloaded != null &&
                            TempAudioCacheManager.validateCachedAudioFile(downloaded, effectiveExpectedDuration)
                        ) {
                            val cachedFile = TempAudioCacheManager.commitToCache(
                                context = context,
                                sourceFile = downloaded,
                                cacheKey = ytCacheKey,
                                preferredExt = outcome.ext.ifBlank { "m4a" },
                                expectedDurationSec = effectiveExpectedDuration,
                                alreadyValidated = true,
                                moveSource = true
                            )
                            if (cachedFile != null) {
                                committedFile = cachedFile
                                ProviderPerformanceTracker.recordSuccess(
                                    ProviderPerformanceTracker.PROVIDER_YT_DLP,
                                    (System.nanoTime() - dlStartNs) / 1_000_000L
                                )
                                recordProfile(providerLabel = "YouTube (yt-dlp)", fromCache = false)
                                return@withSingleFlight PlaybackResolution.Success(
                                    playableUriOrUrl = cachedFile.toURI().toString(),
                                    providerLabel = "YouTube (yt-dlp)",
                                    durationSeconds = effectiveExpectedDuration
                                )
                            } else {
                                lastErrorKind = YtDlpErrorKind.UNSUPPORTED_FORMAT
                                lastErrorCategory = DownloadErrorCategory.UNSUPPORTED_FORMAT
                                lastErrorMessage = DownloadErrorCategory.UNSUPPORTED_FORMAT.userMessage
                                ProviderPerformanceTracker.recordFailure(
                                    ProviderPerformanceTracker.PROVIDER_YT_DLP,
                                    (System.nanoTime() - dlStartNs) / 1_000_000L,
                                    DownloadErrorCategory.UNSUPPORTED_FORMAT
                                )
                                return@withSingleFlight null
                            }
                        } else {
                            lastErrorKind = outcome.errorKind
                            lastErrorCategory = outcome.errorCategory
                            lastErrorMessage = outcome.errorMessage.ifBlank { outcome.errorKind.userMessage }
                            ProviderPerformanceTracker.recordFailure(
                                ProviderPerformanceTracker.PROVIDER_YT_DLP,
                                (System.nanoTime() - dlStartNs) / 1_000_000L,
                                outcome.errorCategory
                            )
                            return@withSingleFlight null
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } finally {
                        TempAudioCacheManager.releaseActiveStageStem(stem)
                        cleanupStemArtifacts(stagingDir, stem, keepFile = committedFile)
                    }
                }
                if (resolved != null) return resolved
                if (lastErrorCategory == DownloadErrorCategory.INSUFFICIENT_STORAGE) {
                    return null
                }
            }
            return null
        }

        // Order depends on origin, direct playable URL presence, active rate-limit cooldowns, and
        // historical provider health/speed, always preserving full bidirectional fallback cleanly
        // without ever retrying a provider that already failed for this request.
        val hasDirectCatalogUrl = (directCatalogCandidate != null && directCatalogCandidate.directStreamUrls.any { isUsablePlaybackStreamUrl(it) }) ||
            item.streamUrl.split(",").any { u ->
                val t = u.trim()
                t.isNotBlank() && !UnifiedTrackNormalizer.isYouTubeUrl(t) && isUsablePlaybackStreamUrl(t)
            }
        val ytRateLimited = ProviderPerformanceTracker.isProviderRateLimited(ProviderPerformanceTracker.PROVIDER_YT_DLP)
        val catalogRateLimited = ProviderPerformanceTracker.isProviderRateLimited(ProviderPerformanceTracker.PROVIDER_CATALOG)
        val preferYtByHealth = !hasDirectCatalogUrl &&
            ytDlpEnabled &&
            ytCandidates.isNotEmpty() &&
            !ytRateLimited &&
            (catalogRateLimited || !ProviderPerformanceTracker.shouldPreferProvider(
                ProviderPerformanceTracker.PROVIDER_CATALOG,
                ProviderPerformanceTracker.PROVIDER_YT_DLP
            ))

        val tryYtFirst = when {
            ytRateLimited && !catalogRateLimited && (catalogStreamEnabled || catalogStreamOverride != null || hasDirectCatalogUrl) -> false
            catalogRateLimited && !ytRateLimited && ytDlpEnabled -> true
            else -> (itemOriginatedFromYt || preferYtByHealth) && ytDlpEnabled
        }

        if (tryYtFirst) {
            tryYtDlpPlayback()?.let {
                Log.i(
                    TAG,
                    "resolveForPlayback(trackId=${item.id}, provider=${it.providerLabel}, stage=resolve, " +
                        "ytDlp=${engineStatus.ytDlpVersion}, ejs=${engineStatus.ytDlpEjsVersion}, outcome=success, fromCache=${it.fromCache})"
                )
                return@withContext it
            }
            Log.i(
                TAG,
                "resolveForPlayback(trackId=${item.id}, provider=yt-dlp, stage=fallback, category=${lastErrorCategory.code}, " +
                    "ytDlp=${engineStatus.ytDlpVersion}, ejs=${engineStatus.ytDlpEjsVersion}, decision=try_catalog)"
            )
            tryCatalogPlayback()?.let {
                Log.i(
                    TAG,
                    "resolveForPlayback(trackId=${item.id}, provider=${it.providerLabel}, stage=fallback_resolve, outcome=success)"
                )
                return@withContext it
            }
        } else {
            tryCatalogPlayback()?.let {
                Log.i(
                    TAG,
                    "resolveForPlayback(trackId=${item.id}, provider=${it.providerLabel}, stage=resolve, outcome=success, fromCache=${it.fromCache})"
                )
                return@withContext it
            }
            Log.i(
                TAG,
                "resolveForPlayback(trackId=${item.id}, provider=catalog, stage=fallback, category=${lastErrorCategory.code}, decision=try_ytdlp)"
            )
            tryYtDlpPlayback()?.let {
                Log.i(
                    TAG,
                    "resolveForPlayback(trackId=${item.id}, provider=${it.providerLabel}, stage=fallback_resolve, " +
                        "ytDlp=${engineStatus.ytDlpVersion}, ejs=${engineStatus.ytDlpEjsVersion}, outcome=success, fromCache=${it.fromCache})"
                )
                return@withContext it
            }
        }

        // Universal last resort: neither the item's native provider nor the catalog produced a
        // stream, so look for the SAME song on another enabled provider (shared resolver with
        // playlist browsing). Bounded by a timeout and skipped offline / on storage failures.
        if (!ObsidianHttpClient.isAppOfflineMode &&
            lastErrorCategory != DownloadErrorCategory.INSUFFICIENT_STORAGE
        ) {
            val alternateSource = withTimeoutOrNull(15_000L) {
                CrossProviderTrackFallback.findAlternateSource(
                    item = item,
                    enabledIds = enabledIds,
                    verifyReachable = true,
                    excludedProviderIds = normalizedExcludedProviders
                )
            }
            if (alternateSource != null) {
                recordProfile(providerLabel = alternateSource.providerLabel)
                Log.i(
                    TAG,
                    "resolveForPlayback(trackId=${item.id}, provider=${alternateSource.providerLabel}, " +
                        "stage=cross_provider_fallback, outcome=success, score=${alternateSource.score})"
                )
                return@withContext PlaybackResolution.Success(
                    playableUriOrUrl = alternateSource.item.streamUrl,
                    providerLabel = alternateSource.providerLabel,
                    durationSeconds = item.durationSeconds
                )
            }
        }

        val finalMsg = lastErrorMessage.ifBlank {
            if (!catalogStreamEnabled && !ytDlpEnabled) {
                "No active streaming provider enabled in Extensions"
            } else {
                DownloadErrorClassifier.formatUserError(lastErrorCategory)
            }
        }
        Log.w(
            TAG,
            "resolveForPlayback(trackId=${item.id}, stage=terminal_failure, category=${lastErrorCategory.code}, " +
                "kind=${lastErrorKind.code}, attemptedProviders=$attemptedProviders, " +
                "ytDlp=${engineStatus.ytDlpVersion}, ejs=${engineStatus.ytDlpEjsVersion}, " +
                "reason='${DownloadErrorClassifier.sanitizeDiagnosticMessage(finalMsg)}')"
        )
        recordProfile(providerLabel = "Failed")
        PlaybackResolution.Failure(
            errorKind = lastErrorKind,
            message = finalMsg,
            errorCategory = lastErrorCategory
        )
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
        urlTransferOverride: (suspend (String, Map<String, String>, File, (Long, Long, Float) -> Unit) -> FlacStreamBufferManager.StreamDownloadAttemptResult)? = null,
        backoffDelayOverride: (suspend (Long) -> Unit)? = null,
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
        var lastErrorCategory = DownloadErrorCategory.UNKNOWN
        var lastErrorMsg = ""
        val failedUrls = LinkedHashSet<String>()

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
            var urlsToTry = allDirectUrls.filter { it !in failedUrls }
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
                    .filter { isUsablePlaybackStreamUrl(it) && it !in failedUrls }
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
            // Invalidate failed direct URLs so subsequent retries never reuse them
            urlsToTry.forEach { badUrl ->
                failedUrls.add(badUrl)
                candidateStore.invalidateStreamUrl(badUrl)
            }
            return null
        }

        suspend fun tryYtDlpDownload(): DownloadResolutionResult? {
            if (!ytDlpEnabled) return null
            currentCoroutineContext().ensureActive()

            val ytCandidates = candidates.filter {
                it.providerType == ExtractionProviderType.YT_DLP ||
                    it.youtubeVideoId.isNotBlank() ||
                    UnifiedTrackNormalizer.isYouTubeUrl(it.sourceUrl)
            }
            val hintList = buildList {
                if (explicitYtInStream.isNotBlank()) {
                    val vid = UnifiedTrackNormalizer.extractYouTubeVideoId(explicitYtInStream)
                    add(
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
                    )
                }
                addAll(ytCandidates)
            }

            val resolvedTargets = resolveTargetYouTubeCandidates(
                item = probeItem,
                ytCandidates = hintList,
                ytDlpEngine = ytDlpEngine,
                candidateStore = candidateStore
            )
            if (resolvedTargets.isEmpty()) {
                lastErrorKind = YtDlpErrorKind.PRIVATE_OR_UNAVAILABLE
                lastErrorCategory = DownloadErrorCategory.EXTRACTION_FAILURE
                lastErrorMsg = "Could not locate a public YouTube audio source for '$title'."
                return null
            }

            val outDir = destinationTempFile.parentFile ?: context.cacheDir
            val stem = destinationTempFile.nameWithoutExtension
            for ((idx, target) in resolvedTargets.withIndex()) {
                currentCoroutineContext().ensureActive()
                val (ytUrl, _) = target
                val attemptStem = if (idx == 0) stem else "${stem}_alt$idx"
                var keepOutputFile: File? = null
                TempAudioCacheManager.acquireActiveStageStem(attemptStem)
                try {
                    val outcome = executeYtDlpDownloadWith403Recovery(
                        ytUrl = ytUrl,
                        outputDir = outDir,
                        stem = attemptStem,
                        audioQualityId = audioQualityId,
                        preferredExt = preferredFormat,
                        expectedDurationSec = durationSeconds,
                        ytDlpEngine = ytDlpEngine,
                        candidateStore = candidateStore,
                        failedUrls = failedUrls,
                        urlTransferFn = urlTransferOverride ?: { u, h, f, p ->
                            FlacStreamBufferManager.downloadUrlWithHeaders(u, f, h, onProgress = p)
                        },
                        backoffDelayFn = backoffDelayOverride ?: { ms -> kotlinx.coroutines.delay(ms) },
                        onProgress = { dlBytes, totBytes, speed ->
                            val total = totBytes.takeIf { it > 0L } ?: estimatedTotalBytes
                            onProgress(dlBytes, total, speed)
                        }
                    )
                    val resultFile = outcome.file
                    val effectiveDuration = outcome.durationSeconds.takeIf { it > 0 } ?: durationSeconds
                    if (outcome.success &&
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
                        lastErrorKind = outcome.errorKind
                        lastErrorCategory = outcome.errorCategory
                        lastErrorMsg = outcome.errorMessage.ifBlank { outcome.errorKind.userMessage }
                        if (lastErrorCategory == DownloadErrorCategory.INSUFFICIENT_STORAGE) {
                            return null
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } finally {
                    TempAudioCacheManager.releaseActiveStageStem(attemptStem)
                    cleanupStemArtifacts(outDir, attemptStem, keepFile = keepOutputFile)
                }
            }
            return null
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
            errorCategory = lastErrorCategory,
            errorMessage = lastErrorMsg.ifBlank { DownloadErrorClassifier.formatUserError(lastErrorCategory) }
        )
    }

    internal suspend fun resolveTargetYouTubeCandidates(
        item: SearchResultItem,
        ytCandidates: List<ExtractionCandidate>,
        ytDlpEngine: YtDlpEngine,
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(3)
        val seen = LinkedHashSet<String>()

        fun addCandidate(url: String, vid: String) {
            val cleanUrl = url.trim()
            val cleanVid = vid.trim()
            if (cleanUrl.isBlank()) return
            val key = cleanVid.ifBlank { cleanUrl }
            if (seen.add(key)) {
                out.add(cleanUrl to cleanVid)
            }
        }

        for (cand in ytCandidates) {
            val vid = cand.youtubeVideoId.takeIf { it.isNotBlank() }
                ?: UnifiedTrackNormalizer.extractYouTubeVideoId(cand.sourceUrl)
            val url = cand.sourceUrl.takeIf { UnifiedTrackNormalizer.isYouTubeUrl(it) }
                ?: if (vid.isNotBlank()) "https://www.youtube.com/watch?v=$vid" else ""
            if (url.isNotBlank()) {
                addCandidate(url, vid)
            }
        }

        if (out.isEmpty()) {
            val itemVid = UnifiedTrackNormalizer.extractYouTubeVideoId(item.id)
                .ifBlank { UnifiedTrackNormalizer.extractYouTubeVideoId(item.streamUrl) }
            if (itemVid.isNotBlank()) {
                addCandidate("https://www.youtube.com/watch?v=$itemVid", itemVid)
            }
        }

        if (out.isNotEmpty()) {
            return out.take(3)
        }

        // Catalog track with no known YouTube URL yet -> query YouTube cleanly via yt-dlp
        val artistQuery = if (!MusicApiMatchScoring.isPlaceholderArtist(item.artist)) item.artist else ""
        val searchQuery = "$artistQuery ${item.title}".trim()
        if (searchQuery.isBlank()) return emptyList()

        val searchResp = try {
            ytDlpEngine.searchYouTube(searchQuery, limit = 6)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "yt-dlp fallback search error: ${t.message}")
            return emptyList()
        }
        if (!searchResp.ok || searchResp.tracks.isEmpty()) return emptyList()

        val rankedMatches = rankYouTubeMatchesForCatalogItem(item, searchResp.tracks)
        for (match in rankedMatches.take(2)) {
            val url = match.webpageUrl.ifBlank {
                if (match.videoId.isNotBlank()) "https://www.youtube.com/watch?v=${match.videoId}" else ""
            }
            if (url.isNotBlank()) {
                addCandidate(url, match.videoId)
                // Persist resolved YouTube candidate so future plays/downloads/prefetches reuse it with 0 fallback search
                candidateStore.registerResolvedYouTubeCandidate(
                    item = item,
                    videoId = match.videoId,
                    webpageUrl = url,
                    title = match.title.ifBlank { item.title },
                    artist = match.artist.ifBlank { item.artist },
                    durationSeconds = match.durationSeconds,
                    thumbnailUrl = match.thumbnailUrl
                )
            }
        }
        return out
    }

    internal suspend fun resolveTargetYouTubeUrlAndId(
        item: SearchResultItem,
        ytCandidate: ExtractionCandidate?,
        ytDlpEngine: YtDlpEngine,
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore
    ): Pair<String, String>? {
        val list = if (ytCandidate != null) listOf(ytCandidate) else emptyList()
        return resolveTargetYouTubeCandidates(item, list, ytDlpEngine, candidateStore).firstOrNull()
    }

    internal fun rankYouTubeMatchesForCatalogItem(
        item: SearchResultItem,
        ytTracks: List<YtDlpTrackInfo>
    ): List<YtDlpTrackInfo> {
        val targetMeta = UnifiedTrackNormalizer.normalizeItem(item)
        val wantsOriginal = targetMeta.editionQualifiers.isEmpty()
        val scored = ArrayList<Pair<Double, YtDlpTrackInfo>>(ytTracks.size)
        for (track in ytTracks) {
            if (track.isLive || track.isUpcoming) continue
            val rawChannel = track.artist.ifBlank { track.channel }
            val (ytTitle, ytArtist) = UnifiedTrackNormalizer.cleanYouTubeTitleAndArtist(
                track.title,
                rawChannel
            )
            val ytQualifiers = UnifiedTrackNormalizer.extractVersionQualifiers("$ytTitle ${track.title}")
            if (targetMeta.editionQualifiers != ytQualifiers) continue

            // Guard against derivative uploaders (karaoke/tribute/cover/8D/slowed/sped-up channels) when original is requested
            if (wantsOriginal && UnifiedTrackNormalizer.isDerivativeArtistOrChannel(rawChannel)) {
                continue
            }

            val ytCoreTitle = UnifiedTrackNormalizer.normalizeCoreTitle(ytTitle)
            val titleScore = MusicApiMatchScoring.calculateTrackTitleMatchScore(targetMeta.coreTitle, ytCoreTitle)
            if (titleScore < 0.72) continue

            val artistKnown = !MusicApiMatchScoring.isPlaceholderArtist(targetMeta.displayArtist)
            val artistScore = if (artistKnown) {
                MusicApiMatchScoring.matchArtistsWithSingerId(targetMeta.displayArtist, item.artistId, ytArtist, "")
            } else 0.75
            if (artistKnown && artistScore < 0.58) continue

            val durPenalty = if (item.durationSeconds > 15 && track.durationSeconds > 15) {
                val diff = abs(item.durationSeconds - track.durationSeconds)
                if (diff > 25) continue
                (diff / 40.0).coerceAtMost(0.35)
            } else 0.0

            // Prefer official studio uploads ("- Topic", "VEVO", official artist channels) over reuploads
            val officialBonus = if (rawChannel.endsWith("- Topic", ignoreCase = true) ||
                rawChannel.contains("VEVO", ignoreCase = true)
            ) 0.08 else 0.0

            val score = (titleScore * 0.55) + (artistScore * 0.45) + officialBonus - durPenalty
            scored.add(score to track)
        }
        scored.sortByDescending { it.first }
        return scored.map { it.second }
    }

    internal fun selectBestYouTubeMatchForCatalogItem(
        item: SearchResultItem,
        ytTracks: List<YtDlpTrackInfo>
    ): YtDlpTrackInfo? {
        return rankYouTubeMatchesForCatalogItem(item, ytTracks).firstOrNull()
    }

    internal fun validateAudioFileCompleteness(file: File, expectedDurationSec: Int): Boolean {
        return TempAudioCacheManager.validateCachedAudioFile(file, expectedDurationSec)
    }
}
