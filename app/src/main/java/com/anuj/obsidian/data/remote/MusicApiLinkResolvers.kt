package com.anuj.obsidian.data.remote

import android.util.Log
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService.BROWSER_USER_AGENT
import com.anuj.obsidian.data.remote.MusicApiService.OEmbedMetadata
import com.anuj.obsidian.data.remote.MusicApiService.TAG
import com.anuj.obsidian.data.remote.MusicApiService.apiClient
import com.anuj.obsidian.data.remote.MusicApiService.calculateTrackTitleMatchScore
import com.anuj.obsidian.data.remote.MusicApiService.canResolveStreamsOnDemand
import com.anuj.obsidian.data.remote.MusicApiService.fetchDeezerTracks
import com.anuj.obsidian.data.remote.MusicApiService.fetchJamendoTracks
import com.anuj.obsidian.data.remote.MusicApiService.fetchSaavnTracks
import com.anuj.obsidian.data.remote.MusicApiService.generateSingerFingerprint
import com.anuj.obsidian.data.remote.MusicApiService.getEnabledExtensionIds
import com.anuj.obsidian.data.remote.MusicApiService.isSafeFullLengthUrl
import com.anuj.obsidian.data.remote.MusicApiService.matchArtistsWithSingerId
import com.anuj.obsidian.data.remote.MusicApiService.splitArtistsList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.random.Random

internal object MusicApiLinkResolvers {
    private val SPOTIFY_TRACK_REGEX = Regex("""track[/:]([a-zA-Z0-9]+)""")
    private val SPOTIFY_ALBUM_REGEX = Regex("""album[/:]([a-zA-Z0-9]+)""")
    private val SPOTIFY_PLAYLIST_REGEX = Regex("""playlist[/:]([a-zA-Z0-9]+)""")
    private val SPOTIFY_ARTIST_REGEX = Regex("""artist[/:]([a-zA-Z0-9]+)""")
    private val SPOTIFY_CANONICAL_URL_REGEX = Regex(
        """https://open\.spotify\.com/(?:intl-[a-z-]+/)?(?:track|album|playlist|artist)/[a-zA-Z0-9]+""",
        RegexOption.IGNORE_CASE
    )
    private val DEEZER_TRACK_REGEX = Regex("""track[/:]([0-9]+)""")
    private val DEEZER_ALBUM_REGEX = Regex("""album[/:]([0-9]+)""")
    private val JAMENDO_TRACK_REGEX = Regex("""track[/:]([0-9]+)""")
    private val JAMENDO_ALBUM_REGEX = Regex("""album[/:]([0-9]+)""")
    private val BANDCAMP_TRACK_REGEX = Regex("""track/([a-zA-Z0-9_-]+)""")
    private val BANDCAMP_ALBUM_REGEX = Regex("""album/([a-zA-Z0-9_-]+)""")


    suspend fun resolveSpotifyMetadata(url: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = url.trim().split("?").firstOrNull() ?: url.trim()
            val trackMatch = SPOTIFY_TRACK_REGEX.find(cleanUrl)
            if (trackMatch != null) {
                val trackId = trackMatch.groupValues[1]
                val embedUrl = "https://open.spotify.com/embed/track/$trackId"
                val embedReq = Request.Builder()
                    .url(embedUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
                    .build()
                try {
                    apiClient.executeCancellable(embedReq) { resp ->
                        if (resp.isSuccessful) {
                            val html = resp.body?.string() ?: ""
                            val scriptStart = html.indexOf("<script id=\"__NEXT_DATA__\"")
                            if (scriptStart != -1) {
                                val jsonStart = html.indexOf(">", scriptStart) + 1
                                val jsonEnd = html.indexOf("</script>", jsonStart)
                                if (jsonStart > 0 && jsonEnd > jsonStart) {
                                    val data = JSONObject(html.substring(jsonStart, jsonEnd))
                                    val entity = data.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity")
                                    if (entity != null) {
                                        val title = entity.optString("title", entity.optString("name", ""))
                                        val artists = entity.optJSONArray("artists")
                                        val artist = if (artists != null && artists.length() > 0) {
                                            artists.optJSONObject(0)?.optString("name", "") ?: ""
                                        } else ""
                                        if (title.isNotBlank()) {
                                            return@withContext Pair(title, artist)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d(TAG, "Spotify embed parse note: ${e.message}")
                }
            }

            // Fallback: oEmbed
            val encodedUrl = URLEncoder.encode(cleanUrl, StandardCharsets.UTF_8.toString())
            val oEmbedUrl = "https://open.spotify.com/oembed?url=$encodedUrl"
            val request = Request.Builder()
                .url(oEmbedUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()

            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    val title = json.optString("title", "")
                    val author = json.optString("author_name", "")
                    if (title.isNotBlank()) {
                        return@withContext Pair(title, author)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Failed to resolve Spotify oEmbed: ${e.message}")
        }
        null
    }

    suspend fun resolveSpotifyAlbumOrPlaylistTracks(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SearchResultItem>()
        try {
            val expandedUrl = expandShortSpotifyUrlIfNeeded(url.trim())
            val cleanUrl = expandedUrl.split("?").firstOrNull() ?: expandedUrl
            val trackMatch = SPOTIFY_TRACK_REGEX.find(cleanUrl)
            val albumMatch = SPOTIFY_ALBUM_REGEX.find(cleanUrl)
            val playlistMatch = SPOTIFY_PLAYLIST_REGEX.find(cleanUrl)
            val artistMatch = SPOTIFY_ARTIST_REGEX.find(cleanUrl)
            val embedUrl = when {
                trackMatch != null -> "https://open.spotify.com/embed/track/${trackMatch.groupValues[1]}"
                albumMatch != null -> "https://open.spotify.com/embed/album/${albumMatch.groupValues[1]}"
                playlistMatch != null -> "https://open.spotify.com/embed/playlist/${playlistMatch.groupValues[1]}"
                artistMatch != null -> "https://open.spotify.com/embed/artist/${artistMatch.groupValues[1]}"
                else -> return@withContext emptyList()
            }

            val embedReq = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()

            apiClient.executeCancellable(embedReq) { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string() ?: return@withContext emptyList()
                    val scriptStart = html.indexOf("<script id=\"__NEXT_DATA__\"")
                    if (scriptStart != -1) {
                        val jsonStart = html.indexOf(">", scriptStart) + 1
                        val jsonEnd = html.indexOf("</script>", jsonStart)
                        if (jsonStart > 0 && jsonEnd > jsonStart) {
                            val data = JSONObject(html.substring(jsonStart, jsonEnd))
                            val entity = data.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity")
                            if (entity != null) {
                                val entityType = entity.optString("type", "")
                                val isAlbum = albumMatch != null || entityType.equals("album", ignoreCase = true)
                                val isArtist = artistMatch != null || entityType.equals("artist", ignoreCase = true)
                                val collectionTitle = MusicApiMatchScoring.cleanHtmlEntities(entity.optString("title", entity.optString("name", ""))).trim()
                                val collectionSubtitle = MusicApiMatchScoring.cleanHtmlEntities(entity.optString("subtitle", "")).trim()
                                val collectionCoverUrl = extractBestSpotifyImageUrl(entity)
                                val releaseYearRaw = entity.optJSONObject("releaseDate")?.optString("isoString", "")
                                    ?.take(4).orEmpty().ifBlank { "2024" }
                                val trackList = entity.optJSONArray("trackList") ?: JSONArray()

                                val enabledIdsSnapshot = getEnabledExtensionIds()
                                val spotifyMetadataOnly = !canResolveStreamsOnDemand(enabledIdsSnapshot)
                                if (trackList.length() == 0 && trackMatch != null) {
                                    val singleTitle = collectionTitle.ifBlank { "Unknown Track" }
                                    val singleArtist = extractSpotifyArtistsFromJson(entity)
                                        .ifBlank { collectionSubtitle.takeIf { !MusicApiMatchScoring.isPlaceholderArtist(it) } ?: "Unknown Artist" }
                                    val durationMs = entity.optInt("duration", 0)
                                    val albumName = entity.optJSONObject("albumOfTrack")?.optString("name", "")
                                        ?.let { MusicApiMatchScoring.cleanHtmlEntities(it) }?.ifBlank { singleTitle } ?: singleTitle
                                    list.add(
                                        SearchResultItem(
                                            id = "spotify_${trackMatch.groupValues[1]}",
                                            title = singleTitle,
                                            artist = singleArtist,
                                            album = albumName,
                                            durationSeconds = if (durationMs > 1000) durationMs / 1000 else 0,
                                            coverUrl = collectionCoverUrl,
                                            bitDepth = "16-bit",
                                            sampleRate = "44.1 kHz",
                                            provider = "Spotify",
                                            isrc = "",
                                            releaseYear = releaseYearRaw,
                                            isExplicit = entity.optBoolean("isExplicit", false),
                                            streamUrl = "",
                                            trackNumber = 1,
                                            artistId = generateSingerFingerprint(singleArtist),
                                            artistIds = listOf(generateSingerFingerprint(singleArtist)),
                                            singerMatchScore = 1.0f,
                                            isMetadataOnly = spotifyMetadataOnly
                                        )
                                    )
                                } else {
                                    for (i in 0 until trackList.length()) {
                                        val tObj = trackList.optJSONObject(i) ?: continue
                                        val trackTitle = MusicApiMatchScoring.cleanHtmlEntities(tObj.optString("title", "Track #${i + 1}")).trim()
                                        val durationMs = tObj.optInt("duration", 0)
                                        val uri = tObj.optString("uri", "")
                                        val idPart = uri.substringAfterLast(":", "sp_${i + 1}")

                                        val trackArtist = extractSpotifyArtistsFromJson(tObj).ifBlank {
                                            when {
                                                isAlbum && collectionSubtitle.isNotBlank() && !MusicApiMatchScoring.isPlaceholderArtist(collectionSubtitle) -> collectionSubtitle
                                                isArtist && collectionTitle.isNotBlank() && !MusicApiMatchScoring.isPlaceholderArtist(collectionTitle) -> collectionTitle
                                                else -> ""
                                            }
                                        }
                                        val trackCover = extractBestSpotifyImageUrl(tObj).ifBlank {
                                            if (isAlbum) collectionCoverUrl else ""
                                        }
                                        val trackDurSec = if (durationMs > 1000) durationMs / 1000 else 0
                                        val finalArtist = trackArtist.ifBlank { "Unknown Artist" }

                                        list.add(
                                            SearchResultItem(
                                                id = "spotify_$idPart",
                                                title = trackTitle,
                                                artist = finalArtist,
                                                album = if (isAlbum && collectionTitle.isNotBlank()) collectionTitle else "",
                                                durationSeconds = trackDurSec,
                                                coverUrl = trackCover,
                                                bitDepth = "16-bit",
                                                sampleRate = "44.1 kHz",
                                                provider = "Spotify",
                                                isrc = "",
                                                releaseYear = releaseYearRaw,
                                                isExplicit = tObj.optBoolean("isExplicit", false),
                                                streamUrl = "",
                                                trackNumber = i + 1,
                                                artistId = generateSingerFingerprint(finalArtist),
                                                artistIds = listOf(generateSingerFingerprint(finalArtist)),
                                                singerMatchScore = 1.0f,
                                                isMetadataOnly = spotifyMetadataOnly
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Spotify album/playlist extract error: ${e.message}")
        }
        if (list.isNotEmpty()) {
            enrichTracksWithCatalogMetadata(list)
        } else {
            emptyList()
        }
    }

    fun expandShortSpotifyUrlIfNeeded(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val lower = trimmed.lowercase()
        if (!lower.contains("spotify.link") && !lower.contains("spoti.fi")) {
            return trimmed
        }
        return try {
            val req = Request.Builder()
                .url(trimmed)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.newCall(req).execute().use { resp ->
                val resolved = resp.request.url.toString()
                if (resolved.contains("spotify.com", ignoreCase = true)) {
                    resolved
                } else {
                    val body = resp.body?.string().orEmpty()
                    val canonical = SPOTIFY_CANONICAL_URL_REGEX
                        .find(body)
                        ?.value
                    canonical ?: resolved
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Short Spotify link expansion fallback: ${e.message}")
            trimmed
        }
    }

    fun extractSpotifyArtistsFromJson(obj: JSONObject): String {
        val artistNames = mutableListOf<String>()
        val artistsArr = obj.optJSONArray("artists")
        if (artistsArr != null) {
            for (j in 0 until artistsArr.length()) {
                val aName = MusicApiMatchScoring.cleanHtmlEntities(artistsArr.optJSONObject(j)?.optString("name", "") ?: "").trim()
                if (aName.isNotBlank() && !MusicApiMatchScoring.isPlaceholderArtist(aName)) {
                    artistNames.add(aName)
                }
            }
        }
        if (artistNames.isNotEmpty()) return artistNames.distinct().joinToString(", ")

        val sub = MusicApiMatchScoring.cleanHtmlEntities(obj.optString("subtitle", "")).trim()
        if (sub.isNotBlank() && !MusicApiMatchScoring.isPlaceholderArtist(sub)) {
            return sub
        }
        val altArtist = MusicApiMatchScoring.cleanHtmlEntities(obj.optString("artist", "")).trim()
        if (altArtist.isNotBlank() && !MusicApiMatchScoring.isPlaceholderArtist(altArtist)) {
            return altArtist
        }
        return ""
    }

    fun extractBestSpotifyImageUrl(obj: JSONObject): String {
        val imageArray = obj.optJSONObject("visualIdentity")?.optJSONArray("image")
            ?: obj.optJSONObject("coverArt")?.optJSONArray("sources")
            ?: obj.optJSONArray("images")
            ?: return ""
        var bestUrl = ""
        var bestDim = -1
        for (idx in 0 until imageArray.length()) {
            val imgObj = imageArray.optJSONObject(idx) ?: continue
            val urlCandidate = imgObj.optString("url", "").trim()
            val widthCandidate = imgObj.optInt("maxWidth", imgObj.optInt("width", idx))
            if (urlCandidate.isNotBlank() && widthCandidate >= bestDim) {
                bestDim = widthCandidate
                bestUrl = urlCandidate
            }
        }
        return bestUrl
    }

    suspend fun enrichTracksWithCatalogMetadata(items: List<SearchResultItem>): List<SearchResultItem> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()
        val enriched = items.toMutableList()
        val indicesToEnrich = items.indices.filter { idx ->
            val it = items[idx]
            MusicApiMatchScoring.isPlaceholderArtist(it.artist) || it.album.isBlank() || it.coverUrl.isBlank() || it.isrc.isBlank()
        }
        if (indicesToEnrich.isEmpty()) return@withContext items

        for (chunk in indicesToEnrich.chunked(8)) {
            supervisorScope {
                chunk.map { idx ->
                    async {
                        val base = enriched[idx]
                        val updated = fetchVerifiedCatalogMetadata(base)
                        idx to updated
                    }
                }.forEach { deferred ->
                    try {
                        val (idx, updated) = deferred.await()
                        enriched[idx] = updated
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        enriched
    }

    private suspend fun fetchVerifiedCatalogMetadata(item: SearchResultItem): SearchResultItem {
        val cleanTitle = MusicApiMatchScoring.cleanSearchTitleForMatch(item.title)
        val hasArtist = !MusicApiMatchScoring.isPlaceholderArtist(item.artist)
        val primaryArtist = if (hasArtist) splitArtistsList(item.artist).firstOrNull().orEmpty() else ""

        // 1. Try Deezer Search (has full contributor/album/cover_xl)
        try {
            val q = if (hasArtist && primaryArtist.isNotBlank()) {
                "track:\"${cleanTitle}\" artist:\"${primaryArtist}\""
            } else {
                cleanTitle
            }
            val encQ = URLEncoder.encode(q, StandardCharsets.UTF_8.toString())
            val req = Request.Builder()
                .url("https://api.deezer.com/search?q=$encQ&limit=6")
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.executeCancellable(req) { resp ->
                if (resp.isSuccessful) {
                    val dataArr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data")
                    if (dataArr != null) {
                        var bestObj: JSONObject? = null
                        var bestScore = -1.0
                        for (i in 0 until dataArr.length()) {
                            val cand = dataArr.optJSONObject(i) ?: continue
                            val cDur = cand.optInt("duration", 0)
                            if (item.durationSeconds > 30 && cDur > 30 && kotlin.math.abs(item.durationSeconds - cDur) > 35) continue
                            val cTitle = MusicApiMatchScoring.cleanHtmlEntities(cand.optString("title", ""))
                            val tScore = calculateTrackTitleMatchScore(cleanTitle, cTitle)
                            if (tScore < 0.72) continue
                            val cArtist = MusicApiMatchScoring.cleanHtmlEntities(cand.optJSONObject("artist")?.optString("name", "") ?: "")
                            val aScore = if (hasArtist) matchArtistsWithSingerId(item.artist, "", cArtist, "") else 0.85
                            if (hasArtist && aScore < 0.62) continue
                            val score = (tScore * 0.55) + (aScore * 0.45)
                            if (score > bestScore) {
                                bestScore = score
                                bestObj = cand
                            }
                        }
                        if (bestObj != null) {
                            val albumObj = bestObj.optJSONObject("album")
                            val realAlbum = MusicApiMatchScoring.cleanHtmlEntities(albumObj?.optString("title", "") ?: "").ifBlank { item.album }
                            val realCover = albumObj?.optString("cover_xl", "")?.ifBlank {
                                albumObj.optString("cover_big", albumObj.optString("cover_medium", ""))
                            }.orEmpty().ifBlank { item.coverUrl }
                            val cArtist = MusicApiMatchScoring.cleanHtmlEntities(bestObj.optJSONObject("artist")?.optString("name", "") ?: "")
                            val finalArtist = when {
                                !hasArtist && cArtist.isNotBlank() -> cArtist
                                hasArtist && cArtist.length > item.artist.length && matchArtistsWithSingerId(item.artist, "", cArtist, "") >= 0.85 -> cArtist
                                else -> item.artist
                            }
                            val finalDur = bestObj.optInt("duration", 0).takeIf { it > 30 } ?: item.durationSeconds
                            return item.copy(
                                artist = finalArtist,
                                album = realAlbum.ifBlank { "Single" },
                                coverUrl = realCover,
                                durationSeconds = finalDur,
                                artistId = generateSingerFingerprint(finalArtist),
                                artistIds = listOf(generateSingerFingerprint(finalArtist))
                            )
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException || e is VirtualMachineError || e is LinkageError) throw e
        }

        // 2. Fallback to iTunes Search (great artwork 1400x1400 & album metadata)
        try {
            val term = if (hasArtist && primaryArtist.isNotBlank()) "$cleanTitle $primaryArtist" else cleanTitle
            val encTerm = URLEncoder.encode(term, StandardCharsets.UTF_8.toString())
            val req = Request.Builder()
                .url("https://itunes.apple.com/search?term=$encTerm&entity=song&limit=6")
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
            apiClient.executeCancellable(req) { resp ->
                if (resp.isSuccessful) {
                    val resultsArr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("results")
                    if (resultsArr != null) {
                        var bestObj: JSONObject? = null
                        var bestScore = -1.0
                        for (i in 0 until resultsArr.length()) {
                            val cand = resultsArr.optJSONObject(i) ?: continue
                            val cDur = cand.optInt("trackTimeMillis", 0) / 1000
                            if (item.durationSeconds > 30 && cDur > 30 && kotlin.math.abs(item.durationSeconds - cDur) > 35) continue
                            val cTitle = MusicApiMatchScoring.cleanHtmlEntities(cand.optString("trackName", ""))
                            val tScore = calculateTrackTitleMatchScore(cleanTitle, cTitle)
                            if (tScore < 0.72) continue
                            val cArtist = MusicApiMatchScoring.cleanHtmlEntities(cand.optString("artistName", ""))
                            val aScore = if (hasArtist) matchArtistsWithSingerId(item.artist, "", cArtist, "") else 0.85
                            if (hasArtist && aScore < 0.62) continue
                            val score = (tScore * 0.55) + (aScore * 0.45)
                            if (score > bestScore) {
                                bestScore = score
                                bestObj = cand
                            }
                        }
                        if (bestObj != null) {
                            val realAlbum = MusicApiMatchScoring.cleanHtmlEntities(bestObj.optString("collectionName", "")).ifBlank { item.album }
                            val rawArt = bestObj.optString("artworkUrl100", "")
                            val hiResArt = if (rawArt.isNotBlank()) rawArt.replace("100x100bb", "1400x1400bb") else item.coverUrl
                            val cArtist = MusicApiMatchScoring.cleanHtmlEntities(bestObj.optString("artistName", ""))
                            val finalArtist = if (!hasArtist && cArtist.isNotBlank()) cArtist else item.artist
                            val releaseYear = bestObj.optString("releaseDate", "").take(4).ifBlank { item.releaseYear }
                            val finalDur = (bestObj.optInt("trackTimeMillis", 0) / 1000).takeIf { it > 30 } ?: item.durationSeconds
                            return item.copy(
                                artist = finalArtist,
                                album = realAlbum.ifBlank { "Single" },
                                coverUrl = hiResArt,
                                releaseYear = releaseYear,
                                durationSeconds = finalDur,
                                artistId = generateSingerFingerprint(finalArtist),
                                artistIds = listOf(generateSingerFingerprint(finalArtist))
                            )
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException || e is VirtualMachineError || e is LinkageError) throw e
        }

        return item.copy(album = item.album.ifBlank { "Spotify Playlist Track" })
    }

    suspend fun resolveDeezerLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val list = mutableListOf<SearchResultItem>()
        try {
            val trackMatch = DEEZER_TRACK_REGEX.find(url)
            val albumMatch = DEEZER_ALBUM_REGEX.find(url)

            if (trackMatch != null) {
                val trackId = trackMatch.groupValues[1]
                val trackUrl = "https://api.deezer.com/track/$trackId"
                val request = Request.Builder().url(trackUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val item = JSONObject(body)
                        if (!item.has("error")) {
                            val id = item.optLong("id", trackId.toLongOrNull() ?: 0L).toString()
                            val title = item.optString("title", "Unknown Title")
                            val duration = item.optInt("duration", 210)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val artistObj = item.optJSONObject("artist")
                            val artistName = artistObj?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val albumObj = item.optJSONObject("album")
                            val albumTitle = albumObj?.optString("title", "Single") ?: "Single"
                            val coverUrl = albumObj?.optString("cover_xl", "")?.ifBlank {
                                albumObj.optString("cover_big", albumObj.optString("cover_medium", ""))
                            } ?: ""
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
                                    provider = "Deezer",
                                    isrc = isrc,
                                    releaseYear = "2024",
                                    isExplicit = explicit,
                                    streamUrl = "",
                                    artistId = generateSingerFingerprint(artistName),
                                    artistIds = listOf(generateSingerFingerprint(artistName)),
                                    singerMatchScore = 1.0f
                                )
                            )
                        }
                    }
                }
            } else if (albumMatch != null) {
                val albumId = albumMatch.groupValues[1]
                val albumTracksUrl = "https://api.deezer.com/album/$albumId/tracks?limit=100"
                val request = Request.Builder().url(albumTracksUrl).header("User-Agent", BROWSER_USER_AGENT).build()
                apiClient.executeCancellable(request) { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: return@withContext emptyList()
                        val root = JSONObject(body)
                        val dataArray = root.optJSONArray("data") ?: JSONArray()
                        for (i in 0 until dataArray.length()) {
                            val item = dataArray.optJSONObject(i) ?: continue
                            val id = item.optLong("id", 0L).toString()
                            val title = item.optString("title", "Track #${i + 1}")
                            val duration = item.optInt("duration", 210)
                            val isrc = item.optString("isrc", "")
                            val explicit = item.optBoolean("explicit_lyrics", false)
                            val artistObj = item.optJSONObject("artist")
                            val artistName = artistObj?.optString("name", "Unknown Artist") ?: "Unknown Artist"
                            val finalDuration = duration.coerceAtLeast(0)

                            list.add(
                                SearchResultItem(
                                    id = "deezer_$id",
                                    title = title,
                                    artist = artistName,
                                    album = "Album",
                                    durationSeconds = finalDuration,
                                    coverUrl = "https://e-cdns-images.dzcdn.net/images/cover/$albumId/1000x1000-000000-80-0-0.jpg",
                                    bitDepth = "16-bit",
                                    sampleRate = "44.1 kHz",
                                    provider = "Deezer",
                                    isrc = isrc,
                                    releaseYear = "2024",
                                    isExplicit = explicit,
                                    streamUrl = "",
                                    artistId = generateSingerFingerprint(artistName),
                                    artistIds = listOf(generateSingerFingerprint(artistName)),
                                    singerMatchScore = 1.0f
                                )
                            )
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Deezer link resolution error: ${e.message}")
        }
        list
    }

    suspend fun resolveYouTubeOEmbedWithArtwork(url: String): OEmbedMetadata? = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(url, StandardCharsets.UTF_8.toString())
            val oEmbedUrl = "https://www.youtube.com/oembed?url=$enc&format=json"
            val req = Request.Builder().url(oEmbedUrl).header("User-Agent", BROWSER_USER_AGENT).build()
            apiClient.executeCancellable(req) { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    val rawTitle = json.optString("title", "")
                    val author = json.optString("author_name", "")
                    val thumb = json.optString("thumbnail_url", "")
                    if (rawTitle.isNotBlank()) {
                        val parts = rawTitle.split(" - ", limit = 2)
                        return@withContext if (parts.size == 2) {
                            OEmbedMetadata(
                                title = parts[1].replace(MusicApiMatchScoring.PAREN_BRACKET_REGEX, "").trim().ifBlank { rawTitle.trim() },
                                artist = parts[0].trim(),
                                thumbnailUrl = thumb
                            )
                        } else {
                            OEmbedMetadata(
                                title = rawTitle.replace(MusicApiMatchScoring.PAREN_BRACKET_REGEX, "").trim().ifBlank { rawTitle.trim() },
                                artist = author.replace("- Topic", "").trim(),
                                thumbnailUrl = thumb
                            )
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "YouTube oEmbed error: ${e.message}")
        }
        null
    }

    suspend fun resolveSoundCloudOEmbedWithArtwork(url: String): OEmbedMetadata? = withContext(Dispatchers.IO) {
        try {
            val enc = URLEncoder.encode(url, StandardCharsets.UTF_8.toString())
            val oEmbedUrl = "https://soundcloud.com/oembed?url=$enc&format=json"
            val req = Request.Builder().url(oEmbedUrl).header("User-Agent", BROWSER_USER_AGENT).build()
            apiClient.executeCancellable(req) { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    val title = json.optString("title", "")
                    val author = json.optString("author_name", "")
                    val thumb = json.optString("thumbnail_url", "")
                    if (title.isNotBlank()) {
                        val parts = title.split(" by ", limit = 2)
                        return@withContext if (parts.size == 2) {
                            OEmbedMetadata(parts[0].trim(), parts[1].trim(), thumb)
                        } else {
                            OEmbedMetadata(title.trim(), author.trim(), thumb)
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "SoundCloud oEmbed error: ${e.message}")
        }
        null
    }

    fun extractMusicServiceSlugQuery(url: String): String {
        try {
            val path = url.substringBefore("?").trimEnd('/')
            val segments = path.split("/").filter { it.isNotBlank() }
            val lastSegment = segments.lastOrNull() ?: ""
            if (lastSegment.isNotBlank() && !lastSegment.all { it.isDigit() }) {
                return lastSegment.replace("-", " ").replace("_", " ").trim()
            }
            if (segments.size >= 2) {
                val prev = segments[segments.size - 2]
                if (prev.isNotBlank() && !prev.all { it.isDigit() } && prev != "track" && prev != "album" && prev != "playlist") {
                    return prev.replace("-", " ").replace("_", " ").trim()
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Slug extraction note: ${e.message}")
        }
        return ""
    }

    suspend fun resolveYouTubeMusicLink(
        url: String,
        ytDlpEngineOverride: com.anuj.obsidian.data.remote.ytdlp.YtDlpEngine? = null
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val enabledIds = getEnabledExtensionIds()
        val canResolve = canResolveStreamsOnDemand(enabledIds)
        val ytEnabled = "ytmusic-spotiflac" in enabledIds || "yt-dlp" in enabledIds

        val activeEngine = ytDlpEngineOverride ?: run {
            if (com.anuj.obsidian.ObsidianApplication.isInitialized) {
                com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(
                    com.anuj.obsidian.ObsidianApplication.instance
                )
            } else null
        }

        val videoId = com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.extractYouTubeVideoId(url)
        if (ytEnabled && activeEngine != null) {
            val extracted = com.anuj.obsidian.util.runCatchingCancellable {
                kotlinx.coroutines.withTimeoutOrNull(14_000L) {
                    activeEngine.extractInfo(url)
                }
            }.getOrNull()
            if (extracted != null && extracted.ok && extracted.tracks.isNotEmpty()) {
                val mapped = com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.registerYtDlpTracks(
                    tracks = extracted.tracks,
                    enabledIds = enabledIds
                )
                Log.i(
                    TAG,
                    "resolveYouTubeMusicLink(trackId=${videoId.ifBlank { "playlist" }}, provider=yt-dlp, stage=link_extract, " +
                        "outcome=success, items=${mapped.size}, playlist=${extracted.isPlaylist}, " +
                        "ytDlp=${extracted.extractorVersion}, ejs=${extracted.ejsVersion}, clientProfile=${extracted.clientProfile})"
                )
                if (mapped.isNotEmpty()) return@withContext mapped
            } else if (extracted != null) {
                Log.w(
                    TAG,
                    "resolveYouTubeMusicLink(trackId=${videoId.ifBlank { "unknown" }}, provider=yt-dlp, stage=link_extract, " +
                        "outcome=fallback_oembed, errorKind=${extracted.errorKind.code}, http=${extracted.httpStatus}, " +
                        "ytDlp=${extracted.extractorVersion}, ejs=${extracted.ejsVersion}, clientProfile=${extracted.clientProfile})"
                )
            }
        }

        // Fallback to oEmbed metadata while still attaching YouTube URL candidate for on-demand extraction
        val oembed = resolveYouTubeOEmbedWithArtwork(url)
        val title = oembed?.title?.ifBlank { "YouTube Track" } ?: "YouTube Track"
        val artist = oembed?.artist?.ifBlank { "YouTube Music" } ?: "YouTube Music"
        val coverUrl = oembed?.thumbnailUrl.orEmpty()

        Log.i(TAG, "resolveYouTubeMusicLink(trackId=${videoId.ifBlank { "unknown" }}, stage=oembed_fallback, title='$title', artist='$artist', canResolve=$canResolve)")

        val stableId = if (videoId.isNotBlank()) "yt_$videoId" else "ytm_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}"
        val result = SearchResultItem(
            id = stableId,
            title = title,
            artist = artist,
            album = if (canResolve) "YouTube Music" else "YouTube Music (Metadata Only)",
            durationSeconds = 0,
            coverUrl = coverUrl,
            bitDepth = if (canResolve) "160kbps M4A" else "",
            sampleRate = if (canResolve) "48 kHz" else "",
            provider = if (ytEnabled) "YouTube (yt-dlp)" else "YouTube Music",
            isrc = "",
            releaseYear = "",
            isExplicit = false,
            streamUrl = "",
            isMetadataOnly = !canResolve
        )
        val norm = com.anuj.obsidian.data.remote.unified.UnifiedTrackNormalizer.normalizeItem(result, url)
        com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.registerRecord(
            com.anuj.obsidian.data.remote.unified.UnifiedTrackRecord(
                primaryItem = result,
                canonicalKey = norm.canonicalBucketKey,
                candidates = listOf(
                    com.anuj.obsidian.data.remote.unified.ExtractionCandidate(
                        providerId = "yt-dlp",
                        providerLabel = "YouTube (yt-dlp)",
                        providerType = com.anuj.obsidian.data.remote.unified.ExtractionProviderType.YT_DLP,
                        sourceTrackId = stableId,
                        sourceUrl = url,
                        youtubeVideoId = videoId,
                        title = title,
                        artist = artist,
                        coverUrl = coverUrl
                    )
                )
            )
        )
        listOf(result)
    }

    suspend fun resolveSoundCloudLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val oembed = resolveSoundCloudOEmbedWithArtwork(url) ?: return@withContext emptyList()
        val title = oembed.title
        val artist = oembed.artist
        val enabledIds = getEnabledExtensionIds()
        val matched = if ("soundcloud" in enabledIds) {
            val query = if (artist.isNotBlank()) "$title $artist" else title
            val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            fetchJamendoTracks(enc).firstOrNull { cand ->
                calculateTrackTitleMatchScore(title, cand.title) >= 0.65
            }
        } else null

        val resolvedStreamUrl = matched?.streamUrl?.takeIf { it.isNotBlank() && isSafeFullLengthUrl(it) }.orEmpty()
        val isMetaOnly = resolvedStreamUrl.isBlank() && !canResolveStreamsOnDemand(enabledIds)
        Log.i(
            TAG,
            "resolveSoundCloudLink: title='$title' artist='$artist' streamUrl=${if (resolvedStreamUrl.isBlank()) "EMPTY (metaOnly=$isMetaOnly)" else "SET"}"
        )

        val result = SearchResultItem(
            id = "sc_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}",
            title = title,
            artist = artist.ifBlank { "SoundCloud" },
            album = matched?.album ?: "SoundCloud Release",
            durationSeconds = matched?.durationSeconds ?: 0,
            coverUrl = oembed.thumbnailUrl.ifBlank { matched?.coverUrl.orEmpty() },
            bitDepth = if (isMetaOnly) "" else "16-bit",
            sampleRate = if (isMetaOnly) "" else "44.1 kHz",
            provider = "SoundCloud",
            isrc = matched?.isrc ?: "",
            releaseYear = matched?.releaseYear ?: "2024",
            isExplicit = matched?.isExplicit ?: false,
            streamUrl = resolvedStreamUrl,
            isMetadataOnly = isMetaOnly
        )
        listOf(result)
    }



    /**
     * Native page-meta entity extraction for ID-only links (Tidal/Qobuz/Amazon):
     * fetches the page HTML and parses og:title / <title> into (title, artist)
     * without any third-party conversion API. Tidal serves
     * og:title="Artist - Title"; others use "Title by Artist" forms.
     */
    suspend fun extractMusicPageTitleArtist(url: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val html = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
            runCatching {
                apiClient.executeCancellable(
                    Request.Builder().url(url).header("User-Agent", BROWSER_USER_AGENT).build()
                ) { resp -> if (resp.isSuccessful) resp.body?.string() else null }
            }.getOrNull()
        } ?: return@withContext null
        parseMusicPageTitleArtist(html)
    }

    internal fun parseMusicPageTitleArtist(html: String): Pair<String, String>? {
        fun decode(v: String): String = v.replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .trim()
        fun metaContent(prop: String): String {
            val p1 = Regex("""property=["']$prop["']\s+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(html)
            val p2 = Regex("""content=["']([^"']*)["']\s+property=["']$prop["']""", RegexOption.IGNORE_CASE).find(html)
            return decode((p1 ?: p2)?.groupValues?.get(1).orEmpty())
        }
        val ogTitle = metaContent("og:title")
        val pageTitle = Regex("""<title[^>]*>([^<]*)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let(::decode).orEmpty()
        val raw = ogTitle.ifBlank { pageTitle }
        if (raw.isBlank() || raw.contains("Not Found", ignoreCase = true)) return null
        val byMatch = Regex("""^(.+?)\s+by\s+(.+?)(?:\s+on\s+.*|\s*\|\s*.*)?$""", RegexOption.IGNORE_CASE).find(raw)
        if (byMatch != null) {
            val t = byMatch.groupValues[1].trim()
            val a = byMatch.groupValues[2].trim()
            if (t.isNotBlank() && a.isNotBlank()) return t to a
        }
        if (ogTitle.isNotBlank()) {
            val dashParts = raw.split(" - ", limit = 2)
            if (dashParts.size == 2) {
                val a = dashParts[0].trim()
                val t = dashParts[1].trim()
                if (a.isNotBlank() && t.isNotBlank() && !a.equals("TIDAL", ignoreCase = true)) return t to a
            }
        }
        val cleaned = raw.substringBefore(" | TIDAL").substringBefore(" | Qobuz")
            .substringBefore(" - TIDAL").substringBefore(" on TIDAL").trim()
        if (cleaned.isBlank() || cleaned.equals("Qobuz", ignoreCase = true) ||
            cleaned.equals("Amazon Music", ignoreCase = true)
        ) {
            return null
        }
        return cleaned to ""
    }

    /**
     * Amazon Music serves a JS shell with a generic <title> to normal agents,
     * but prerenders full page meta for search crawlers. Fetching with a
     * Googlebot UA yields titles like "Play 21 by Adele on Amazon Music"
     * (albums) or "Rolling in the Deep song by Adele from 21 on Amazon Music"
     * (tracks), which parse into a usable (title, artist) pair.
     */
    private const val AMAZON_BOT_USER_AGENT =
        "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"

    internal fun parseAmazonMusicTitleArtist(html: String): Pair<String, String>? {
        fun decode(v: String): String = v.replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .trim()
        val ogTitle = Regex("""(?:property|name)=["'](?:og:title|twitter:title)["']\s+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let(::decode).orEmpty()
        val pageTitle = Regex("""<title[^>]*>([^<]*)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let(::decode).orEmpty()
        var raw = ogTitle.ifBlank { pageTitle }
        if (raw.isBlank()) return null
        if (raw.contains("Listen to songs", ignoreCase = true)) return null
        // Embed player pages: "Amazon Music - Track {Title} [Explicit]".
        raw.removePrefix("Amazon Music - Track ").let { stripped ->
            if (stripped != raw) {
                val title = stripped.replace(Regex("""\s*\[(Explicit|Clean)\]\s*$""", RegexOption.IGNORE_CASE), "").trim()
                return title.takeIf { it.isNotBlank() }?.let { it to "" }
            }
        }
        var cleaned = raw.removePrefix("Play ").trim()
        cleaned = cleaned.substringBefore(" on Amazon Music")
            .substringBefore(" | Amazon Music")
            .substringBefore(" - Amazon Music")
            .trim()
        if (cleaned.isBlank() || cleaned.equals("Amazon Music", ignoreCase = true)) return null
        val bySong = Regex("""^(.+?)\s+song\s+by\s+(.+)$""", RegexOption.IGNORE_CASE).find(cleaned)
        val byPlain = Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE).find(cleaned)
        val match = bySong ?: byPlain
        if (match != null) {
            val title = match.groupValues[1].trim()
            // Track pages append the album: "{Artist} from {Album}".
            val artist = match.groupValues[2].substringBefore(" from ").trim()
            if (title.isNotBlank() && artist.isNotBlank()) return title to artist
        }
        return cleaned to ""
    }

    /**
     * Amazon-specific meta extraction: crawler-UA page fetch (track page
     * preferred when the share carries trackAsin), then the embed player as
     * a title-only fallback. Returns (title, artist) or null.
     */
    suspend fun extractAmazonMusicTitleArtist(url: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        suspend fun fetchTitleText(target: String, ua: String): String? = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
            runCatching {
                apiClient.executeCancellable(
                    Request.Builder().url(target).header("User-Agent", ua).build()
                ) { resp -> if (resp.isSuccessful) resp.body?.string() else null }
            }.getOrNull()
        }
        val host = Regex("""^(https?://[^/]+)""").find(url)?.groupValues?.get(1)
        val trackAsin = Regex("""[?&]trackAsin=([A-Za-z0-9]{10})""").find(url)?.groupValues?.get(1)
            ?: Regex("""/tracks/([A-Za-z0-9]{10})""").find(url)?.groupValues?.get(1)
        val candidates = ArrayList<String>(2)
        if (host != null && trackAsin != null) {
            candidates.add("$host/tracks/$trackAsin")
        }
        candidates.add(url)
        for (candidate in candidates) {
            val html = fetchTitleText(candidate, AMAZON_BOT_USER_AGENT) ?: continue
            parseAmazonMusicTitleArtist(html)?.let { return@withContext it }
        }
        // Embed fallback (track title only, no artist).
        val embedAsin = trackAsin
            ?: Regex("""/(?:albums|tracks)/([A-Za-z0-9]{10})""").find(url)?.groupValues?.get(1)
        if (!embedAsin.isNullOrBlank()) {
            val embedHtml = fetchTitleText(
                "https://music.amazon.com/embed/$embedAsin/?id=$embedAsin&marketplaceId=ATVPDKIKX0DER",
                BROWSER_USER_AGENT
            ) ?: return@withContext null
            parseAmazonMusicTitleArtist(embedHtml)
        } else {
            null
        }
    }

    /**
     * Best search query for a music-service link: rich slug (2+ words) wins;
     * otherwise fall back to native page-meta extraction (ID-only URLs),
     * then the raw slug.
     */
    suspend fun resolveMusicQueryFromLink(url: String): String {
        val slug = extractMusicServiceSlugQuery(url)
        if (slug.split(" ").count { it.isNotBlank() } >= 2) return slug
        val meta = extractMusicPageTitleArtist(url) ?: return slug
        return listOf(meta.second, meta.first).filter { it.isNotBlank() }
            .joinToString(" ").ifBlank { slug }
    }

    suspend fun resolveTidalLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = resolveMusicQueryFromLink(url).ifBlank { "Tidal Master" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults = fetchDeezerTracks(enc).ifEmpty { fetchSaavnTracks(enc) }
        searchResults.map { it.copy(provider = "Tidal HiFi Lossless", bitDepth = "16-bit", sampleRate = "44.1 kHz") }
    }

    suspend fun resolveQobuzLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = resolveMusicQueryFromLink(url).ifBlank { "Qobuz Hi-Res" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults = fetchDeezerTracks(enc).ifEmpty { fetchSaavnTracks(enc) }
        searchResults.map { it.copy(provider = "Qobuz Lossless", bitDepth = "16-bit", sampleRate = "44.1 kHz") }
    }

    suspend fun resolveAmazonMusicLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        // Amazon pages carry no usable meta for normal agents (JS shell), so
        // resolve via the crawler-prerendered title first; generic slug/meta
        // extraction is only a fallback.
        val amazonMeta = extractAmazonMusicTitleArtist(url)
        val query = (amazonMeta?.let { meta ->
            listOf(meta.second, meta.first).filter { it.isNotBlank() }.joinToString(" ")
        } ?: resolveMusicQueryFromLink(url)).ifBlank { "Amazon Music" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults = fetchDeezerTracks(enc).ifEmpty { fetchSaavnTracks(enc) }
        searchResults.map { it.copy(id = "amzn_${it.id.removePrefix("deezer_")}", provider = "Amazon Music HD", bitDepth = "16-bit", sampleRate = "44.1 kHz") }
    }


    suspend fun resolveGaanaLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        // Keyless native path: Gaana share URLs are slug URLs
        // (gaana.com/song/<slug>-<id>); search catalogs by cleaned slug.
        val rawSlug = extractMusicServiceSlugQuery(url)
        val query = rawSlug.split(" ")
            .filter { it.isNotBlank() }
            .let { tokens ->
                if (tokens.size > 1 && tokens.last().all { it.isDigit() }) tokens.dropLast(1) else tokens
            }
            .joinToString(" ")
        if (query.isBlank()) return@withContext emptyList()
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val searchResults = fetchSaavnTracks(enc).ifEmpty { fetchDeezerTracks(enc) }
        searchResults.map {
            it.copy(id = "gaana_${it.id.removePrefix("saavn_").removePrefix("deezer_")}", provider = "Gaana")
        }
    }

    suspend fun resolveJamendoLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = extractMusicServiceSlugQuery(url).ifBlank { "Jamendo" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        try {
            fetchJamendoTracks(enc).map { it.copy(provider = "Jamendo Music") }
        } catch (e: Exception) {
            Log.d(TAG, "Jamendo link resolution note: ${e.message}")
            emptyList()
        }
    }

    suspend fun resolveBandcampLink(url: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val query = extractMusicServiceSlugQuery(url).ifBlank { "Bandcamp" }
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
        val bandcampSearchUrl = "https://bandcamp.com/api/search?search_type=track&q=$enc&pretty=true"
        val request = Request.Builder().url(bandcampSearchUrl).header("User-Agent", BROWSER_USER_AGENT).build()
        try {
            apiClient.executeCancellable(request) { response ->
                if (!response.isSuccessful) return@executeCancellable emptyList()
                val body = response.body?.string() ?: return@executeCancellable emptyList()
                val json = JSONObject(body)
                val results = json.optJSONArray("items") ?: json.optJSONArray("tracks") ?: JSONArray()
                buildList {
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val trackTitle = item.optString("name", "")
                        if (trackTitle.isBlank()) continue
                        add(SearchResultItem(
                            id = "bandcamp_${item.optString("id", "")}",
                            title = trackTitle,
                            artist = item.optString("artist", ""),
                            album = item.optString("album", ""),
                            durationSeconds = item.optInt("duration", 0),
                            coverUrl = item.optString("art_url", ""),
                            bitDepth = "16-bit",
                            sampleRate = "44.1 kHz",
                            provider = "Bandcamp",
                            isrc = "",
                            releaseYear = "",
                            isExplicit = false,
                            streamUrl = ""
                        ))
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Bandcamp link resolution note: ${e.message}")
            emptyList()
        }
    }

    suspend fun queryTidalIsrcOrMetadata(isrc: String, title: String, artist: String): SearchResultItem? = withContext(Dispatchers.IO) {
        try {
            val query = if (isrc.isNotBlank() && isrc.startsWith("US", ignoreCase = true) || isrc.startsWith("GB", ignoreCase = true)) {
                isrc
            } else {
                "$title $artist"
            }
            val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val tidalSearchUrl = "https://api.deezer.com/search?q=$enc&limit=5"
            val request = Request.Builder().url(tidalSearchUrl).header("User-Agent", BROWSER_USER_AGENT).build()
            apiClient.executeCancellable(request) { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    val data = json.optJSONArray("data")
                    if (data != null && data.length() > 0) {
                        val item = data.optJSONObject(0) ?: return@withContext null
                        val trackTitle = item.optString("title", title)
                        val artistName = item.optJSONObject("artist")?.optString("name", artist) ?: artist
                        val albumName = item.optJSONObject("album")?.optString("title", "Studio Master") ?: "Studio Master"
                        val coverXl = item.optJSONObject("album")?.optString("cover_xl", "")
                            ?.ifBlank { item.optJSONObject("album")?.optString("cover_big", "") ?: "" } ?: ""

                        return@withContext SearchResultItem(
                            id = "tidal_${item.optLong("id")}",
                            title = trackTitle,
                            artist = artistName,
                            album = albumName,
                            durationSeconds = item.optInt("duration", 0).coerceAtLeast(0),
                            coverUrl = coverXl,
                            bitDepth = "16-bit",
                            sampleRate = "44.1 kHz",
                            provider = "Tidal Lossless",
                            isrc = item.optString("isrc", isrc),
                            releaseYear = "2024",
                            isExplicit = item.optBoolean("explicit_lyrics", false),
                            streamUrl = ""
                        )
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Tidal ISRC search note: ${e.message}")
        }
        null
    }
}
