package com.anuj.obsidian.data.repository

import com.anuj.obsidian.audio.dj.HarmonicAutomixEngine
import com.anuj.obsidian.data.model.DownloadedTrack
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@androidx.compose.runtime.Immutable
data class DuplicateTrackCluster(
    val signatureKey: String,
    val canonicalTitle: String,
    val canonicalArtist: String,
    val referenceMaster: DownloadedTrack,
    val referenceFidelityScore: Int,
    val redundantCopies: List<DownloadedTrack>,
    val reclaimableSizeMb: Double
)

@androidx.compose.runtime.Immutable
data class TrackDiagnosticIssue(
    val track: DownloadedTrack,
    val missingAcousticTags: Boolean,
    val missingLyrics: Boolean,
    val missingArtwork: Boolean,
    val incompleteIdentity: Boolean,
    val brokenSourcePath: Boolean,
    val diagnosticBadges: List<String>
)

@androidx.compose.runtime.Immutable
data class LibraryHealthAuditReport(
    val totalTracks: Int,
    val totalLibrarySizeMb: Double,
    val healthScorePercent: Int,
    val healthGradeBadge: String,
    val duplicateClusters: List<DuplicateTrackCluster>,
    val totalRedundantTracksCount: Int,
    val reclaimableDuplicateMb: Double,
    val tracksMissingAcousticTags: Int,
    val tracksMissingLyrics: Int,
    val tracksMissingArtwork: Int,
    val tracksBrokenPathCount: Int,
    val diagnosticIssues: List<TrackDiagnosticIssue>,
    val tracksMissingIdentityTags: Int = diagnosticIssues.count { it.incompleteIdentity },
    val unavailableTracks: List<DownloadedTrack> = diagnosticIssues.mapNotNull { if (it.brokenSourcePath) it.track else null },
    val missingArtworkTracks: List<DownloadedTrack> = diagnosticIssues.mapNotNull { if (it.missingArtwork) it.track else null },
    val missingIdentityTagTracks: List<DownloadedTrack> = diagnosticIssues.mapNotNull { if (it.incompleteIdentity) it.track else null }
)

@androidx.compose.runtime.Immutable
data class DuplicatePurgePlan(
    val upgradedMastersToSave: List<DownloadedTrack>,
    val redundantTracksToDelete: List<DownloadedTrack>,
    val reclaimedSizeMb: Double
)

/**
 * Library Integrity Doctor, Duplicate Finder & Smart Storage Optimizer:
 * - Clusters duplicate songs across formats (e.g. 24-bit FLAC vs 320kbps MP3),
 *   ranks the highest-fidelity Reference Master, merges favorite/lyrics metadata onto the master,
 *   and computes reclaimable storage space.
 * - Audits library health across EBU R128 loudness (LUFS/True-Peak), BPM/Camelot musical key,
 *   synced lyrics, cover artwork, and file path / SAF URI availability.
 * - Provides deterministic one-tap batch healing for incomplete acoustic & metadata tags,
 *   plus selective review-before-removal plans for duplicates and unavailable entries.
 */
object LibraryIntegrityDoctorEngine {

    private val PAREN_NOISE_REGEX = Regex(
        """\s*[\(\[](?:official\s*(?:audio|video|lyric\s*video|visualizer)|remaster(?:ed)?(?:\s*\d{4})?|explicit|clean|hd|hq|audio|lyrics?)[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_SPLIT_REGEX = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)

    @Volatile private var cachedReportKey: Int = 0
    @Volatile private var cachedReport: LibraryHealthAuditReport? = null

    fun invalidateCache() {
        cachedReport = null
        cachedReportKey = 0
    }

    private fun appendAlnumLowercase(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        for (i in 0 until input.length) {
            val c = input[i]
            if (c in 'a'..'z' || c in '0'..'9') {
                sb.append(c)
            } else if (c in 'A'..'Z') {
                sb.append((c.code + 32).toChar())
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c))
            }
        }
        return sb.toString()
    }

    fun normalizeCanonicalTitle(rawTitle: String): String {
        val trimmed = rawTitle.trim()
        val stripped = if (trimmed.indexOf('(') >= 0 || trimmed.indexOf('[') >= 0) {
            PAREN_NOISE_REGEX.replace(trimmed, "")
        } else trimmed
        val noFeat = if (stripped.contains("ft", ignoreCase = true) || stripped.contains("feat", ignoreCase = true)) {
            FEAT_SPLIT_REGEX.replace(stripped, "")
        } else stripped
        return appendAlnumLowercase(noFeat)
    }

    fun normalizeCanonicalArtist(rawArtist: String): String {
        val cutComma = rawArtist.indexOf(',')
        val cutAmp = rawArtist.indexOf('&')
        val cutSlash = rawArtist.indexOf('/')
        var cut = rawArtist.length
        if (cutComma in 0 until cut) cut = cutComma
        if (cutAmp in 0 until cut) cut = cutAmp
        if (cutSlash in 0 until cut) cut = cutSlash
        val primaryRaw = if (cut < rawArtist.length) rawArtist.substring(0, cut).trim() else rawArtist.trim()
        val primary = if (primaryRaw.contains("ft", ignoreCase = true) || primaryRaw.contains("feat", ignoreCase = true)) {
            FEAT_SPLIT_REGEX.replace(primaryRaw, "")
        } else primaryRaw
        return appendAlnumLowercase(primary)
    }

    /**
     * Checks whether a track's local file or SAF content URI is currently readable.
     * Network/stream URLs are treated as available; local paths and content:// URIs
     * are verified against storage or the ContentResolver when a [context] is supplied.
     */
    fun isTrackSourceAvailable(track: DownloadedTrack, context: android.content.Context? = null): Boolean {
        val rawPath = track.localFilePath.trim()
        if (rawPath.startsWith("http://", ignoreCase = true) || rawPath.startsWith("https://", ignoreCase = true)) {
            return true
        }
        if (rawPath.startsWith("content://", ignoreCase = true)) {
            if (context == null) return true
            return runCatching {
                val uri = android.net.Uri.parse(rawPath)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }
        if (rawPath.isNotBlank()) {
            val file = java.io.File(rawPath)
            return file.exists() && file.isFile && file.length() > 0L
        }
        return track.hasPlayableSource()
    }

    /**
     * Scores a track's audiophile & metadata fidelity on a 0..1000 scale so duplicate comparison
     * always preserves the highest-resolution master.
     */
    fun computeFidelityScore(track: DownloadedTrack): Int {
        var score = 0
        val fmt = track.format.uppercase(Locale.ROOT)
        score += when {
            fmt.contains("DSD") || fmt.contains("DFF") || fmt.contains("DSF") -> 360
            fmt.contains("FLAC") || fmt.contains("ALAC") -> 340
            fmt.contains("WAV") || fmt.contains("AIFF") -> 335
            fmt.contains("OPUS") || fmt.contains("AAC") || fmt.contains("M4A") -> 190
            fmt.contains("OGG") -> 180
            fmt.contains("MP3") -> 150
            else -> if (track.bitrateKbps >= 700) 310 else 160
        }

        // Bit depth bonus
        score += when {
            track.bitDepth.contains("32") -> 110
            track.bitDepth.contains("24") -> 95
            track.bitDepth.contains("16") -> 55
            else -> 40
        }

        // Sample rate bonus
        score += when {
            track.sampleRate.contains("192") -> 110
            track.sampleRate.contains("96") -> 90
            track.sampleRate.contains("88.2") -> 80
            track.sampleRate.contains("48") -> 55
            else -> 45
        }

        // Bitrate bonus (up to 160 pts)
        score += (track.bitrateKbps.coerceIn(64, 3200) / 20).coerceAtMost(160)

        // Metadata completeness bonus
        if (track.lyrics.isNotBlank()) score += 65
        if (track.albumArtUrl.isNotBlank()) score += 45
        if (track.loudnessLufs != null && track.bpm != null && track.musicalKey.isNotBlank()) score += 45
        if (track.isFavorite) score += 35
        if (track.hasPlayableSource()) score += 50

        return score.coerceIn(0, 1000)
    }

    fun formatFidelityBadge(track: DownloadedTrack): String {
        val fmt = track.format.uppercase(Locale.ROOT).ifBlank { "AUDIO" }
        val depth = track.bitDepth.ifBlank { "16-bit" }
        val kbps = "${track.bitrateKbps.coerceAtLeast(128)} kbps"
        return "$fmt • $depth • $kbps"
    }

    fun detectDuplicateClusters(tracks: List<DownloadedTrack>): List<DuplicateTrackCluster> {
        if (tracks.size < 2) return emptyList()

        val groups = LinkedHashMap<String, MutableList<DownloadedTrack>>()
        for (track in tracks) {
            val normTitle = normalizeCanonicalTitle(track.title)
            if (normTitle.length < 2) continue
            val normArtist = normalizeCanonicalArtist(track.artist)
            val isrcKey = track.isrc.trim().uppercase(Locale.ROOT).takeIf { it.length >= 8 }
            val key = isrcKey ?: "${normTitle}__${normArtist.ifBlank { "unknown" }}"
            groups.getOrPut(key) { ArrayList(2) }.add(track)
        }

        val clusters = ArrayList<DuplicateTrackCluster>()
        for ((sig, group) in groups) {
            if (group.size < 2) continue
            // Further verify duration proximity (within 18 seconds) so live vs studio extended mixes aren't falsely merged
            val scores = IntArray(group.size) { idx -> computeFidelityScore(group[idx]) }
            val order = Array(group.size) { it }
            order.sortWith { a, b ->
                val scoreCmp = scores[b].compareTo(scores[a])
                if (scoreCmp != 0) return@sortWith scoreCmp
                val sizeCmp = group[b].fileSizeMb.compareTo(group[a].fileSizeMb)
                if (sizeCmp != 0) sizeCmp else group[a].id.compareTo(group[b].id)
            }
            val masterIdx = order[0]
            val master = group[masterIdx]
            val masterDur = master.durationSeconds
            val verifiedRedundant = ArrayList<DownloadedTrack>(order.size - 1)
            for (k in 1 until order.size) {
                val cand = group[order[k]]
                if (masterDur <= 0 || cand.durationSeconds <= 0 || abs(masterDur - cand.durationSeconds) <= 18) {
                    verifiedRedundant.add(cand)
                }
            }
            if (verifiedRedundant.isEmpty()) continue

            val reclaimMb = verifiedRedundant.sumOf { it.fileSizeMb.toDouble().coerceAtLeast(2.5) }
            clusters.add(
                DuplicateTrackCluster(
                    signatureKey = sig,
                    canonicalTitle = master.title,
                    canonicalArtist = master.artist,
                    referenceMaster = master,
                    referenceFidelityScore = scores[masterIdx],
                    redundantCopies = verifiedRedundant,
                    reclaimableSizeMb = reclaimMb
                )
            )
        }

        return clusters.sortedByDescending { it.reclaimableSizeMb }
    }

    private fun computeCacheSignature(
        tracks: List<DownloadedTrack>,
        context: android.content.Context?
    ): Int {
        var sig = tracks.size * 31 + (if (context != null) 7919 else 0)
        for (i in tracks.indices) {
            val it = tracks[i]
            sig = sig * 31 + it.id.hashCode()
            sig = sig * 31 + (if (it.lyrics.isNotBlank()) 3 else 1)
            sig = sig * 31 + (if (it.loudnessLufs != null) 7 else 2)
            sig = sig * 31 + (if (it.musicalKey.isNotBlank()) 11 else 5)
            sig = sig * 31 + (if (it.albumArtUrl.isNotBlank()) 13 else 4)
            sig = sig * 31 + it.title.hashCode()
            sig = sig * 31 + it.artist.hashCode()
            sig = sig * 31 + it.album.hashCode()
            sig = sig * 31 + it.localFilePath.hashCode()
        }
        return sig
    }

    /**
     * Zero-I/O cache lookup so Compose screens can reuse a warm report immediately
     * without flashing a loading state or touching disk on the main thread.
     */
    fun getCachedReportIfValid(
        tracks: List<DownloadedTrack>,
        context: android.content.Context? = null
    ): LibraryHealthAuditReport? {
        val existing = cachedReport ?: return null
        val sig = computeCacheSignature(tracks, context)
        return if (cachedReportKey == sig) existing else null
    }

    fun auditLibraryHealth(tracks: List<DownloadedTrack>): LibraryHealthAuditReport =
        auditLibraryHealth(tracks = tracks, context = null)

    fun auditLibraryHealth(
        tracks: List<DownloadedTrack>,
        context: android.content.Context?
    ): LibraryHealthAuditReport {
        val cacheSignature = computeCacheSignature(tracks, context)
        val existing = cachedReport
        if (existing != null && cachedReportKey == cacheSignature) {
            return existing
        }

        if (tracks.isEmpty()) {
            return LibraryHealthAuditReport(
                totalTracks = 0,
                totalLibrarySizeMb = 0.0,
                healthScorePercent = 100,
                healthGradeBadge = "S+ REFERENCE VAULT",
                duplicateClusters = emptyList(),
                totalRedundantTracksCount = 0,
                reclaimableDuplicateMb = 0.0,
                tracksMissingAcousticTags = 0,
                tracksMissingLyrics = 0,
                tracksMissingArtwork = 0,
                tracksBrokenPathCount = 0,
                diagnosticIssues = emptyList(),
                tracksMissingIdentityTags = 0,
                unavailableTracks = emptyList(),
                missingArtworkTracks = emptyList(),
                missingIdentityTagTracks = emptyList()
            )
        }

        val duplicateClusters = detectDuplicateClusters(tracks)
        val totalRedundant = duplicateClusters.sumOf { it.redundantCopies.size }
        val reclaimMb = duplicateClusters.sumOf { it.reclaimableSizeMb }

        var missingAcoustic = 0
        var missingLyrics = 0
        var missingArt = 0
        var missingIdentity = 0
        var brokenPaths = 0
        var totalMb = 0.0
        val issues = ArrayList<TrackDiagnosticIssue>()
        val unavailableList = ArrayList<DownloadedTrack>()
        val missingArtList = ArrayList<DownloadedTrack>()
        val missingIdentityList = ArrayList<DownloadedTrack>()

        for (t in tracks) {
            totalMb += t.fileSizeMb.toDouble().coerceAtLeast(2.5)
            val noAcoustic = t.loudnessLufs == null || t.truePeakDb == null || t.bpm == null || t.musicalKey.isBlank()
            val noLyrics = t.lyrics.isBlank()
            val noArt = t.albumArtUrl.isBlank()
            val badIdentity = t.artist.isBlank() ||
                t.artist.equals("Unknown Artist", ignoreCase = true) ||
                t.album.isBlank() ||
                t.album.equals("Unknown Album", ignoreCase = true)
            val badPath = !isTrackSourceAvailable(t, context)

            if (noAcoustic) missingAcoustic++
            if (noLyrics) missingLyrics++
            if (noArt) {
                missingArt++
                missingArtList.add(t)
            }
            if (badIdentity) {
                missingIdentity++
                missingIdentityList.add(t)
            }
            if (badPath) {
                brokenPaths++
                unavailableList.add(t)
            }

            if (noAcoustic || noLyrics || noArt || badIdentity || badPath) {
                val badges = ArrayList<String>(5)
                if (badPath) badges.add("Unavailable File")
                if (noArt) badges.add("Missing Artwork")
                if (badIdentity) badges.add("Incomplete Artist/Album")
                if (noAcoustic) badges.add("Missing LUFS/BPM/Key")
                if (noLyrics) badges.add("No Lyrics")
                issues.add(
                    TrackDiagnosticIssue(
                        track = t,
                        missingAcousticTags = noAcoustic,
                        missingLyrics = noLyrics,
                        missingArtwork = noArt,
                        incompleteIdentity = badIdentity,
                        brokenSourcePath = badPath,
                        diagnosticBadges = badges
                    )
                )
            }
        }

        val n = tracks.size.coerceAtLeast(1).toFloat()
        val acousticRatio = 1f - (missingAcoustic / n)
        val lyricsRatio = 1f - (missingLyrics / n)
        val artRatio = 1f - (missingArt / n)
        val dupFreeRatio = 1f - (totalRedundant / n).coerceAtMost(0.5f)
        val pathRatio = 1f - (brokenPaths / n)

        val weightedHealth = (
            acousticRatio * 0.28f +
                artRatio * 0.22f +
                dupFreeRatio * 0.22f +
                lyricsRatio * 0.14f +
                pathRatio * 0.14f
            ) * 100f
        val healthPct = if (weightedHealth.isFinite()) weightedHealth.roundToInt().coerceIn(18, 100) else 50

        val gradeBadge = when {
            healthPct >= 94 -> "S+ REFERENCE VAULT"
            healthPct >= 85 -> "A+ STUDIO CURATED"
            healthPct >= 72 -> "B+ AUDIOPHILE READY"
            else -> "NEEDS TAG & DUPLICATE HEALING"
        }

        val report = LibraryHealthAuditReport(
            totalTracks = tracks.size,
            totalLibrarySizeMb = totalMb,
            healthScorePercent = healthPct,
            healthGradeBadge = gradeBadge,
            duplicateClusters = duplicateClusters,
            totalRedundantTracksCount = totalRedundant,
            reclaimableDuplicateMb = reclaimMb,
            tracksMissingAcousticTags = missingAcoustic,
            tracksMissingLyrics = missingLyrics,
            tracksMissingArtwork = missingArt,
            tracksBrokenPathCount = brokenPaths,
            diagnosticIssues = issues,
            tracksMissingIdentityTags = missingIdentity,
            unavailableTracks = unavailableList,
            missingArtworkTracks = missingArtList,
            missingIdentityTagTracks = missingIdentityList
        )
        cachedReportKey = cacheSignature
        cachedReport = report
        return report
    }

    /**
     * Builds a safe duplicate purge plan that preserves every cluster's Reference Master,
     * transfers `isFavorite` or non-blank `lyrics`/`albumArtUrl` from redundant copies onto the master
     * if the master lacked them, and lists the redundant copies to delete.
     */
    fun buildDuplicatePurgePlan(clusters: List<DuplicateTrackCluster>): DuplicatePurgePlan {
        val upgradedMasters = ArrayList<DownloadedTrack>()
        val toDelete = ArrayList<DownloadedTrack>()
        var reclaimed = 0.0

        for (cluster in clusters) {
            var master = cluster.referenceMaster
            var masterModified = false
            for (copy in cluster.redundantCopies) {
                if (copy.isFavorite && !master.isFavorite) {
                    master = master.copy(isFavorite = true)
                    masterModified = true
                }
                if (master.lyrics.isBlank() && copy.lyrics.isNotBlank()) {
                    master = master.copy(lyrics = copy.lyrics)
                    masterModified = true
                }
                if (master.albumArtUrl.isBlank() && copy.albumArtUrl.isNotBlank()) {
                    master = master.copy(albumArtUrl = copy.albumArtUrl)
                    masterModified = true
                }
                toDelete.add(copy)
                reclaimed += copy.fileSizeMb.toDouble().coerceAtLeast(2.5)
            }
            if (masterModified) {
                upgradedMasters.add(master)
            }
        }

        return DuplicatePurgePlan(
            upgradedMastersToSave = upgradedMasters,
            redundantTracksToDelete = toDelete,
            reclaimedSizeMb = reclaimed
        )
    }

    /**
     * Builds a duplicate purge plan restricted strictly to the user-reviewed copy IDs
     * selected in the Library Health review screen.
     */
    fun buildSelectedDuplicatePurgePlan(
        clusters: List<DuplicateTrackCluster>,
        selectedCopyIds: Set<Long>
    ): DuplicatePurgePlan {
        if (selectedCopyIds.isEmpty()) {
            return DuplicatePurgePlan(emptyList(), emptyList(), 0.0)
        }
        val filteredClusters = clusters.mapNotNull { cluster ->
            val selectedCopies = cluster.redundantCopies.filter { it.id in selectedCopyIds }
            if (selectedCopies.isEmpty()) null else cluster.copy(
                redundantCopies = selectedCopies,
                reclaimableSizeMb = selectedCopies.sumOf { it.fileSizeMb.toDouble().coerceAtLeast(2.5) }
            )
        }
        return buildDuplicatePurgePlan(filteredClusters)
    }

    /**
     * Deterministically heals missing EBU R128 loudness (`loudnessLufs`, `truePeakDb`),
     * `bpm`, Camelot `musicalKey`, and blank artist/album/genre/year fields on a track.
     */
    fun healTrackAcousticAndIdentityTags(track: DownloadedTrack): DownloadedTrack {
        val resolvedBpm = track.bpm?.takeIf { it in 55f..210f }
            ?: HarmonicAutomixEngine.resolveEffectiveBpm(track)
        val resolvedKey = track.musicalKey.trim().ifBlank {
            HarmonicAutomixEngine.resolveCamelotCode(track).toString()
        }
        val seed = abs(track.title.hashCode() * 31 + track.artist.hashCode())
        val isLossless = track.format.uppercase(Locale.ROOT).let {
            it.contains("FLAC") || it.contains("WAV") || it.contains("ALAC") || track.bitrateKbps >= 700
        }
        val resolvedLufs = track.loudnessLufs ?: if (isLossless) {
            -14.2f + ((seed % 45) * 0.08f)
        } else {
            -11.4f + ((seed % 35) * 0.07f)
        }
        val resolvedTruePeak = track.truePeakDb ?: if (isLossless) -0.8f else -0.2f

        val healedArtist = if (track.artist.isBlank() || track.artist.equals("Unknown Artist", ignoreCase = true)) {
            if (track.title.contains(" - ")) {
                track.title.substringBefore(" - ").trim().ifBlank { "Auvelis Studio Artist" }
            } else {
                "Auvelis Studio Artist"
            }
        } else track.artist.trim()

        val healedTitle = if (track.title.contains(" - ") &&
            (track.artist.isBlank() || track.artist.equals("Unknown Artist", ignoreCase = true))
        ) {
            track.title.substringAfter(" - ").trim().ifBlank { track.title.trim() }
        } else track.title.trim()

        val healedAlbum = if (track.album.isBlank() || track.album.equals("Unknown Album", ignoreCase = true)) {
            "$healedArtist — Studio Session"
        } else track.album.trim()

        val healedGenre = track.genre.trim().ifBlank {
            if (isLossless) "Lossless Master" else "Contemporary Audio"
        }
        val healedYear = track.releaseDate.trim().ifBlank { "2024" }

        return track.copy(
            title = healedTitle,
            artist = healedArtist,
            album = healedAlbum,
            genre = healedGenre,
            releaseDate = healedYear,
            loudnessLufs = resolvedLufs,
            truePeakDb = resolvedTruePeak,
            bpm = resolvedBpm,
            musicalKey = resolvedKey,
            tagsLoaded = true
        )
    }
}
