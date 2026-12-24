package com.anuj.obsidian.data.remote

import android.net.Uri
import org.json.JSONObject

/** A browsable online playlist that Auvelis resolves and plays itself, without opening another app. */
internal data class OnlinePlaylist(
    val id: String,
    val title: String,
    val provider: String,
    val owner: String = "",
    val trackCount: Int = 0,
    val playUrl: String
)

/**
 * In-app playlist catalog. Every entry carries a normal public playlist URL, so playback always
 * goes back through the existing link resolution in Auvelis - no external music app is involved.
 *
 * YouTube is served by the curated public chart playlists shipped with the app. Deezer supports
 * public playlist search without any key. Spotify search needs app credentials the project does
 * not have, so Spotify stays link-only for now.
 */
internal object OnlinePlaylistCatalog {

    private const val DEEZER_SEARCH_URL = "https://api.deezer.com/search/playlist"
    private const val DEEZER_CHART_PLAYLISTS_URL = "https://api.deezer.com/chart/0/playlists"

    val featured: List<OnlinePlaylist> = listOf(
        OnlinePlaylist(
            id = "yt_top_global",
            title = "Top 100 Global",
            provider = "YouTube Music",
            owner = "Official charts",
            trackCount = 100,
            playUrl = MusicApiChartsModule.YT_TOP_SONGS_GLOBAL_PLAYLIST
        ),
        OnlinePlaylist(
            id = "yt_top_india",
            title = "Top Songs India",
            provider = "YouTube Music",
            owner = "Official charts",
            trackCount = 100,
            playUrl = MusicApiChartsModule.YT_TOP_SONGS_INDIA_PLAYLIST
        ),
        OnlinePlaylist(
            id = "yt_viral",
            title = "Top Music Videos Viral",
            provider = "YouTube Music",
            owner = "Official charts",
            trackCount = 100,
            playUrl = MusicApiChartsModule.YT_TOP_MUSIC_VIDEOS_VIRAL_PLAYLIST
        )
    )

    private val searchCache = object : LinkedHashMap<String, List<OnlinePlaylist>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<OnlinePlaylist>>?): Boolean = size > 16
    }

    private val inFlightSearches = HashMap<String, kotlinx.coroutines.CompletableDeferred<List<OnlinePlaylist>>>()

    suspend fun search(query: String): List<OnlinePlaylist> {
        val clean = query.trim()
        if (clean.length < 2) return emptyList()
        val cacheKey = clean.lowercase()
        synchronized(searchCache) { searchCache[cacheKey] }?.let { return it }
        // Coalesce identical searches: every caller waits on the first in-flight request
        // instead of opening duplicate sockets and decoding the same response twice.
        var owner: kotlinx.coroutines.CompletableDeferred<List<OnlinePlaylist>>? = null
        val deferred = synchronized(inFlightSearches) {
            inFlightSearches[cacheKey] ?: kotlinx.coroutines.CompletableDeferred<List<OnlinePlaylist>>()
                .also {
                    inFlightSearches[cacheKey] = it
                    owner = it
                }
        }
        if (owner == null) return deferred.await()
        var parsed: List<OnlinePlaylist> = emptyList()
        try {
            val request = okhttp3.Request.Builder()
                .url("$DEEZER_SEARCH_URL?q=${Uri.encode(clean)}&limit=30")
                .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                .build()
            parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    MusicApiService.apiClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@runCatching emptyList()
                        parseDeezerPlaylistSearch(response.body?.string().orEmpty())
                    }
                }.getOrDefault(emptyList())
            }
            // Only cache real hits: an empty list may just be a failed request and must stay retryable.
            if (parsed.isNotEmpty()) {
                synchronized(searchCache) { searchCache[cacheKey] = parsed }
            }
            return parsed
        } finally {
            synchronized(inFlightSearches) { inFlightSearches.remove(cacheKey) }
            deferred.complete(parsed)
        }
    }

    @Volatile
    private var cachedCharts: List<OnlinePlaylist>? = null
    @Volatile
    private var cachedChartsAtMs: Long = 0L

    private const val CHARTS_TTL_MS = 60L * 60L * 1000L

    /** Public Deezer chart playlists for browsing, refreshed hourly (or on demand). */
    suspend fun browseCharts(forceRefresh: Boolean = false): List<OnlinePlaylist> {
        val nowMs = System.currentTimeMillis()
        cachedCharts
            ?.takeIf { !forceRefresh && nowMs - cachedChartsAtMs in 0 until CHARTS_TTL_MS }
            ?.let { return it }
        val request = okhttp3.Request.Builder()
            .url("$DEEZER_CHART_PLAYLISTS_URL?limit=20")
            .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
            .build()
        val parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                MusicApiService.apiClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@runCatching emptyList()
                    parseDeezerPlaylistSearch(response.body?.string().orEmpty())
                }
            }.getOrDefault(emptyList())
        }
        if (parsed.isNotEmpty()) {
            cachedCharts = parsed
            cachedChartsAtMs = nowMs
        }
        return parsed
    }
}

/** Pure parser for a Deezer playlist search response; malformed rows are skipped. */
internal fun parseDeezerPlaylistSearch(body: String): List<OnlinePlaylist> {
    if (body.isBlank()) return emptyList()
    val data = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull() ?: return emptyList()
    val out = ArrayList<OnlinePlaylist>(data.length())
    for (i in 0 until data.length()) {
        val item = data.optJSONObject(i) ?: continue
        val remoteId = item.optLong("id", 0L)
        val title = item.optString("title", "").trim()
        if (remoteId <= 0L || title.isBlank()) continue
        out.add(
            OnlinePlaylist(
                id = "deezer_$remoteId",
                title = title,
                provider = "Deezer",
                owner = item.optJSONObject("user")?.optString("name", "").orEmpty(),
                trackCount = item.optInt("nb_tracks", 0),
                playUrl = "https://www.deezer.com/playlist/$remoteId"
            )
        )
    }
    return out
}
