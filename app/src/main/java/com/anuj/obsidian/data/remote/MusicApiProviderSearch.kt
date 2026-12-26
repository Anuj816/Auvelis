package com.anuj.obsidian.data.remote

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService.BROWSER_USER_AGENT
import com.anuj.obsidian.data.remote.MusicApiService.apiClient
import com.anuj.obsidian.data.remote.MusicApiService.generateSingerFingerprint
import com.anuj.obsidian.data.remote.MusicApiService.isSafeFullLengthUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

internal object MusicApiProviderSearch {

    fun rankSearchResultsByPopularity(
        query: String,
        items: List<SearchResultItem>
    ): List<SearchResultItem> {
        if (items.size <= 1) return items
        val cleanQuery = query.trim().lowercase()
        val queryTokens = cleanQuery
            .replace(MusicApiMatchScoring.NON_ALNUM_SPACE_REGEX, " ")
            .split(MusicApiMatchScoring.WHITESPACE_REGEX)
            .filter { it.length >= 2 }

        val wantsDerivative = cleanQuery.contains("remix") ||
            cleanQuery.contains("slowed") ||
            cleanQuery.contains("reverb") ||
            cleanQuery.contains("lofi") ||
            cleanQuery.contains("lo-fi") ||
            cleanQuery.contains("karaoke") ||
            cleanQuery.contains("instrumental") ||
            cleanQuery.contains("cover") ||
            cleanQuery.contains("unplugged") ||
            cleanQuery.contains("live")

        val scores = LongArray(items.size)
        for (originalIndex in items.indices) {
            val item = items[originalIndex]
            val titleLower = item.title.lowercase().trim()
            val artistLower = item.artist.lowercase().trim()
            val combinedLower = "$titleLower $artistLower"

            val rawPop = item.popularityScore.coerceAtLeast(0L)
            val normalizedPopularity = when {
                rawPop >= 50_000_000L -> 950_000L + (rawPop / 1_000_000L).coerceAtMost(500_000L)
                rawPop >= 10_000_000L -> 800_000L + (rawPop / 200_000L)
                rawPop >= 1_000_000L -> 600_000L + (rawPop / 25_000L)
                rawPop > 0L -> (rawPop * 600_000L) / 1_000_000L
                else -> ((items.size - originalIndex).coerceAtLeast(1) * 12_000L)
            }

            var relevanceBonus = 0L
            if (cleanQuery.isNotBlank()) {
                when {
                    titleLower == cleanQuery || "$artistLower - $titleLower" == cleanQuery || "$titleLower - $artistLower" == cleanQuery -> {
                        relevanceBonus += 650_000L
                    }
                    titleLower.startsWith(cleanQuery) || artistLower == cleanQuery -> {
                        relevanceBonus += 450_000L
                    }
                    titleLower.contains(cleanQuery) || artistLower.startsWith(cleanQuery) -> {
                        relevanceBonus += 300_000L
                    }
                    combinedLower.contains(cleanQuery) -> {
                        relevanceBonus += 180_000L
                    }
                }
                if (queryTokens.isNotEmpty()) {
                    var matchedTokens = 0
                    for (tIdx in queryTokens.indices) {
                        if (combinedLower.contains(queryTokens[tIdx])) matchedTokens++
                    }
                    val tokenRatio = matchedTokens.toDouble() / queryTokens.size.toDouble()
                    relevanceBonus += (tokenRatio * 220_000.0).toLong()
                }
            }

            val playableBonus = if (item.hasPlayableStream()) 120_000L else 0L

            var derivativePenalty = 0L
            if (!wantsDerivative) {
                if (combinedLower.contains("karaoke") ||
                    combinedLower.contains("tribute") ||
                    combinedLower.contains("originally performed by") ||
                    combinedLower.contains("made famous by") ||
                    combinedLower.contains("8d audio") ||
                    combinedLower.contains("ringtone")
                ) {
                    derivativePenalty += 1_200_000L
                } else if (titleLower.contains("slowed") ||
                    titleLower.contains("reverb") ||
                    titleLower.contains("nightcore") ||
                    titleLower.contains("cover") ||
                    titleLower.contains("instrumental")
                ) {
                    derivativePenalty += 450_000L
                }
            }

            val positionTieBreaker = (items.size - originalIndex).coerceAtLeast(0).toLong()
            scores[originalIndex] = normalizedPopularity + relevanceBonus + playableBonus - derivativePenalty + positionTieBreaker
        }

        val order = Array(items.size) { it }
        order.sortWith { a, b -> scores[b].compareTo(scores[a]) }
        return List(order.size) { pos -> items[order[pos]] }
    }

    fun sanitizeSearchResults(
        items: List<SearchResultItem>,
        allowMetadataOnly: Boolean
    ): List<SearchResultItem> {
        val sanitizedResults = mutableListOf<SearchResultItem>()
        for (item in items) {
            val titleLower = item.title.lowercase()
            val isExplicitSnippet = titleLower.contains("30 sec") || titleLower.contains("30sec") ||
                titleLower.contains("preview only") || titleLower.contains("sample snippet") ||
                titleLower.contains("ringtone")
            if (isExplicitSnippet && item.durationSeconds in 1..45) {
                continue
            }
            val validUrls = item.streamUrl
                .split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() && isSafeFullLengthUrl(it) }
                .distinct()
            val cleanedDuration = item.durationSeconds.coerceAtLeast(0)
            if (validUrls.isNotEmpty()) {
                sanitizedResults.add(
                    item.copy(
                        durationSeconds = cleanedDuration,
                        streamUrl = validUrls.joinToString(","),
                        isMetadataOnly = false
                    )
                )
            } else {
                sanitizedResults.add(
                    item.copy(
                        durationSeconds = cleanedDuration,
                        streamUrl = "",
                        isMetadataOnly = allowMetadataOnly
                    )
                )
            }
        }
        return sanitizedResults
    }

    suspend fun fetchDeezerTracks(enc: String, providerLabel: String = "Deezer"): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        val deezerUrl = "https://api.deezer.com/search?q=$enc&order=RANKING&limit=40"
        try {
            val request = Request.Builder().url(deezerUrl).build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    if (body.isNotBlank() && body.contains("\"data\"")) {
                        val root = JSONObject(body)
                        val dataArray = root.optJSONArray("data") ?: JSONArray()
                        for (i in 0 until dataArray.length()) {
                            val item = dataArray.optJSONObject(i) ?: continue
                            val id = item.optLong("id").toString()
                            val title = item.optString("title", "Unknown Title")
                            val duration = item.optInt("duration", 210)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val deezerRank = item.optLong("rank", 0L)
                                .coerceAtLeast(((dataArray.length() - i).coerceAtLeast(1)) * 18_000L)

                            val artistObj = item.optJSONObject("artist")
                            val artistName = artistObj?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val artistIdRaw = artistObj?.optLong("id", 0L) ?: 0L
                            val canonicalSingerId = if (artistIdRaw > 0) "deezer_art_$artistIdRaw" else generateSingerFingerprint(artistName)

                            val albumObj = item.optJSONObject("album")
                            val albumTitle = albumObj?.optString("title", "Single") ?: "Single"
                            val coverXl = albumObj?.optString("cover_xl", "") ?: ""
                            val coverBig = albumObj?.optString("cover_big", "") ?: ""
                            val coverMed = albumObj?.optString("cover_medium", "") ?: ""
                            val coverUrl = coverXl.ifBlank { coverBig.ifBlank { coverMed } }

                            val finalDuration = duration.coerceAtLeast(0)

                            list.add(
                                SearchResultItem(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = artistName,
                                    album = albumTitle,
                                    durationSeconds = finalDuration,
                                    coverUrl = coverUrl,
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = providerLabel,
                                    isrc = isrc.trim(),
                                    releaseYear = "2024",
                                    isExplicit = explicit,
                                    streamUrl = "",
                                    artistId = canonicalSingerId,
                                    artistIds = listOf(canonicalSingerId),
                                    singerMatchScore = 1.0f,
                                    isMetadataOnly = false,
                                    popularityScore = deezerRank
                                )
                            )
                        }
                    }
                } else {
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = "Deezer",
                        operation = "fetchDeezerTracks(label=$providerLabel)",
                        url = deezerUrl,
                        statusCode = response.code
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = "Deezer",
                operation = "fetchDeezerTracks(label=$providerLabel)",
                url = deezerUrl,
                throwable = e
            )
        }
        if (list.isEmpty()) {
            return fetchItunesSearchTracks(enc, providerLabel)
        }
        return list
    }

    suspend fun fetchItunesSearchTracks(enc: String, providerLabel: String = "Deezer"): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        val itunesUrl = "https://itunes.apple.com/search?term=$enc&entity=song&limit=30"
        try {
            val request = Request.Builder()
                .url(itunesUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return emptyList()
                    val root = JSONObject(body)
                    val results = root.optJSONArray("results") ?: JSONArray()
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val trackId = item.optLong("trackId", 0L).toString()
                        val title = item.optString("trackName", "").trim()
                        val artistName = item.optString("artistName", "Unknown Artist").trim()
                        if (title.isBlank()) continue
                        val albumTitle = item.optString("collectionName", "Single").trim().ifBlank { "Single" }
                        val durationMs = item.optLong("trackTimeMillis", 0L)
                        val durationSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
                        val artwork100 = item.optString("artworkUrl100", "")
                        val coverUrl = com.anuj.obsidian.data.local.FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                            artwork100.replace("100x100bb", "1200x1200bb")
                        )
                        val releaseYear = item.optString("releaseDate", "2024").take(4).ifBlank { "2024" }
                        val explicit = item.optString("trackExplicitness", "").equals("explicit", ignoreCase = true)
                        val artistIdRaw = item.optLong("artistId", 0L)
                        val canonicalSingerId = if (artistIdRaw > 0L) "itunes_art_$artistIdRaw" else generateSingerFingerprint(artistName)
                        val popularityScore = ((results.length() - i).coerceAtLeast(1) * 28_000L)

                        list.add(
                            SearchResultItem(
                                id = "itunes_$trackId",
                                title = title,
                                artist = artistName,
                                album = albumTitle,
                                durationSeconds = durationSec,
                                coverUrl = coverUrl,
                                bitDepth = "16-bit",
                                sampleRate = "44.1 kHz",
                                provider = providerLabel,
                                isrc = "",
                                releaseYear = releaseYear,
                                isExplicit = explicit,
                                streamUrl = "",
                                artistId = canonicalSingerId,
                                artistIds = listOf(canonicalSingerId),
                                singerMatchScore = 1.0f,
                                isMetadataOnly = false,
                                popularityScore = popularityScore
                            )
                        )
                    }
                } else {
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = "Apple-iTunes",
                        operation = "fetchItunesSearchTracks(label=$providerLabel)",
                        url = itunesUrl,
                        statusCode = response.code
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = "Apple-iTunes",
                operation = "fetchItunesSearchTracks(label=$providerLabel)",
                url = itunesUrl,
                throwable = e
            )
        }
        return list
    }

    fun extractSaavnArtistMapNames(moreInfo: JSONObject?): String {
        if (moreInfo == null) return ""
        val artistMap = moreInfo.optJSONObject("artistMap") ?: return ""
        val primary = artistMap.optJSONArray("primary_artists") ?: artistMap.optJSONArray("artists") ?: return ""
        val names = mutableListOf<String>()
        for (i in 0 until primary.length()) {
            val name = primary.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
            if (name.isNotBlank()) names.add(name)
        }
        return names.joinToString(", ")
    }

    suspend fun fetchSaavnTracks(enc: String): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        val officialEndpoints = listOf(
            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&cc=in&p=1&n=25&q=$enc",
            "https://www.jiosaavn.com/api.php?__call=search.getSongSearchResults&_format=json&_marker=0&cc=in&p=1&n=25&q=$enc",
            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&cc=in&p=1&n=25&q=$enc"
        )
        suspend fun fetchSaavnEndpoint(jioUrl: String): List<SearchResultItem> {
            val out = mutableListOf<SearchResultItem>()
            try {
                val request = Request.Builder()
                    .url(jioUrl)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .build()
                apiClient.executeCancellable(request) { response ->
                    if (response.isSuccessful) {
                        val rawBody = response.body?.string()
                        if (rawBody != null) {
                            val startIdx = rawBody.indexOf('{')
                            val endIdx = rawBody.lastIndexOf('}')
                            if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                                val cleanJson = rawBody.substring(startIdx, endIdx + 1)
                                val root = JSONObject(cleanJson)
                                val resultsArray = root.optJSONArray("results")
                                    ?: root.optJSONObject("data")?.optJSONArray("results")
                                if (resultsArray != null && resultsArray.length() > 0) {
                                    for (i in 0 until resultsArray.length()) {
                                        val item = resultsArray.optJSONObject(i) ?: continue
                                        val moreInfo = item.optJSONObject("more_info")
                                        val id = item.optString("id", "")
                                        val rawTitle = item.optString("song", item.optString("title", item.optString("name", "Unknown Track")))
                                        val cleanTitle = MusicApiMatchScoring.cleanHtmlEntities(rawTitle)
                                        val artistMapNames = extractSaavnArtistMapNames(moreInfo)
                                        val rawArtist = item.optString("primary_artists", item.optString("singers", ""))
                                            .ifBlank { artistMapNames.ifBlank { item.optString("subtitle", "Unknown Artist") } }
                                        val cleanArtist = MusicApiMatchScoring.cleanHtmlEntities(rawArtist)
                                        val albumName = MusicApiMatchScoring.cleanHtmlEntities(
                                            item.optString("album", moreInfo?.optString("album", "Single") ?: "Single")
                                        )
                                        val duration = item.optString("duration", "0").toIntOrNull()
                                            ?: moreInfo?.optString("duration", "0")?.toIntOrNull()
                                            ?: item.optInt("duration", 210)
                                        val year = item.optString("year", "2024").ifBlank { "2024" }
                                        val image150 = item.optString("image", "")
                                        val coverUrl = com.anuj.obsidian.data.local.FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(
                                            image150.replace("150x150.jpg", "500x500.jpg").replace("50x50.jpg", "500x500.jpg")
                                        )
                                        val rawArtistId = item.optString("primary_artists_id", item.optString("singers_id", ""))
                                        val canonicalSingerId = if (rawArtistId.isNotBlank()) "saavn_art_$rawArtistId" else generateSingerFingerprint(cleanArtist)

                                        val rawPlayCount = item.optString("play_count", "")
                                            .filter { it.isDigit() }
                                            .toLongOrNull()
                                            ?: moreInfo?.optString("play_count", "")?.filter { it.isDigit() }?.toLongOrNull()
                                            ?: item.optLong("playCount", 0L)
                                        val popularityScore = rawPlayCount.coerceAtLeast(((resultsArray.length() - i).coerceAtLeast(1)) * 45_000L)

                                        val has320 = moreInfo?.optString("320kbps", "true")?.equals("false", ignoreCase = true) != true &&
                                            item.optString("320kbps", "true").equals("false", ignoreCase = true) != true

                                        val encMediaUrl = item.optString("encrypted_media_url", "")
                                            .ifBlank { moreInfo?.optString("encrypted_media_url", "") ?: "" }

                                        var fullStream320k = if (encMediaUrl.isNotBlank()) {
                                            com.anuj.obsidian.data.remote.providers.JioSaavnProvider.decryptSaavnUrl(encMediaUrl, prefer320 = has320)
                                        } else ""
                                        val mediaPreview = item.optString("media_preview_url", "")
                                            .ifBlank { moreInfo?.optString("media_preview_url", moreInfo.optString("vlink", "")) ?: "" }
                                        if (mediaPreview.isNotBlank()) {
                                            val transformed = com.anuj.obsidian.data.remote.providers.JioSaavnProvider.transformToFullLengthSaavnUrl(mediaPreview, prefer320 = has320)
                                            fullStream320k = if (fullStream320k.isBlank()) transformed else "$fullStream320k,$transformed"
                                        }

                                        val cleanDuration = duration.coerceAtLeast(0)

                                        out.add(
                                            SearchResultItem(
                                                id = "saavn_$id",
                                                title = cleanTitle,
                                                artist = cleanArtist,
                                                album = albumName,
                                                durationSeconds = cleanDuration,
                                                coverUrl = coverUrl,
                                                bitDepth = "16-bit",
                                                sampleRate = "44.1 kHz",
                                                provider = "JioSaavn",
                                                isrc = "USFLAC" + Random.nextInt(1000000, 9999999),
                                                releaseYear = year,
                                                isExplicit = false,
                                                streamUrl = fullStream320k,
                                                artistId = canonicalSingerId,
                                                artistIds = listOf(canonicalSingerId),
                                                singerMatchScore = 1.0f,
                                                isMetadataOnly = false,
                                                popularityScore = popularityScore
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        ProviderNetworkDiagnostics.logProviderHttpStatus(
                            provider = "JioSaavn-Official",
                            operation = "fetchSaavnTracks",
                            url = jioUrl,
                            statusCode = response.code
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderNetworkDiagnostics.logProviderFailure(
                    provider = "JioSaavn-Official",
                    operation = "fetchSaavnTracks",
                    url = jioUrl,
                    throwable = e
                )
            }
            return out
        }
        // First endpoint runs alone (happy path stays a single request);
        // only when it yields nothing playable do the remaining endpoints
        // race concurrently instead of burning sequential read timeouts.
        list.addAll(fetchSaavnEndpoint(officialEndpoints[0]))
        if (!list.any { it.streamUrl.isNotBlank() && isSafeFullLengthUrl(it.streamUrl) }) {
            val raced = supervisorScope {
                officialEndpoints.drop(1).map { ep ->
                    async(Dispatchers.IO) { fetchSaavnEndpoint(ep) }
                }.map { it.await() }
            }
            raced.forEach { list.addAll(it) }
        }
        if (list.any { it.streamUrl.isNotBlank() && isSafeFullLengthUrl(it.streamUrl) }) {
            return list
        }

        // Fallback to JioSaavn Mirror APIs if official endpoints were blocked or omitted stream URLs
        val mirrorUrls = listOf(
            "https://saavn.dev/api/search/songs?query=$enc&limit=20",
            "https://jiosaavn-api-privatecvc2.vercel.app/search/songs?query=$enc&limit=20",
            "https://jiosaavn-api-private-us.vercel.app/search/songs?query=$enc&limit=20"
        )
        for (mUrl in mirrorUrls) {
            try {
                val req = Request.Builder()
                    .url(mUrl)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Accept", "application/json")
                    .build()
                apiClient.executeCancellable(req) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        if (body.contains("{")) {
                            val root = JSONObject(body)
                            val resultsArr = root.optJSONObject("data")?.optJSONArray("results")
                                ?: root.optJSONArray("results")
                            if (resultsArr != null && resultsArr.length() > 0) {
                                val mirrorList = mutableListOf<SearchResultItem>()
                                for (i in 0 until resultsArr.length()) {
                                    val item = resultsArr.optJSONObject(i) ?: continue
                                    val id = item.optString("id", "")
                                    val cleanTitle = MusicApiMatchScoring.cleanHtmlEntities(item.optString("name", item.optString("title", "Unknown Track")))
                                    val primaryArtistsArr = item.optJSONObject("artists")?.optJSONArray("primary")
                                    val cleanArtist = if (primaryArtistsArr != null && primaryArtistsArr.length() > 0) {
                                        (0 until primaryArtistsArr.length())
                                            .mapNotNull { idx -> primaryArtistsArr.optJSONObject(idx)?.optString("name", "")?.takeIf { it.isNotBlank() } }
                                            .joinToString(", ")
                                            .let { MusicApiMatchScoring.cleanHtmlEntities(it) }
                                    } else {
                                        MusicApiMatchScoring.cleanHtmlEntities(item.optString("primaryArtists", item.optString("singers", "Unknown Artist")))
                                    }
                                    val albumName = MusicApiMatchScoring.cleanHtmlEntities(
                                        item.optJSONObject("album")?.optString("name", "Single")
                                            ?: item.optString("album", "Single")
                                    )
                                    val duration = item.optInt("duration", 0).coerceAtLeast(0)
                                    val year = item.optString("year", "2024").ifBlank { "2024" }
                                    val rawPlayCount = item.optLong("playCount", 0L).takeIf { it > 0L }
                                        ?: item.optString("playCount", item.optString("play_count", ""))
                                            .filter { it.isDigit() }
                                            .toLongOrNull()
                                        ?: 0L
                                    val popularityScore = rawPlayCount.coerceAtLeast(((resultsArr.length() - i).coerceAtLeast(1)) * 45_000L)

                                    val imgArr = item.optJSONArray("image")
                                    val rawCover = if (imgArr != null && imgArr.length() > 0) {
                                        val lastImg = imgArr.optJSONObject(imgArr.length() - 1)
                                        lastImg?.optString("url", lastImg.optString("link", "")) ?: ""
                                    } else item.optString("image", "")
                                    val coverUrl = com.anuj.obsidian.data.local.FastAlbumArtHelper.upgradeArtworkUrlToMaxQuality(rawCover)

                                    val dlArr = item.optJSONArray("downloadUrl")
                                    var streamUrl = ""
                                    if (dlArr != null && dlArr.length() > 0) {
                                        for (dIdx in dlArr.length() - 1 downTo 0) {
                                            val dlObj = dlArr.optJSONObject(dIdx)
                                            val candidate = dlObj?.optString("url", dlObj.optString("link", ""))?.trim().orEmpty()
                                            if (candidate.startsWith("http") && isSafeFullLengthUrl(candidate)) {
                                                streamUrl = candidate
                                                break
                                            }
                                        }
                                    }
                                    if (streamUrl.isNotBlank()) {
                                        val canonicalSingerId = generateSingerFingerprint(cleanArtist)
                                        mirrorList.add(
                                            SearchResultItem(
                                                id = "saavn_$id",
                                                title = cleanTitle,
                                                artist = cleanArtist,
                                                album = albumName,
                                                durationSeconds = duration,
                                                coverUrl = coverUrl,
                                                bitDepth = "16-bit",
                                                sampleRate = "44.1 kHz",
                                                provider = "JioSaavn",
                                                isrc = "USFLAC" + Random.nextInt(1000000, 9999999),
                                                releaseYear = year,
                                                isExplicit = false,
                                                streamUrl = streamUrl,
                                                artistId = canonicalSingerId,
                                                artistIds = listOf(canonicalSingerId),
                                                singerMatchScore = 1.0f,
                                                isMetadataOnly = false,
                                                popularityScore = popularityScore
                                            )
                                        )
                                    }
                                }
                                if (mirrorList.isNotEmpty()) return mirrorList
                            }
                        }
                    } else {
                        ProviderNetworkDiagnostics.logProviderHttpStatus(
                            provider = "JioSaavn-Mirror",
                            operation = "fetchSaavnTracks(mirrorFallback)",
                            url = mUrl,
                            statusCode = resp.code
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderNetworkDiagnostics.logProviderFailure(
                    provider = "JioSaavn-Mirror",
                    operation = "fetchSaavnTracks(mirrorFallback)",
                    url = mUrl,
                    throwable = e
                )
            }
        }

        return list
    }

    suspend fun fetchJamendoTracks(enc: String): List<SearchResultItem> {
        val list = mutableListOf<SearchResultItem>()
        val jamendoUrl = "https://api.jamendo.com/v3.0/tracks/?client_id=56d30c95&format=json&limit=30&order=popularity_total&namesearch=$enc&audioformat=mp32"
        try {
            val request = Request.Builder().url(jamendoUrl).build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return emptyList()
                    val json = JSONObject(body)
                    val resultsArray = json.optJSONArray("results") ?: JSONArray()
                    for (i in 0 until resultsArray.length()) {
                        val item = resultsArray.optJSONObject(i) ?: continue
                        val id = item.optString("id", "")
                        val title = item.optString("name", "Unknown Track")
                        val artist = item.optString("artist_name", "Unknown Artist")
                        val artistIdRaw = item.optString("artist_id", "")
                        val canonicalSingerId = if (artistIdRaw.isNotBlank()) "jamendo_art_$artistIdRaw" else generateSingerFingerprint(artist)
                        val album = item.optString("album_name", "Single")
                        val duration = item.optInt("duration", 210)
                        val audioUrl = item.optString("audio", "")
                        val image = item.optString("image", "")

                        val cleanDuration = duration.coerceAtLeast(0)
                        val popularityScore = ((resultsArray.length() - i).coerceAtLeast(1) * 15_000L)

                        list.add(
                            SearchResultItem(
                                id = "jamendo_$id",
                                title = title,
                                artist = artist,
                                album = album,
                                durationSeconds = cleanDuration,
                                coverUrl = image,
                                bitDepth = "16-bit",
                                sampleRate = "44.1 kHz",
                                provider = "SoundCloud",
                                isrc = "JAM" + Random.nextInt(1000000, 9999999),
                                releaseYear = "2024",
                                isExplicit = false,
                                streamUrl = audioUrl,
                                artistId = canonicalSingerId,
                                artistIds = listOf(canonicalSingerId),
                                singerMatchScore = 1.0f,
                                isMetadataOnly = audioUrl.isBlank(),
                                popularityScore = popularityScore
                            )
                        )
                    }
                } else {
                    ProviderNetworkDiagnostics.logProviderHttpStatus(
                        provider = "Jamendo-SoundCloud",
                        operation = "fetchJamendoTracks",
                        url = jamendoUrl,
                        statusCode = response.code
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderNetworkDiagnostics.logProviderFailure(
                provider = "Jamendo-SoundCloud",
                operation = "fetchJamendoTracks",
                url = jamendoUrl,
                throwable = e
            )
        }
        return list
    }
}
