package com.anuj.obsidian.data.remote

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService.BROWSER_USER_AGENT
import com.anuj.obsidian.data.remote.MusicApiService.TAG
import com.anuj.obsidian.data.remote.MusicApiService.apiClient
import com.anuj.obsidian.data.remote.MusicApiService.calculateTrackTitleMatchScore
import com.anuj.obsidian.data.remote.MusicApiService.canResolveStreamsOnDemand
import com.anuj.obsidian.data.remote.MusicApiService.getEnabledExtensionIds
import com.anuj.obsidian.data.remote.MusicApiService.isSafeFullLengthUrl
import com.anuj.obsidian.data.remote.MusicApiService.matchArtistsWithSingerId
import com.anuj.obsidian.data.remote.MusicApiService.splitArtistsList
import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal object MusicApiStreamResolver {

    private const val RESOLVED_STREAM_TTL_MS = 180_000L
    private const val MAX_RESOLVED_STREAM_CACHE_ENTRIES = 48

    private data class CachedResolvedStream(
        val joinedUrls: String,
        val cachedAtMs: Long
    )

    private val resolvedStreamLock = Any()
    private val resolvedStreamCache = object : LinkedHashMap<String, CachedResolvedStream>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResolvedStream>?): Boolean {
            return size > MAX_RESOLVED_STREAM_CACHE_ENTRIES
        }
    }

    data class StreamProbeResult(
        val reachable: Boolean,
        val httpCode: Int = 0,
        val errorCategory: DownloadErrorCategory = DownloadErrorCategory.NONE,
        val contentType: String = ""
    )

    @Volatile
    internal var streamProbeOverrideForTesting: (suspend (String) -> StreamProbeResult)? = null

    private fun buildResolvedCacheKey(
        cleanTitle: String,
        cleanArtist: String,
        durationSeconds: Int,
        providerSource: String
    ): String {
        val durBucket = if (durationSeconds > 0) durationSeconds / 5 else 0
        return "${cleanTitle.lowercase()}::${cleanArtist.lowercase()}::$durBucket::${providerSource.lowercase()}"
    }

    private fun getCachedStream(cacheKey: String): String? {
        val entry = synchronized(resolvedStreamLock) {
            val cached = resolvedStreamCache[cacheKey] ?: return@synchronized null
            if (System.currentTimeMillis() - cached.cachedAtMs > RESOLVED_STREAM_TTL_MS) {
                resolvedStreamCache.remove(cacheKey)
                return@synchronized null
            }
            cached.joinedUrls
        } ?: return null

        val usableUrls = entry.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && UnifiedExtractionCoordinator.isUsablePlaybackStreamUrl(it) }
        if (usableUrls.isEmpty()) {
            synchronized(resolvedStreamLock) {
                resolvedStreamCache.remove(cacheKey)
            }
            return null
        }
        return usableUrls.joinToString(",")
    }

    private fun putCachedStream(cacheKey: String, joinedUrls: String) {
        if (joinedUrls.isBlank()) return
        synchronized(resolvedStreamLock) {
            resolvedStreamCache[cacheKey] = CachedResolvedStream(
                joinedUrls = joinedUrls,
                cachedAtMs = System.currentTimeMillis()
            )
        }
    }

    internal fun invalidateCachedStreamUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        synchronized(resolvedStreamLock) {
            val iterator = resolvedStreamCache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val remaining = entry.value.joinedUrls.split(",")
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
                if (remaining.isEmpty()) {
                    iterator.remove()
                } else if (remaining.size != entry.value.joinedUrls.split(",").count { it.isNotBlank() }) {
                    entry.setValue(entry.value.copy(joinedUrls = remaining.joinToString(",")))
                }
            }
        }
    }

    @VisibleForTesting
    internal fun clearCacheForTesting() {
        synchronized(resolvedStreamLock) {
            resolvedStreamCache.clear()
        }
    }

    suspend fun resolveFullLengthStreamUrl(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        artistId: String = "",
        trackId: String = "",
        isrc: String = "",
        providerSource: String = ""
    ): String = withContext(Dispatchers.IO) {
        val cleanTitle = MusicApiMatchScoring.cleanSearchTitleForMatch(title)
        val rawCleanArtist = MusicApiMatchScoring.cleanHtmlEntities(artist)
            .replace(MusicApiMatchScoring.PAREN_BRACKET_REGEX, " ")
            .replace(MusicApiMatchScoring.WHITESPACE_REGEX, " ")
            .trim()
        val artistKnown = !MusicApiMatchScoring.isPlaceholderArtist(rawCleanArtist)
        val cleanArtist = if (artistKnown) rawCleanArtist else ""
        val primaryArtist = if (artistKnown) splitArtistsList(cleanArtist).firstOrNull().orEmpty() else ""
        if (cleanTitle.isBlank()) {
            Log.i(TAG, "resolveFullLengthStreamUrl: blank title, streamUrl=EMPTY")
            return@withContext ""
        }

        val cacheKey = buildResolvedCacheKey(cleanTitle, cleanArtist, durationSeconds, providerSource)
        getCachedStream(cacheKey)?.let { cached ->
            Log.d(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': cache HIT")
            return@withContext cached
        }

        val enabledIds = getEnabledExtensionIds()
        if (enabledIds.isEmpty()) {
            Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': no providers enabled, streamUrl=EMPTY")
            return@withContext ""
        }

        val jioEnabled = "jiosaavn" in enabledIds
        val soundCloudEnabled = "soundcloud" in enabledIds
        val sourceLower = providerSource.lowercase()
        val isYTM = trackId.startsWith("ytm_") || sourceLower.contains("youtube") || sourceLower.contains("ytmusic")
        val isSoundCloud = sourceLower.contains("soundcloud") || sourceLower.contains("jamendo")

        if (isYTM && !jioEnabled && !soundCloudEnabled) {
            Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle' (YouTube Music): streamUrl=EMPTY (metadata-only)")
            return@withContext ""
        }

        // 1. SoundCloud / Jamendo Route
        if (isSoundCloud && soundCloudEnabled) {
            try {
                val query = if (artistKnown && primaryArtist.isNotBlank()) "$cleanTitle $primaryArtist" else cleanTitle
                val encClean = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
                val jamendoUrl = "https://api.jamendo.com/v3.0/tracks/?client_id=56d30c95&format=json&limit=8&search=$encClean&audioformat=mp32"
                val request = Request.Builder().url(jamendoUrl).build()
                apiClient.executeCancellable(request) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string()
                        if (body != null) {
                            val json = JSONObject(body)
                            val resultsArray = json.optJSONArray("results")
                            if (resultsArray != null && resultsArray.length() > 0) {
                                var bestStream = ""
                                var bestScore = -1.0
                                for (i in 0 until resultsArray.length()) {
                                    val item = resultsArray.optJSONObject(i) ?: continue
                                    val stream = item.optString("audio", "")
                                    if (stream.isBlank() || !isSafeFullLengthUrl(stream)) continue
                                    val itemDuration = item.optInt("duration", 0)
                                    val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", ""))
                                    val itemArtist = MusicApiMatchScoring.cleanHtmlEntities(item.optString("artist_name", ""))
                                    val itemAlbum = MusicApiMatchScoring.cleanHtmlEntities(item.optString("album_name", ""))
                                    if (!UnifiedTrackNormalizer.isRecordingCompatible(
                                            reqTitle = title,
                                            reqArtist = artist,
                                            reqAlbum = album,
                                            reqDurationSec = durationSeconds,
                                            reqIsrc = isrc,
                                            reqArtistId = artistId,
                                            candTitle = itemTitle,
                                            candArtist = itemArtist,
                                            candAlbum = itemAlbum,
                                            candDurationSec = itemDuration
                                        )
                                    ) {
                                        continue
                                    }

                                    val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                    if (titleSim < 0.72) continue

                                    val singerSim = if (artistKnown) matchArtistsWithSingerId(cleanArtist, artistId, itemArtist, "") else 0.75
                                    if (artistKnown && singerSim < 0.65) continue

                                    val score = (titleSim * 0.50) + (singerSim * 0.50)
                                    if (score > bestScore) {
                                        bestScore = score
                                        bestStream = stream
                                    }
                                }
                                if (bestStream.isNotBlank()) {
                                    putCachedStream(cacheKey, bestStream)
                                    Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': streamUrl=SET (SoundCloud/Jamendo score=$bestScore)")
                                    return@withContext bestStream
                                }
                            }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Jamendo route note: ${e.message}")
            }
        }

        // 2. JioSaavn Route
        if (jioEnabled) {
            val altDeferred = async {
                try {
                    val url = resolveMetadataStreamFromAlternativeProviders(cleanTitle, cleanArtist, album, durationSeconds, isrc)
                    if (url.isNotBlank() && isSafeFullLengthUrl(url)) url else ""
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.d(TAG, "Alternative provider resolution note: ${e.message}")
                    ""
                }
            }

            val jioDeferred = async {
                try {
                    val queryList = if (artistKnown) {
                        listOfNotNull(
                            "$cleanTitle $primaryArtist".trim(),
                            "$cleanTitle $cleanArtist".trim(),
                            "${title.trim()} $primaryArtist".trim()
                        ).distinct().take(2)
                    } else {
                        listOf(cleanTitle)
                    }
                    var resolvedUrl = ""
                    var bestOverallScore = -1.0
                    for (q in queryList) {
                        val encQuery = URLEncoder.encode(q, StandardCharsets.UTF_8.toString())
                        val searchEndpoints = listOf(
                            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&cc=in&p=1&n=20&q=$encQuery",
                            "https://www.jiosaavn.com/api.php?__call=search.getSongSearchResults&_format=json&_marker=0&cc=in&p=1&n=20&q=$encQuery",
                            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&cc=in&p=1&n=20&q=$encQuery"
                        )
                        var sawEndpoint0Results = false
                        for ((endpointIdx, jioUrl) in searchEndpoints.withIndex()) {
                            if (endpointIdx == 2 && sawEndpoint0Results) continue
                            try {
                                val request = Request.Builder()
                                    .url(jioUrl)
                                    .header("User-Agent", BROWSER_USER_AGENT)
                                    .build()
                                apiClient.executeCancellable(request) { response ->
                                    if (response.isSuccessful) {
                                        val rawBody = response.body?.string()
                                        if (rawBody != null && rawBody.contains("{")) {
                                            val startIdx = rawBody.indexOf('{')
                                            val endIdx = rawBody.lastIndexOf('}')
                                            if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                                                val root = JSONObject(rawBody.substring(startIdx, endIdx + 1))
                                                val results = root.optJSONArray("results")
                                                    ?: root.optJSONObject("data")?.optJSONArray("results")
                                                if (results != null && results.length() > 0) {
                                                    if (endpointIdx == 0) sawEndpoint0Results = true
                                                    var bestCandidateObj: JSONObject? = null
                                                    var highestScore = -1.0
                                                    for (i in 0 until results.length()) {
                                                        val item = results.optJSONObject(i) ?: continue
                                                        val moreInfo = item.optJSONObject("more_info")
                                                        val itemDuration = item.optString("duration", "0").toIntOrNull()
                                                            ?: moreInfo?.optString("duration", "0")?.toIntOrNull()
                                                            ?: item.optInt("duration", 0)
                                                        val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("song", item.optString("title", item.optString("name", ""))))
                                                        val itemAlbum = MusicApiMatchScoring.cleanHtmlEntities(
                                                            item.optString("album", moreInfo?.optString("album", "") ?: "")
                                                        )
                                                        val itemIsrc = item.optString("isrc", moreInfo?.optString("isrc", "") ?: "")
                                                        val candSingerId = item.optString("primary_artists_id", item.optString("singers_id", ""))
                                                        val musicField = MusicApiMatchScoring.cleanHtmlEntities(item.optString("music", moreInfo?.optString("music", "") ?: ""))
                                                        val artistMapNames = MusicApiProviderSearch.extractSaavnArtistMapNames(moreInfo)
                                                        val primaryArtistsField = MusicApiMatchScoring.cleanHtmlEntities(
                                                            item.optString("primary_artists", item.optString("singers", ""))
                                                                .ifBlank { artistMapNames.ifBlank { item.optString("subtitle", "") } }
                                                        )
                                                        val itemSubtitle = when {
                                                            primaryArtistsField.isNotBlank() && musicField.isNotBlank() -> "$primaryArtistsField, $musicField"
                                                            primaryArtistsField.isNotBlank() -> primaryArtistsField
                                                            else -> musicField
                                                        }
                                                        if (!UnifiedTrackNormalizer.isRecordingCompatible(
                                                                reqTitle = title,
                                                                reqArtist = artist,
                                                                reqAlbum = album,
                                                                reqDurationSec = durationSeconds,
                                                                reqIsrc = isrc,
                                                                reqArtistId = artistId,
                                                                candTitle = itemTitle,
                                                                candArtist = itemSubtitle,
                                                                candAlbum = itemAlbum,
                                                                candDurationSec = itemDuration,
                                                                candIsrc = itemIsrc,
                                                                candArtistId = candSingerId
                                                            )
                                                        ) {
                                                            continue
                                                        }

                                                        val durDiff = if (durationSeconds > 15 && itemDuration > 15) kotlin.math.abs(durationSeconds - itemDuration) else -1
                                                        val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                                        if (titleSim < 0.68) continue

                                                        val singerSim = if (artistKnown) {
                                                            matchArtistsWithSingerId(cleanArtist, artistId, itemSubtitle, candSingerId)
                                                        } else {
                                                            0.70
                                                        }
                                                        if (artistKnown && singerSim < 0.60) continue

                                                        val isrcBonus = if (UnifiedTrackNormalizer.isAuthenticIsrc(isrc) &&
                                                            isrc.equals(itemIsrc, ignoreCase = true)
                                                        ) 0.12 else 0.0
                                                        val durSim = if (durDiff >= 0) {
                                                            (1.0 - (durDiff.toDouble() / 40.0)).coerceIn(0.0, 1.0)
                                                        } else 0.6
                                                        val totalCandidateScore = (titleSim * 0.48) + (singerSim * 0.44) + (durSim * 0.08) + isrcBonus
                                                        if (totalCandidateScore > highestScore) {
                                                            highestScore = totalCandidateScore
                                                            bestCandidateObj = item
                                                        }
                                                    }
                                                    val minThreshold = if (artistKnown) 0.64 else 0.72
                                                    if (bestCandidateObj != null && highestScore >= minThreshold && highestScore > bestOverallScore) {
                                                        val bestMoreInfo = bestCandidateObj.optJSONObject("more_info")
                                                        val has320 = bestMoreInfo?.optString("320kbps", "true")?.equals("false", ignoreCase = true) != true &&
                                                            bestCandidateObj.optString("320kbps", "true").equals("false", ignoreCase = true) != true
                                                        val encMediaUrl = bestCandidateObj.optString("encrypted_media_url", "")
                                                            .ifBlank { bestMoreInfo?.optString("encrypted_media_url", "") ?: "" }
                                                        if (encMediaUrl.isNotBlank()) {
                                                            val decryptedFullUrl = com.anuj.obsidian.data.remote.providers.JioSaavnProvider.decryptSaavnUrl(encMediaUrl, prefer320 = has320)
                                                            if (decryptedFullUrl.isNotBlank() && decryptedFullUrl.startsWith("http") && isSafeFullLengthUrl(decryptedFullUrl)) {
                                                                resolvedUrl = decryptedFullUrl
                                                                bestOverallScore = highestScore
                                                            }
                                                        }
                                                        if (resolvedUrl.isBlank() || bestOverallScore < highestScore) {
                                                            val mediaPreviewUrl = bestCandidateObj.optString("media_preview_url", "")
                                                                .ifBlank { bestMoreInfo?.optString("media_preview_url", bestMoreInfo.optString("vlink", "")) ?: "" }
                                                            if (mediaPreviewUrl.isNotBlank()) {
                                                                val fullUrl = com.anuj.obsidian.data.remote.providers.JioSaavnProvider.transformToFullLengthSaavnUrl(mediaPreviewUrl, prefer320 = has320)
                                                                if (fullUrl.isNotBlank() && isSafeFullLengthUrl(fullUrl)) {
                                                                    resolvedUrl = fullUrl
                                                                    bestOverallScore = highestScore
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        ProviderNetworkDiagnostics.logProviderHttpStatus(
                                            provider = "JioSaavn-Official",
                                            operation = "resolveFullLengthStreamUrl",
                                            url = jioUrl,
                                            statusCode = response.code
                                        )
                                    }
                                }
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                ProviderNetworkDiagnostics.logProviderFailure(
                                    provider = "JioSaavn-Official",
                                    operation = "resolveFullLengthStreamUrl(q=$q)",
                                    url = jioUrl,
                                    throwable = e
                                )
                            }
                            if (bestOverallScore >= 0.80) break
                        }
                        if (bestOverallScore >= 0.80) break
                    }
                    resolvedUrl
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.d(TAG, "Jio resolution note: ${e.message}")
                    ""
                }
            }

            val spotiflacUrl = altDeferred.await()
            val jioUrl = jioDeferred.await()
            val combinedCandidates = LinkedHashSet<String>()
            if (spotiflacUrl.isNotBlank() && isSafeFullLengthUrl(spotiflacUrl)) {
                combinedCandidates.add(spotiflacUrl)
            }
            if (jioUrl.isNotBlank() && isSafeFullLengthUrl(jioUrl)) {
                combinedCandidates.add(jioUrl)
            }
            if (combinedCandidates.isNotEmpty()) {
                val joined = combinedCandidates.joinToString(",")
                putCachedStream(cacheKey, joined)
                Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': streamUrl=SET (JioSaavn verified)")
                return@withContext joined
            }
        }

        // 3. Fallback to Jamendo if SoundCloud/Jamendo provider is enabled
        if (soundCloudEnabled) {
            val query = if (artistKnown && primaryArtist.isNotBlank()) "$cleanTitle $primaryArtist" else cleanTitle
            val encClean = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val jamendoUrl = "https://api.jamendo.com/v3.0/tracks/?client_id=56d30c95&format=json&limit=8&search=$encClean&audioformat=mp32"
            try {
                val request = Request.Builder().url(jamendoUrl).build()
                apiClient.executeCancellable(request) { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string()
                        if (body != null) {
                            val json = JSONObject(body)
                            val resultsArray = json.optJSONArray("results")
                            if (resultsArray != null && resultsArray.length() > 0) {
                                var bestStream = ""
                                var bestScore = -1.0
                                for (i in 0 until resultsArray.length()) {
                                    val item = resultsArray.optJSONObject(i) ?: continue
                                    val stream = item.optString("audio", "")
                                    if (stream.isBlank() || !isSafeFullLengthUrl(stream)) continue
                                    val itemDuration = item.optInt("duration", 0)
                                    val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", ""))
                                    val itemArtist = MusicApiMatchScoring.cleanHtmlEntities(item.optString("artist_name", ""))
                                    val itemAlbum = MusicApiMatchScoring.cleanHtmlEntities(item.optString("album_name", ""))
                                    if (!UnifiedTrackNormalizer.isRecordingCompatible(
                                            reqTitle = title,
                                            reqArtist = artist,
                                            reqAlbum = album,
                                            reqDurationSec = durationSeconds,
                                            reqIsrc = isrc,
                                            reqArtistId = artistId,
                                            candTitle = itemTitle,
                                            candArtist = itemArtist,
                                            candAlbum = itemAlbum,
                                            candDurationSec = itemDuration
                                        )
                                    ) {
                                        continue
                                    }

                                    val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                    if (titleSim < 0.72) continue

                                    val singerSim = if (artistKnown) matchArtistsWithSingerId(cleanArtist, artistId, itemArtist, "") else 0.70
                                    if (artistKnown && singerSim < 0.65) continue

                                    val score = (titleSim * 0.50) + (singerSim * 0.50)
                                    if (score > bestScore) {
                                        bestScore = score
                                        bestStream = stream
                                    }
                                }
                                if (bestStream.isNotBlank()) {
                                    putCachedStream(cacheKey, bestStream)
                                    Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': streamUrl=SET (Jamendo verified)")
                                    return@withContext bestStream
                                }
                            }
                        }
                    } else {
                        ProviderNetworkDiagnostics.logProviderHttpStatus(
                            provider = "Jamendo-SoundCloud",
                            operation = "resolveFullLengthStreamUrl",
                            url = jamendoUrl,
                            statusCode = response.code
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderNetworkDiagnostics.logProviderFailure(
                    provider = "Jamendo-SoundCloud",
                    operation = "resolveFullLengthStreamUrl",
                    url = jamendoUrl,
                    throwable = e
                )
            }
        }

        Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': streamUrl=EMPTY (enabledProviders=$enabledIds)")
        ""
    }

    suspend fun selectFirstWorkingStreamUrl(
        item: SearchResultItem,
        shouldContinue: () -> Boolean = { true }
    ): String = withContext(Dispatchers.IO) {
        val enabledIds = getEnabledExtensionIds()
        val hasPlayableProvider = canResolveStreamsOnDemand(enabledIds)
        if (item.isMetadataOnly && item.streamUrl.isBlank() && !hasPlayableProvider) {
            Log.i(TAG, "selectFirstWorkingStreamUrl for '${item.title}': item is metadata-only (enabled=$enabledIds), streamUrl=EMPTY")
            return@withContext ""
        }
        val candidates = LinkedHashSet<String>()
        item.streamUrl.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && isSafeFullLengthUrl(it) }
            .forEach { url ->
                com.anuj.obsidian.data.remote.providers.JioSaavnProvider.getFallbackCandidateUrls(url)
                    .filter { it.isNotBlank() && isSafeFullLengthUrl(it) }
                    .forEach { candidates.add(it) }
            }

        if (candidates.isEmpty()) {
            if (!shouldContinue()) return@withContext ""
            val resolved = resolveFullLengthStreamUrl(
                title = item.title,
                artist = item.artist,
                album = item.album,
                durationSeconds = item.durationSeconds,
                artistId = item.artistId,
                trackId = item.id,
                isrc = item.isrc,
                providerSource = item.provider
            )
            resolved.split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() && isSafeFullLengthUrl(it) }
                .forEach { url ->
                    com.anuj.obsidian.data.remote.providers.JioSaavnProvider.getFallbackCandidateUrls(url)
                        .filter { it.isNotBlank() && isSafeFullLengthUrl(it) }
                        .forEach { candidates.add(it) }
                }
        }

        // Lossless-first preference (unless the user explicitly chose 320k):
        // stable-partition true-lossless extensions ahead of lossy candidates
        // so earliest-listed-reachable selection picks FLAC/WAV when it works.
        val orderedCandidates: Collection<String> = run {
            val savedQuality = runCatching {
                if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
                    com.anuj.obsidian.ObsidianApplication.instance
                        .getSharedPreferences("obsidian_audio_prefs", android.content.Context.MODE_PRIVATE)
                        .getString("audioQualityId", null)
                } else {
                    null
                }
            }.getOrNull()
            if (savedQuality == "high_320") {
                candidates
            } else {
                val (lossless, rest) = candidates.partition { url ->
                    val path = url.substringBefore('?').lowercase()
                    path.endsWith(".flac") || path.endsWith(".wav") ||
                        path.endsWith(".alac") || path.endsWith(".dsf") || path.endsWith(".dff")
                }
                if (lossless.isEmpty() || rest.isEmpty()) candidates else lossless + rest
            }
        }

        // A skip/supersede must abort before spending probes on a track
        // nobody wants anymore.
        if (!shouldContinue()) return@withContext ""
        // Probe candidates concurrently, collect in preference order: serial
        // probing let one dead preferred URL burn ~12s before the working
        // candidate was tried, while awaitAll let the slowest tail probe
        // (up to the 7s bound) blow the caller's phase budget and discard
        // reachable siblings. Awaiting in order returns as soon as the
        // earliest-listed reachable candidate is known (same winner), and
        // cancelling the deferreds drops the still-running tail probes.
        val chosenUrl = coroutineScope {
            val deferreds = orderedCandidates.map { url ->
                async(Dispatchers.IO) {
                    url to withTimeoutOrNull(7_000L) { probeStreamUrlReachable(url) }
                }
            }
            var chosen: String? = null
            for (deferred in deferreds) {
                val (url, probe) = deferred.await()
                if (probe?.reachable == true) {
                    Log.i(TAG, "selectFirstWorkingStreamUrl for '${item.title}': streamUrl=SET (verified ${probe.httpCode})")
                    chosen = url
                    break
                } else if (probe != null && (probe.httpCode in setOf(401, 403, 404, 410, 415) ||
                    probe.errorCategory == DownloadErrorCategory.INVALID_MEDIA_URL ||
                    probe.errorCategory == DownloadErrorCategory.UNSUPPORTED_FORMAT)
                ) {
                    UnifiedTrackCandidateStore.invalidateStreamUrl(url)
                    invalidateCachedStreamUrl(url)
                }
            }
            if (chosen != null) deferreds.forEach { it.cancel() }
            chosen
        }
        if (!shouldContinue()) return@withContext ""
        if (chosenUrl != null) return@withContext chosenUrl

        Log.i(TAG, "selectFirstWorkingStreamUrl for '${item.title}': streamUrl=EMPTY (no verified candidate)")
        ""
    }

    internal suspend fun probeStreamUrlReachable(url: String): StreamProbeResult {
        streamProbeOverrideForTesting?.let { override ->
            return override(url)
        }
        if (url.isBlank() || !url.startsWith("http")) {
            return StreamProbeResult(reachable = false, errorCategory = DownloadErrorCategory.INVALID_MEDIA_URL)
        }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1023")
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.executeCancellable(req) { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful && code != 206) {
                    val cat = DownloadErrorClassifier.classifyHttpStatus(code)
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = ProviderNetworkDiagnostics.identifyProviderFromUrl(url),
                        operation = "probeStreamUrlReachable",
                        url = url,
                        statusCode = code
                    )
                    return@executeCancellable StreamProbeResult(
                        reachable = false,
                        httpCode = code,
                        errorCategory = cat,
                        contentType = contentType
                    )
                }
                if (FlacStreamBufferManager.isDisallowedNonAudioContentType(contentType)) {
                    Log.w(
                        TAG,
                        "probeStreamUrlReachable rejected non-audio contentType='$contentType' http=$code url=${DownloadErrorClassifier.redactUrlForLog(url)}"
                    )
                    return@executeCancellable StreamProbeResult(
                        reachable = false,
                        httpCode = code,
                        errorCategory = DownloadErrorCategory.INVALID_MEDIA_URL,
                        contentType = contentType
                    )
                }
                val peek = runCatching {
                    val source = resp.body?.source() ?: return@runCatching ByteArray(0)
                    source.request(16)
                    val peekBuf = source.buffer.clone()
                    val len = minOf(peekBuf.size, 16L).toInt()
                    val bytes = ByteArray(len)
                    if (len > 0) peekBuf.readFully(bytes)
                    bytes
                }.getOrDefault(ByteArray(0))
                if (peek.isNotEmpty()) {
                    val startStr = String(peek, Charsets.ISO_8859_1).trimStart()
                    if (startStr.startsWith("<") || startStr.startsWith("{") || startStr.startsWith("[")) {
                        Log.w(
                            TAG,
                            "probeStreamUrlReachable rejected HTML/JSON payload magic bytes http=$code contentType='$contentType' url=${DownloadErrorClassifier.redactUrlForLog(url)}"
                        )
                        return@executeCancellable StreamProbeResult(
                            reachable = false,
                            httpCode = code,
                            errorCategory = DownloadErrorCategory.INVALID_MEDIA_URL,
                            contentType = contentType
                        )
                    }
                }
                StreamProbeResult(
                    reachable = true,
                    httpCode = code,
                    errorCategory = DownloadErrorCategory.NONE,
                    contentType = contentType
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = ProviderNetworkDiagnostics.identifyProviderFromUrl(url),
                operation = "probeStreamUrlReachable",
                url = url,
                throwable = e
            )
            StreamProbeResult(
                reachable = false,
                errorCategory = DownloadErrorClassifier.classifyThrowable(e)
            )
        }
    }

    internal suspend fun isStreamUrlReachable(url: String): Boolean {
        return probeStreamUrlReachable(url).reachable
    }

    suspend fun resolveMetadataStreamFromAlternativeProviders(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        isrc: String = ""
    ): String {
        val enabledIds = getEnabledExtensionIds()
        if ("jiosaavn" !in enabledIds) return ""

        val cleanTitle = MusicApiMatchScoring.cleanSearchTitleForMatch(title)
        val rawCleanArtist = MusicApiMatchScoring.cleanHtmlEntities(artist)
            .replace(MusicApiMatchScoring.PAREN_BRACKET_REGEX, " ")
            .replace(MusicApiMatchScoring.WHITESPACE_REGEX, " ")
            .trim()
        val artistKnown = !MusicApiMatchScoring.isPlaceholderArtist(rawCleanArtist)
        val primaryArtist = if (artistKnown) splitArtistsList(rawCleanArtist).firstOrNull().orEmpty() else ""
        if (cleanTitle.isBlank()) return ""

        val query = if (artistKnown && primaryArtist.isNotBlank()) "$cleanTitle $primaryArtist" else cleanTitle

        try {
            val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val mirrorEndpoints = listOf(
                "https://saavn.dev/api/search/songs?query=$enc",
                "https://jiosaavn-api-privatecvc2.vercel.app/search/songs?query=$enc",
                "https://jiosaavn-api-private-us.vercel.app/search/songs?query=$enc"
            )
            var bestUrl = ""
            var bestScore = -1.0
            for (mUrl in mirrorEndpoints) {
                try {
                    val req = Request.Builder()
                        .url(mUrl)
                        .header("User-Agent", BROWSER_USER_AGENT)
                        .build()
                    apiClient.executeCancellable(req) { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string() ?: ""
                            if (body.contains("downloadUrl") || body.contains("results")) {
                                val json = JSONObject(body)
                                val dataObj = json.optJSONObject("data")
                                val resultsArr = dataObj?.optJSONArray("results") ?: json.optJSONArray("results")
                                if (resultsArr != null && resultsArr.length() > 0) {
                                    for (i in 0 until resultsArr.length()) {
                                        val item = resultsArr.optJSONObject(i) ?: continue
                                        val candDuration = item.optInt("duration", 0)
                                        val candTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", item.optString("title", "")))
                                        val primaryArtistsArr = item.optJSONObject("artists")?.optJSONArray("primary")
                                        val candArtistList = if (primaryArtistsArr != null && primaryArtistsArr.length() > 0) {
                                            (0 until primaryArtistsArr.length())
                                                .mapNotNull { idx -> primaryArtistsArr.optJSONObject(idx)?.optString("name", "")?.takeIf { it.isNotBlank() } }
                                                .joinToString(", ")
                                        } else {
                                            MusicApiMatchScoring.cleanHtmlEntities(item.optString("primaryArtists", item.optString("singers", "")))
                                        }
                                        val candAlbum = MusicApiMatchScoring.cleanHtmlEntities(
                                            item.optJSONObject("album")?.optString("name", "") ?: item.optString("album", "")
                                        )
                                        val candIsrc = item.optString("isrc", "")
                                        if (!UnifiedTrackNormalizer.isRecordingCompatible(
                                                reqTitle = title,
                                                reqArtist = artist,
                                                reqAlbum = album,
                                                reqDurationSec = durationSeconds,
                                                reqIsrc = isrc,
                                                candTitle = candTitle,
                                                candArtist = candArtistList,
                                                candAlbum = candAlbum,
                                                candDurationSec = candDuration,
                                                candIsrc = candIsrc
                                            )
                                        ) {
                                            continue
                                        }

                                        val tSim = calculateTrackTitleMatchScore(cleanTitle, candTitle)
                                        if (tSim < 0.68) continue

                                        val aSim = if (artistKnown) {
                                            matchArtistsWithSingerId(rawCleanArtist, "", candArtistList, "")
                                        } else {
                                            0.70
                                        }
                                        if (artistKnown && aSim < 0.60) continue

                                        val score = (tSim * 0.52) + (aSim * 0.48)
                                        if (score > bestScore && score >= 0.64) {
                                            val dlArr = item.optJSONArray("downloadUrl")
                                            if (dlArr != null && dlArr.length() > 0) {
                                                val lastDl = dlArr.optJSONObject(dlArr.length() - 1) ?: continue
                                                val streamLink = lastDl.optString("url", lastDl.optString("link", ""))
                                                if (streamLink.startsWith("http") && isSafeFullLengthUrl(streamLink)) {
                                                    bestScore = score
                                                    bestUrl = streamLink
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            ProviderNetworkDiagnostics.logProviderHttpStatus(
                                provider = "JioSaavn-Mirror",
                                operation = "resolveMetadataStreamFromAlternativeProviders",
                                url = mUrl,
                                statusCode = resp.code
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    ProviderNetworkDiagnostics.logProviderFailure(
                        provider = "JioSaavn-Mirror",
                        operation = "resolveMetadataStreamFromAlternativeProviders",
                        url = mUrl,
                        throwable = e
                    )
                }
                if (bestScore >= 0.80) break
            }
            if (bestUrl.isNotBlank()) return bestUrl
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Saavn mirror fallback note: ${e.message}")
        }

        return ""
    }
}
