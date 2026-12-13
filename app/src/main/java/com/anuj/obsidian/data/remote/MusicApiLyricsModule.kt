package com.anuj.obsidian.data.remote

import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryEngine
import com.anuj.obsidian.data.remote.lyrics.LyricsDiscoveryResult
import com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput

/**
 * Multi-provider synchronized & plain lyrics facade delegating to [LyricsDiscoveryEngine].
 * Coordinates metadata normalization, multi-query planning, provider tiering, strict
 * verification scoring, rate-limit backoff, and short-TTL negative caching.
 */
internal object MusicApiLyricsModule {

    @Volatile
    private var engineInitialized = false

    private val engine: LyricsDiscoveryEngine by lazy {
        engineInitialized = true
        LyricsDiscoveryEngine(
            isOfflineProvider = {
                ObsidianHttpClient.isAppOfflineMode
            }
        )
    }

    suspend fun discoverLyrics(
        input: LyricsTrackInput,
        forceRefresh: Boolean = false
    ): LyricsDiscoveryResult = engine.discover(input, forceRefresh = forceRefresh)

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        isrc: String = "",
        forceRefresh: Boolean = false
    ): String {
        val result = engine.discover(
            LyricsTrackInput(
                title = title,
                artist = artist,
                album = album,
                durationSeconds = durationSeconds,
                isrc = isrc
            ),
            forceRefresh = forceRefresh
        )
        return if (result.isSuccess) result.lyrics else ""
    }

    fun clearNegativeCache(title: String, artist: String, album: String = "", isrc: String = "") {
        if (!engineInitialized) return
        engine.clearNegativeCacheFor(
            LyricsTrackInput(title = title, artist = artist, album = album, isrc = isrc)
        )
    }

    fun trimMemoryCache(evictAll: Boolean = false) {
        if (!engineInitialized) return
        engine.trimMemoryCache(evictAll)
    }
}
