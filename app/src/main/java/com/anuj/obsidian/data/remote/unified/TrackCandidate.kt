package com.anuj.obsidian.data.remote.unified

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo

enum class ExtractionProviderType {
    CATALOG_DIRECT,
    CATALOG_ON_DEMAND,
    YT_DLP,
    SOUNDCLOUD
}

@Immutable
data class ExtractionCandidate(
    val providerId: String,
    val providerLabel: String,
    val providerType: ExtractionProviderType,
    val sourceTrackId: String = "",
    val sourceUrl: String = "",
    val youtubeVideoId: String = "",
    val directStreamUrls: List<String> = emptyList(),
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val isrc: String = "",
    val durationSeconds: Int = 0,
    val releaseYear: String = "",
    val bitrateKbps: Int = 0,
    val codec: String = "",
    val isLossless: Boolean = false,
    val qualityScore: Double = 0.0,
    val ytDlpInfo: YtDlpTrackInfo? = null
)

@Immutable
data class UnifiedTrackRecord(
    val primaryItem: SearchResultItem,
    val canonicalKey: String,
    val candidates: List<ExtractionCandidate>
) {
    fun bestYouTubeCandidate(): ExtractionCandidate? =
        candidates
            .filter {
                it.providerType == ExtractionProviderType.YT_DLP ||
                    it.youtubeVideoId.isNotBlank() ||
                    UnifiedTrackNormalizer.isYouTubeUrl(it.sourceUrl)
            }
            .maxByOrNull { it.qualityScore }

    fun bestCatalogDirectCandidate(): ExtractionCandidate? =
        candidates
            .filter {
                it.providerType == ExtractionProviderType.CATALOG_DIRECT &&
                    it.directStreamUrls.isNotEmpty()
            }
            .maxByOrNull { it.qualityScore }

    fun providerBadges(): List<String> =
        candidates.map { it.providerLabel.trim() }.filter { it.isNotBlank() }.distinct()
}
