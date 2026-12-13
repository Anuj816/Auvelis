package com.anuj.obsidian.data.remote.providers

import com.anuj.obsidian.data.remote.MusicApiLyricsModule
import com.anuj.obsidian.data.remote.lyrics.LyricsTrackInput

/**
 * Legacy entrypoint maintained for backwards compatibility; delegates to [MusicApiLyricsModule]
 * so all callers benefit from multi-provider verification and zero synthetic timestamp fabrication.
 */
object LyricsProvider {

    suspend fun fetchSyncedLyrics(title: String, artist: String, durationSec: Int = 0): String {
        val result = MusicApiLyricsModule.discoverLyrics(
            LyricsTrackInput(
                title = title,
                artist = artist,
                durationSeconds = durationSec.coerceAtLeast(0)
            )
        )
        return if (result.isSuccess && result.isSynced) result.lyrics else ""
    }

    suspend fun fetchBestLyrics(title: String, artist: String, album: String = "", durationSec: Int = 0): String =
        MusicApiLyricsModule.fetchLyrics(
            title = title,
            artist = artist,
            album = album,
            durationSeconds = durationSec.coerceAtLeast(0)
        )

    fun generateFallbackLrc(title: String, artist: String, durationSec: Int): String = ""
}
