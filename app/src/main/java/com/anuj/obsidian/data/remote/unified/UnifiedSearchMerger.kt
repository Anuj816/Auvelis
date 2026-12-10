package com.anuj.obsidian.data.remote.unified

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiProviderSearch
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo

/**
 * Merges heterogeneous music search results (existing Auvelis catalog/stream providers +
 * yt-dlp YouTube search) into one unified, intelligently deduplicated search list
 * while preserving every distinct version/edition and storing multi-provider extraction
 * candidates behind every result in [UnifiedTrackCandidateStore].
 */
object UnifiedSearchMerger {

    private data class MutableUnifiedEntry(
        var primaryItem: SearchResultItem,
        var meta: UnifiedTrackNormalizer.NormalizedTrackMeta,
        val candidates: MutableList<ExtractionCandidate>,
        var bestPopularity: Long
    )

    fun mergeResults(
        query: String,
        catalogItems: List<SearchResultItem>,
        ytTracks: List<YtDlpTrackInfo>,
        enabledIds: Set<String>,
        candidateStore: UnifiedTrackCandidateStore = UnifiedTrackCandidateStore
    ): List<SearchResultItem> {
        val canResolveOnDemand = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        val totalExpected = catalogItems.size + ytTracks.size
        val entries = ArrayList<MutableUnifiedEntry>(totalExpected)
        val byVideoId = HashMap<String, MutableUnifiedEntry>(totalExpected)
        val byIsrc = HashMap<String, MutableUnifiedEntry>(totalExpected)
        val byBucketKey = HashMap<String, MutableList<MutableUnifiedEntry>>(totalExpected)

        fun isrcIndexKey(meta: UnifiedTrackNormalizer.NormalizedTrackMeta): String {
            if (meta.realIsrc.isBlank()) return ""
            val lowerIsrc = meta.realIsrc.lowercase(java.util.Locale.ROOT)
            return when (meta.editionQualifiers.size) {
                0 -> lowerIsrc
                1 -> "$lowerIsrc|${meta.editionQualifiers.first()}"
                else -> "$lowerIsrc|${meta.editionQualifiers.sorted().joinToString("+")}"
            }
        }

        fun indexEntry(entry: MutableUnifiedEntry, meta: UnifiedTrackNormalizer.NormalizedTrackMeta) {
            if (meta.youtubeVideoId.isNotBlank()) {
                byVideoId.putIfAbsent(meta.youtubeVideoId, entry)
            }
            val iKey = isrcIndexKey(meta)
            if (iKey.isNotEmpty()) {
                byIsrc.putIfAbsent(iKey, entry)
            }
            if (meta.coreTitle.isNotBlank()) {
                val bucket = byBucketKey.getOrPut(meta.canonicalBucketKey) { ArrayList(2) }
                if (entry !in bucket) {
                    bucket.add(entry)
                }
            }
        }

        fun ingestEntry(item: SearchResultItem, initialCandidates: List<ExtractionCandidate>, sourceUrlHint: String) {
            if (item.title.isBlank()) return
            val meta = UnifiedTrackNormalizer.normalizeItem(item, sourceUrlHint)

            // 1. O(1) lookup by exact YouTube video ID, authentic ISRC, or canonical title+artist+edition bucket
            var matched: MutableUnifiedEntry? = null
            if (meta.youtubeVideoId.isNotBlank()) {
                matched = byVideoId[meta.youtubeVideoId]
            }
            if (matched == null && meta.realIsrc.isNotBlank()) {
                matched = byIsrc[isrcIndexKey(meta)]
            }
            if (matched == null && meta.coreTitle.isNotBlank()) {
                val bucketCandidates = byBucketKey[meta.canonicalBucketKey]
                if (bucketCandidates != null) {
                    for (candidate in bucketCandidates) {
                        if (UnifiedTrackNormalizer.areSameRecording(candidate.primaryItem, candidate.meta, item, meta)) {
                            matched = candidate
                            break
                        }
                    }
                }
            }
            // 2. Fuzzy fallback only for entries sharing the same edition qualifiers (exact videoId already checked)
            if (matched == null) {
                for (existing in entries) {
                    if (existing.meta.editionQualifiers != meta.editionQualifiers) continue
                    if (UnifiedTrackNormalizer.areSameRecording(existing.primaryItem, existing.meta, item, meta)) {
                        matched = existing
                        break
                    }
                }
            }

            if (matched == null) {
                val normalizedItem = item.copy(
                    title = meta.displayTitle.ifBlank { item.title },
                    artist = meta.displayArtist.ifBlank { item.artist },
                    isMetadataOnly = if (item.hasValidStreamUrl()) false else !canResolveOnDemand
                )
                val newEntry = MutableUnifiedEntry(
                    primaryItem = normalizedItem,
                    meta = meta,
                    candidates = initialCandidates.toMutableList(),
                    bestPopularity = item.popularityScore.coerceAtLeast(0L)
                )
                entries.add(newEntry)
                indexEntry(newEntry, meta)
            } else {
                // Merge metadata and append new extraction candidates
                matched.candidates.addAll(initialCandidates)
                matched.bestPopularity = maxOf(matched.bestPopularity, item.popularityScore.coerceAtLeast(0L))

                val cur = matched.primaryItem
                val curIsYt = cur.provider.contains("YouTube", true)
                val newIsYt = item.provider.contains("YouTube", true)

                // Prefer clean studio catalog naming/album/artwork when catalog + YouTube match
                val chosenTitle = when {
                    curIsYt && !newIsYt && meta.displayTitle.isNotBlank() -> meta.displayTitle
                    else -> cur.title
                }
                val chosenArtist = when {
                    curIsYt && !newIsYt && meta.displayArtist.isNotBlank() && !MusicApiService.isPlaceholderArtist(meta.displayArtist) -> meta.displayArtist
                    MusicApiService.isPlaceholderArtist(cur.artist) && !MusicApiService.isPlaceholderArtist(meta.displayArtist) -> meta.displayArtist
                    else -> cur.artist
                }
                val chosenAlbum = when {
                    (cur.album.isBlank() || cur.album.equals("YouTube", true) || cur.album.equals("Single", true)) &&
                        item.album.isNotBlank() && !item.album.equals("YouTube", true) -> item.album
                    else -> cur.album
                }
                val chosenCover = when {
                    cur.coverUrl.isBlank() && item.coverUrl.isNotBlank() -> item.coverUrl
                    curIsYt && !newIsYt && item.coverUrl.isNotBlank() -> item.coverUrl
                    else -> cur.coverUrl
                }
                val chosenDuration = when {
                    cur.durationSeconds > 15 -> cur.durationSeconds
                    item.durationSeconds > 15 -> item.durationSeconds
                    else -> maxOf(cur.durationSeconds, item.durationSeconds)
                }
                val chosenIsrc = if (UnifiedTrackNormalizer.isAuthenticIsrc(cur.isrc)) {
                    cur.isrc
                } else if (UnifiedTrackNormalizer.isAuthenticIsrc(item.isrc)) {
                    item.isrc
                } else {
                    cur.isrc.ifBlank { item.isrc }
                }
                val mergedStreamUrls = (cur.streamUrl.split(",") + item.streamUrl.split(","))
                    .map { it.trim() }
                    .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
                    .distinct()
                    .joinToString(",")
                val mergedProviderLabels = (
                    cur.provider.split("•").map { it.trim() } +
                        item.provider.split("•").map { it.trim() }
                    ).filter { it.isNotBlank() && !it.equals("Lossless", true) }
                    .distinct()
                    .take(2)
                    .joinToString(" • ")

                val updatedPrimary = cur.copy(
                    title = chosenTitle,
                    artist = chosenArtist,
                    album = chosenAlbum,
                    coverUrl = chosenCover,
                    durationSeconds = chosenDuration,
                    isrc = chosenIsrc,
                    releaseYear = cur.releaseYear.ifBlank { item.releaseYear },
                    isExplicit = cur.isExplicit || item.isExplicit,
                    streamUrl = mergedStreamUrls,
                    provider = mergedProviderLabels.ifBlank { cur.provider },
                    popularityScore = matched.bestPopularity,
                    isMetadataOnly = if (mergedStreamUrls.isNotBlank()) false else !canResolveOnDemand
                )
                matched.primaryItem = updatedPrimary
                val updatedMeta = UnifiedTrackNormalizer.normalizeItem(updatedPrimary, sourceUrlHint)
                matched.meta = updatedMeta
                indexEntry(matched, meta)
                indexEntry(matched, updatedMeta)
            }
        }

        // 1. Ingest catalog & direct-stream search results first (higher metadata precision)
        for (item in catalogItems) {
            val baseCandidates = candidateStore.buildDefaultCandidatesFromItem(item)
            ingestEntry(item, baseCandidates, sourceUrlHint = "")
        }

        // 2. Ingest yt-dlp YouTube search results concurrently merged into matching entries or kept distinct
        for (ytTrack in ytTracks) {
            if (ytTrack.title.isBlank() && ytTrack.videoId.isBlank()) continue
            val (ytItem, ytCandidate) = candidateStore.toSearchResultItemAndCandidate(
                track = ytTrack,
                canResolveOnDemand = canResolveOnDemand
            )
            ingestEntry(ytItem, listOf(ytCandidate), sourceUrlHint = ytTrack.webpageUrl)
        }

        // Register all merged multi-provider candidates in UnifiedTrackCandidateStore
        val unifiedItems = ArrayList<SearchResultItem>(entries.size)
        for (entry in entries) {
            candidateStore.registerRecord(
                UnifiedTrackRecord(
                    primaryItem = entry.primaryItem,
                    canonicalKey = entry.meta.canonicalBucketKey,
                    candidates = entry.candidates
                )
            )
            unifiedItems.add(entry.primaryItem)
        }

        return MusicApiProviderSearch.rankSearchResultsByPopularity(query, unifiedItems)
    }
}
