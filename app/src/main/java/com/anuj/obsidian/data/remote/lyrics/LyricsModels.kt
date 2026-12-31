package com.anuj.obsidian.data.remote.lyrics

enum class LyricsConfidence {
    HIGH,
    MEDIUM,
    LOW,
    NONE
}

enum class LyricsDiscoveryStatus {
    FOUND_SYNCED,
    FOUND_PLAIN,
    NOT_FOUND,
    OFFLINE,
    CANCELLED
}

data class LyricsTrackInput(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSeconds: Int = 0,
    val isrc: String = "",
    val trackId: Long = 0L,
    val localFilePath: String = "",
    val albumArtUrl: String = "",
    val youtubeVideoId: String = ""
)

data class NormalizedLyricsMetadata(
    val originalTitle: String,
    val originalArtist: String,
    val originalAlbum: String,
    val cleanTitle: String,
    val relaxedTitle: String,
    val alternateTitles: List<String>,
    val primaryArtist: String,
    val featuredArtists: List<String>,
    val allArtists: List<String>,
    val cleanAlbum: String,
    val durationSeconds: Int,
    val isrc: String,
    val versionQualifiers: Set<String>,
    val isInstrumentalTrack: Boolean,
    val canonicalCacheKey: String,
    val youtubeVideoId: String = "",
    val normalizedTargetTitles: List<String> = emptyList(),
    val normalizedTargetArtists: List<String> = emptyList(),
    val normalizedTargetAlbum: String = ""
)

data class LyricsSearchQuery(
    val title: String,
    val artist: String,
    val album: String = "",
    val alternateTitle: String = "",
    val label: String,
    val priority: Int
)

data class LyricsCandidate(
    val providerId: String,
    val matchedTitle: String = "",
    val matchedArtist: String = "",
    val matchedAlbum: String = "",
    val matchedDurationSec: Int = 0,
    val matchedIsrc: String = "",
    val rawLyrics: String,
    val isSynced: Boolean,
    val isTruncatedPreview: Boolean = false,
    val hasTrackMetadata: Boolean = true
)

data class VerifiedLyricsCandidate(
    val candidate: LyricsCandidate,
    val cleanedLyrics: String,
    val isSynced: Boolean,
    val confidence: LyricsConfidence,
    val score: Int,
    val reasons: List<String>
)

data class LyricsProviderResult(
    val candidates: List<LyricsCandidate> = emptyList(),
    val retryAfterMs: Long = 0L,
    val httpStatus: Int = 0,
    val error: String = ""
)

interface LyricsProviderClient {
    val providerId: String
    val displayName: String
    val tier: Int
    val supportsSynced: Boolean
    val requiresApiKey: Boolean get() = false

    fun isConfigured(): Boolean = true

    fun supportsInput(metadata: NormalizedLyricsMetadata): Boolean = true

    suspend fun search(
        metadata: NormalizedLyricsMetadata,
        queries: List<LyricsSearchQuery>
    ): LyricsProviderResult
}

internal const val DEFAULT_LYRICS_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

/**
 * One selectable lyrics result (provider + detected language) from a discovery run.
 * The winner is always first; the rest let the user switch language/provider when
 * providers returned different-language or different-recording lyrics.
 */
data class LyricsLanguageOption(
    val providerId: String = "",
    val languageCode: String = "und",
    val languageLabel: String = "Unknown",
    val lyrics: String = "",
    val isSynced: Boolean = false,
    val confidence: LyricsConfidence = LyricsConfidence.NONE,
    val score: Int = 0,
    val matchedTitle: String = "",
    val matchedArtist: String = ""
)

data class LyricsDiscoveryResult(
    val lyrics: String = "",
    val isSynced: Boolean = false,
    val providerId: String = "",
    val confidence: LyricsConfidence = LyricsConfidence.NONE,
    val score: Int = 0,
    val status: LyricsDiscoveryStatus = LyricsDiscoveryStatus.NOT_FOUND,
    val matchedTitle: String = "",
    val matchedArtist: String = "",
    val failureSummary: String = "",
    val alternates: List<LyricsLanguageOption> = emptyList()
) {
    val isSuccess: Boolean
        get() = lyrics.isNotBlank() &&
            (status == LyricsDiscoveryStatus.FOUND_SYNCED || status == LyricsDiscoveryStatus.FOUND_PLAIN)
}

internal object LyricsLogger {
    @Volatile
    var customSink: ((level: String, tag: String, message: String) -> Unit)? = null

    fun d(tag: String, message: String) {
        val sink = customSink
        if (sink != null) {
            sink("D", tag, message)
            return
        }
        runCatching { android.util.Log.d(tag, message) }
    }

    fun w(tag: String, message: String) {
        val sink = customSink
        if (sink != null) {
            sink("W", tag, message)
            return
        }
        runCatching { android.util.Log.w(tag, message) }
    }
}
