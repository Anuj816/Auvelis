package com.anuj.obsidian.data.remote

import android.util.Log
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal object MusicApiStreamResolver {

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
                                    if (durationSeconds > 30 && itemDuration > 30 && kotlin.math.abs(durationSeconds - itemDuration) > 40) continue

                                    val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", ""))
                                    val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                    if (titleSim < 0.72) continue

                                    val itemArtist = MusicApiMatchScoring.cleanHtmlEntities(item.optString("artist_name", ""))
                                    val singerSim = if (artistKnown) matchArtistsWithSingerId(cleanArtist, artistId, itemArtist, "") else 0.75
                                    if (artistKnown && singerSim < 0.65) continue

                                    val score = (titleSim * 0.50) + (singerSim * 0.50)
                                    if (score > bestScore) {
                                        bestScore = score
                                        bestStream = stream
                                    }
                                }
                                if (bestStream.isNotBlank()) {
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
                        ).distinct()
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
                        for (jioUrl in searchEndpoints) {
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
                                                    var bestCandidateObj: JSONObject? = null
                                                    var highestScore = -1.0
                                                    for (i in 0 until results.length()) {
                                                        val item = results.optJSONObject(i) ?: continue
                                                        val moreInfo = item.optJSONObject("more_info")
                                                        val itemDuration = item.optString("duration", "0").toIntOrNull()
                                                            ?: moreInfo?.optString("duration", "0")?.toIntOrNull()
                                                            ?: item.optInt("duration", 0)
                                                        val durDiff = if (durationSeconds > 30 && itemDuration > 30) kotlin.math.abs(durationSeconds - itemDuration) else -1
                                                        if (durDiff > 45 && durationSeconds > 30 && itemDuration > 30) continue

                                                        val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("song", item.optString("title", item.optString("name", ""))))
                                                        val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                                        if (titleSim < 0.60) continue

                                                        val singerSim = if (artistKnown) {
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
                                                            val candSingerId = item.optString("primary_artists_id", item.optString("singers_id", ""))
                                                            matchArtistsWithSingerId(cleanArtist, artistId, itemSubtitle, candSingerId)
                                                        } else {
                                                            0.70
                                                        }
                                                        if (artistKnown && singerSim < 0.58) continue

                                                        val durSim = if (durDiff >= 0) {
                                                            (1.0 - (durDiff.toDouble() / 60.0)).coerceIn(0.0, 1.0)
                                                        } else 0.6
                                                        val totalCandidateScore = (titleSim * 0.48) + (singerSim * 0.44) + (durSim * 0.08)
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
                            if (bestOverallScore >= 0.88) break
                        }
                        if (bestOverallScore >= 0.88) break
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
                Log.i(TAG, "resolveFullLengthStreamUrl for '$cleanTitle': streamUrl=SET (JioSaavn verified)")
                return@withContext combinedCandidates.joinToString(",")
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
                                    if (durationSeconds > 30 && itemDuration > 30 && kotlin.math.abs(durationSeconds - itemDuration) > 40) continue

                                    val itemTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", ""))
                                    val titleSim = calculateTrackTitleMatchScore(cleanTitle, itemTitle)
                                    if (titleSim < 0.72) continue

                                    val itemArtist = MusicApiMatchScoring.cleanHtmlEntities(item.optString("artist_name", ""))
                                    val singerSim = if (artistKnown) matchArtistsWithSingerId(cleanArtist, artistId, itemArtist, "") else 0.70
                                    if (artistKnown && singerSim < 0.65) continue

                                    val score = (titleSim * 0.50) + (singerSim * 0.50)
                                    if (score > bestScore) {
                                        bestScore = score
                                        bestStream = stream
                                    }
                                }
                                if (bestStream.isNotBlank()) {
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

    suspend fun selectFirstWorkingStreamUrl(item: SearchResultItem): String = withContext(Dispatchers.IO) {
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

        for (url in candidates) {
            if (isStreamUrlReachable(url)) {
                Log.i(TAG, "selectFirstWorkingStreamUrl for '${item.title}': streamUrl=SET")
                return@withContext url
            }
        }

        val fallback = candidates.firstOrNull().orEmpty()
        Log.i(TAG, "selectFirstWorkingStreamUrl for '${item.title}': streamUrl=${if (fallback.isBlank()) "EMPTY" else "SET (unverified candidate)"}")
        fallback
    }

    private suspend fun isStreamUrlReachable(url: String): Boolean {
        if (url.isBlank() || !url.startsWith("http")) return false
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1023")
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.executeCancellable(req) { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = ProviderNetworkDiagnostics.identifyProviderFromUrl(url),
                        operation = "isStreamUrlReachable",
                        url = url,
                        statusCode = resp.code
                    )
                }
                resp.isSuccessful || resp.code == 206
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = ProviderNetworkDiagnostics.identifyProviderFromUrl(url),
                operation = "isStreamUrlReachable",
                url = url,
                throwable = e
            )
            false
        }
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
                                        if (durationSeconds > 30 && candDuration > 30 && kotlin.math.abs(durationSeconds - candDuration) > 45) continue

                                        val candTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", item.optString("title", "")))
                                        val tSim = calculateTrackTitleMatchScore(cleanTitle, candTitle)
                                        if (tSim < 0.60) continue

                                        val aSim = if (artistKnown) {
                                            val primaryArtistsArr = item.optJSONObject("artists")?.optJSONArray("primary")
                                            val candArtistList = if (primaryArtistsArr != null && primaryArtistsArr.length() > 0) {
                                                (0 until primaryArtistsArr.length())
                                                    .mapNotNull { idx -> primaryArtistsArr.optJSONObject(idx)?.optString("name", "")?.takeIf { it.isNotBlank() } }
                                                    .joinToString(", ")
                                            } else {
                                                MusicApiMatchScoring.cleanHtmlEntities(item.optString("primaryArtists", item.optString("singers", "")))
                                            }
                                            matchArtistsWithSingerId(rawCleanArtist, "", candArtistList, "")
                                        } else {
                                            0.70
                                        }
                                        if (artistKnown && aSim < 0.58) continue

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
                if (bestScore >= 0.88) break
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
