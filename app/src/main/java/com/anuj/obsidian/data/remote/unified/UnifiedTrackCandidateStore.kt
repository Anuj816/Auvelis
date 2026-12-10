package com.anuj.obsidian.data.remote.unified

import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo

/**
 * Bounded, thread-safe in-memory store holding multi-provider [ExtractionCandidate]s
 * behind each unified [SearchResultItem] without altering Room/Serializable schemas.
 */
object UnifiedTrackCandidateStore {

    private const val MAX_ENTRIES = 1000

    private val lock = Any()
    private val recordsById = object : LinkedHashMap<String, UnifiedTrackRecord>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, UnifiedTrackRecord>?): Boolean {
            return size > MAX_ENTRIES
        }
    }
    private val canonicalToId = LinkedHashMap<String, String>(128, 0.75f, true)

    fun clear() {
        synchronized(lock) {
            recordsById.clear()
            canonicalToId.clear()
        }
    }

    fun registerRecord(record: UnifiedTrackRecord) {
        synchronized(lock) {
            val sortedCandidates = record.candidates
                .distinctBy { "${it.providerId}|${it.sourceTrackId}|${it.youtubeVideoId}|${it.sourceUrl}|${it.directStreamUrls.firstOrNull().orEmpty()}" }
                .sortedByDescending { it.qualityScore }
            val merged = record.copy(candidates = sortedCandidates)
            recordsById[merged.primaryItem.id] = merged
            if (merged.canonicalKey.isNotBlank()) {
                canonicalToId[merged.canonicalKey] = merged.primaryItem.id
            }
            if (canonicalToId.size > MAX_ENTRIES * 2) {
                val validIds = recordsById.keys.toHashSet()
                canonicalToId.entries.removeAll { it.value !in validIds }
            }
        }
    }

    fun getRecordForItem(item: SearchResultItem): UnifiedTrackRecord? {
        synchronized(lock) {
            recordsById[item.id]?.let { return it }
            val norm = UnifiedTrackNormalizer.normalizeItem(item)
            val idByCanonical = canonicalToId[norm.canonicalBucketKey]
            return if (idByCanonical != null) recordsById[idByCanonical] else null
        }
    }

    fun getCandidatesForItem(item: SearchResultItem): List<ExtractionCandidate> {
        val stored = getRecordForItem(item)?.candidates.orEmpty()
        if (stored.isNotEmpty()) return stored
        return buildDefaultCandidatesFromItem(item)
    }

    fun buildDefaultCandidatesFromItem(item: SearchResultItem): List<ExtractionCandidate> {
        val list = mutableListOf<ExtractionCandidate>()
        val directUrls = item.streamUrl
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && MusicApiService.isSafeFullLengthUrl(it) }
            .distinct()

        val videoId = UnifiedTrackNormalizer.extractYouTubeVideoId(item.id)
            .ifBlank { UnifiedTrackNormalizer.extractYouTubeVideoId(item.streamUrl) }
        val isYt = videoId.isNotBlank() ||
            item.provider.contains("YouTube", true) ||
            item.provider.contains("yt-dlp", true) ||
            item.id.startsWith("yt_") ||
            item.id.startsWith("ytm_")

        if (isYt) {
            val watchUrl = if (videoId.isNotBlank()) "https://www.youtube.com/watch?v=$videoId" else ""
            list.add(
                ExtractionCandidate(
                    providerId = "yt-dlp",
                    providerLabel = "YouTube (yt-dlp)",
                    providerType = ExtractionProviderType.YT_DLP,
                    sourceTrackId = item.id,
                    sourceUrl = watchUrl,
                    youtubeVideoId = videoId,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    coverUrl = item.coverUrl,
                    durationSeconds = item.durationSeconds,
                    releaseYear = item.releaseYear,
                    bitrateKbps = 256,
                    codec = "m4a",
                    isLossless = false,
                    qualityScore = 82.0
                )
            )
        } else if (directUrls.isNotEmpty()) {
            val isSoundCloud = item.provider.contains("SoundCloud", true) || item.id.startsWith("jamendo_")
            list.add(
                ExtractionCandidate(
                    providerId = if (isSoundCloud) "soundcloud" else "jiosaavn",
                    providerLabel = item.provider.ifBlank { "Catalog Stream" },
                    providerType = if (isSoundCloud) ExtractionProviderType.SOUNDCLOUD else ExtractionProviderType.CATALOG_DIRECT,
                    sourceTrackId = item.id,
                    directStreamUrls = directUrls,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    coverUrl = item.coverUrl,
                    isrc = item.isrc,
                    durationSeconds = item.durationSeconds,
                    releaseYear = item.releaseYear,
                    bitrateKbps = 320,
                    codec = "m4a",
                    isLossless = item.bitDepth.contains("24") || item.provider.contains("Lossless", true),
                    qualityScore = if (isSoundCloud) 78.0 else 95.0
                )
            )
        } else {
            val normalizedId = when {
                item.provider.contains("JioSaavn", true) || item.id.startsWith("saavn_") -> "jiosaavn"
                item.provider.contains("SoundCloud", true) || item.id.startsWith("sc_") -> "soundcloud"
                item.provider.contains("Deezer", true) || item.id.startsWith("deezer_") -> "deezer"
                item.provider.contains("Spotify", true) || item.id.startsWith("spotify_") -> "spotify-web"
                else -> "catalog"
            }
            list.add(
                ExtractionCandidate(
                    providerId = normalizedId,
                    providerLabel = item.provider.ifBlank { "Catalog" },
                    providerType = ExtractionProviderType.CATALOG_ON_DEMAND,
                    sourceTrackId = item.id,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    coverUrl = item.coverUrl,
                    isrc = item.isrc,
                    durationSeconds = item.durationSeconds,
                    releaseYear = item.releaseYear,
                    bitrateKbps = 320,
                    codec = "m4a",
                    qualityScore = 72.0
                )
            )
        }
        return list
    }

    fun registerYtDlpTracks(
        tracks: List<YtDlpTrackInfo>,
        enabledIds: Set<String>
    ): List<SearchResultItem> {
        if (tracks.isEmpty()) return emptyList()
        val canResolve = MusicApiService.canResolveStreamsOnDemand(enabledIds)
        val out = ArrayList<SearchResultItem>(tracks.size)
        for (track in tracks) {
            val (item, candidate) = toSearchResultItemAndCandidate(track, canResolve)
            val norm = UnifiedTrackNormalizer.normalizeItem(item, track.webpageUrl)
            registerRecord(
                UnifiedTrackRecord(
                    primaryItem = item,
                    canonicalKey = norm.canonicalBucketKey,
                    candidates = listOf(candidate)
                )
            )
            out.add(item)
        }
        return out
    }

    fun toSearchResultItemAndCandidate(
        track: YtDlpTrackInfo,
        canResolveOnDemand: Boolean
    ): Pair<SearchResultItem, ExtractionCandidate> {
        val (cleanTitle, cleanArtist) = UnifiedTrackNormalizer.cleanYouTubeTitleAndArtist(
            rawTitle = track.title,
            rawChannelOrArtist = track.artist.ifBlank { track.channel }
        )
        val bestFmt = track.bestAudioFormat
        val abr = bestFmt?.abrKbps?.takeIf { it > 0 } ?: 160
        val codecLabel = bestFmt?.ext?.uppercase()?.ifBlank { "M4A" } ?: "M4A"
        val singerId = MusicApiService.generateSingerFingerprint(cleanArtist)
        val watchUrl = track.webpageUrl.ifBlank {
            if (track.videoId.isNotBlank()) "https://www.youtube.com/watch?v=${track.videoId}" else ""
        }
        val cleanThumb = track.thumbnailUrl.ifBlank {
            if (track.videoId.isNotBlank()) "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg" else ""
        }
        val itemId = if (track.videoId.isNotBlank()) "yt_${track.videoId}" else "yt_${watchUrl.hashCode()}"
        val item = SearchResultItem(
            id = itemId,
            title = cleanTitle,
            artist = cleanArtist,
            album = track.album.ifBlank { "YouTube" },
            durationSeconds = track.durationSeconds.coerceAtLeast(0),
            coverUrl = cleanThumb,
            bitDepth = if (canResolveOnDemand) "${abr}kbps $codecLabel" else "",
            sampleRate = if (canResolveOnDemand) "48 kHz" else "",
            provider = "YouTube (yt-dlp)",
            isrc = "",
            releaseYear = track.releaseYear.ifBlank { "" },
            isExplicit = false,
            streamUrl = "",
            artistId = singerId,
            artistIds = listOf(singerId),
            singerMatchScore = 1.0f,
            popularityScore = track.viewCount.coerceAtLeast(0L),
            isMetadataOnly = !canResolveOnDemand
        )
        val candidate = ExtractionCandidate(
            providerId = "yt-dlp",
            providerLabel = "YouTube (yt-dlp)",
            providerType = ExtractionProviderType.YT_DLP,
            sourceTrackId = itemId,
            sourceUrl = watchUrl,
            youtubeVideoId = track.videoId,
            directStreamUrls = bestFmt?.url?.takeIf { it.startsWith("http") }?.let { listOf(it) } ?: emptyList(),
            title = cleanTitle,
            artist = cleanArtist,
            album = item.album,
            coverUrl = cleanThumb,
            durationSeconds = item.durationSeconds,
            releaseYear = item.releaseYear,
            bitrateKbps = abr,
            codec = codecLabel.lowercase(),
            isLossless = false,
            qualityScore = (75.0 + (abr / 40.0).coerceAtMost(12.0)),
            ytDlpInfo = track
        )
        return item to candidate
    }
}
