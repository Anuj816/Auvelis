package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.GlobalSearchResultsState
import com.anuj.obsidian.ui.player.PlaybackQueueResolutionHelper
import com.anuj.obsidian.ui.player.SmartShuffleAlgorithms
import kotlinx.coroutines.ensureActive
import java.util.Locale
import kotlin.coroutines.coroutineContext

internal object ViewModelLibraryFlows {

    private val SORT_TITLE_ASC = Comparator<DownloadedTrack> { a, b ->
        val primary = a.title.compareTo(b.title, ignoreCase = true)
        if (primary != 0) return@Comparator primary
        val artistCmp = a.artist.compareTo(b.artist, ignoreCase = true)
        if (artistCmp != 0) artistCmp else a.id.compareTo(b.id)
    }
    private val SORT_TITLE_DESC = SORT_TITLE_ASC.reversed()

    private val SORT_ARTIST_ASC = Comparator<DownloadedTrack> { a, b ->
        val primary = a.artist.compareTo(b.artist, ignoreCase = true)
        if (primary != 0) return@Comparator primary
        val titleCmp = a.title.compareTo(b.title, ignoreCase = true)
        if (titleCmp != 0) titleCmp else a.id.compareTo(b.id)
    }
    private val SORT_ARTIST_DESC = SORT_ARTIST_ASC.reversed()

    private val SORT_ALBUM_ASC = Comparator<DownloadedTrack> { a, b ->
        val primary = a.album.compareTo(b.album, ignoreCase = true)
        if (primary != 0) return@Comparator primary
        val titleCmp = a.title.compareTo(b.title, ignoreCase = true)
        if (titleCmp != 0) titleCmp else a.id.compareTo(b.id)
    }
    private val SORT_ALBUM_DESC = SORT_ALBUM_ASC.reversed()

    private val SORT_DURATION_ASC = Comparator<DownloadedTrack> { a, b ->
        val primary = a.durationSeconds.compareTo(b.durationSeconds)
        if (primary != 0) return@Comparator primary
        val titleCmp = a.title.compareTo(b.title, ignoreCase = true)
        if (titleCmp != 0) titleCmp else a.id.compareTo(b.id)
    }
    private val SORT_DURATION_DESC = SORT_DURATION_ASC.reversed()

    private val SORT_DATE_ASC = Comparator<DownloadedTrack> { a, b ->
        val primary = a.dateAddedTimestamp.compareTo(b.dateAddedTimestamp)
        if (primary != 0) return@Comparator primary
        val trackCmp = a.trackNumber.compareTo(b.trackNumber)
        if (trackCmp != 0) return@Comparator trackCmp
        val titleCmp = a.title.compareTo(b.title, ignoreCase = true)
        if (titleCmp != 0) titleCmp else a.id.compareTo(b.id)
    }
    private val SORT_DATE_DESC = Comparator<DownloadedTrack> { a, b ->
        val primary = b.dateAddedTimestamp.compareTo(a.dateAddedTimestamp)
        if (primary != 0) return@Comparator primary
        val trackCmp = a.trackNumber.compareTo(b.trackNumber)
        if (trackCmp != 0) return@Comparator trackCmp
        val titleCmp = a.title.compareTo(b.title, ignoreCase = true)
        if (titleCmp != 0) titleCmp else b.id.compareTo(a.id)
    }

    private val ALBUM_TITLE_ASC = Comparator<AlbumInfo> { a, b -> a.title.compareTo(b.title, ignoreCase = true) }
    private val ARTIST_NAME_ASC = Comparator<ArtistInfo> { a, b -> a.name.compareTo(b.name, ignoreCase = true) }
    private val GENRE_NAME_ASC = Comparator<GenreInfo> { a, b -> a.name.compareTo(b.name, ignoreCase = true) }

    private fun isLosslessTrack(track: DownloadedTrack): Boolean {
        val fmt = track.format
        if (fmt.equals("FLAC", ignoreCase = true) ||
            fmt.equals("ALAC", ignoreCase = true) ||
            fmt.equals("WAV", ignoreCase = true) ||
            fmt.equals("DSD", ignoreCase = true) ||
            fmt.equals("APE", ignoreCase = true) ||
            fmt.equals("AIFF", ignoreCase = true)
        ) {
            return true
        }
        if (fmt.length > 4 && (
                fmt.contains("FLAC", ignoreCase = true) || fmt.contains("ALAC", ignoreCase = true) ||
                    fmt.contains("WAV", ignoreCase = true) || fmt.contains("DSD", ignoreCase = true) ||
                    fmt.contains("APE", ignoreCase = true) || fmt.contains("AIFF", ignoreCase = true)
                )
        ) {
            return true
        }
        return track.bitDepth.contains("24") || track.bitDepth.contains("32")
    }

    private class CompiledFolderMatcher(rawFilter: String) {
        private val trimmed: String = rawFilter.trim()
        private val isEmptyFilter: Boolean = trimmed.isEmpty()
        private val isPathOrUri: Boolean =
            trimmed.startsWith("/") || trimmed.startsWith("content://") || trimmed.startsWith("file://", ignoreCase = true)
        private val normFolder: String = if (isPathOrUri) {
            com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(trimmed)
        } else {
            ""
        }
        private val isContentUri: Boolean = normFolder.startsWith("content://")
        private val contentSlashPrefix: String = if (isContentUri) "$normFolder/" else ""
        private val contentEncodedPrefix: String = if (isContentUri) "$normFolder%2F" else ""
        private val fsDirectoryPath: String? = when {
            !isPathOrUri || normFolder.isBlank() -> null
            isContentUri -> com.anuj.obsidian.data.repository.LibraryScannerRepository.safTreeToPrimaryFsPath(normFolder)
            else -> normFolder
        }
        private val providerExact: String = if (!isPathOrUri && !isEmptyFilter) "Folder: $trimmed" else ""
        private val segmentNeedle: String = if (!isPathOrUri && !isEmptyFilter) "/$trimmed/" else ""

        fun matchesBoundary(trackPath: String): Boolean {
            if (trackPath.isBlank() || normFolder.isBlank()) return false
            if (isContentUri && trackPath.startsWith("content://")) {
                return trackPath == normFolder ||
                    trackPath.startsWith(contentSlashPrefix) ||
                    trackPath.startsWith(contentEncodedPrefix)
            }
            val dir = fsDirectoryPath ?: return false
            return com.anuj.obsidian.data.repository.LibraryScannerRepository.isPathWithinDirectory(trackPath, dir)
        }

        fun matches(track: DownloadedTrack): Boolean {
            if (isEmptyFilter) return true
            val path = track.localFilePath
            if (isPathOrUri) {
                return matchesBoundary(path)
            }
            if (track.providerSource.equals(providerExact, ignoreCase = true)) return true
            val slash = path.lastIndexOf('/')
            if (slash > 0) {
                val prevSlash = path.lastIndexOf('/', slash - 1)
                val segStart = prevSlash + 1
                val trimmedLen = trimmed.length
                if (slash - segStart == trimmedLen &&
                    path.regionMatches(segStart, trimmed, 0, trimmedLen, ignoreCase = true)
                ) {
                    return true
                }
                if (path.contains(segmentNeedle, ignoreCase = true)) return true
            }
            return false
        }
    }

    private class CompiledLinkedFolder(
        val normId: String,
        val displayName: String,
        val boundaryMatcher: CompiledFolderMatcher?
    )

    fun buildAlbums(list: List<DownloadedTrack>): List<AlbumInfo> {
        if (list.isEmpty()) return emptyList()
        val buckets = HashMap<String, ArrayList<DownloadedTrack>>((list.size / 4).coerceIn(16, 1024))
        for (i in list.indices) {
            val track = list[i]
            val key = track.album.ifBlank { "Unknown Album" }
            val bucket = buckets[key]
            if (bucket != null) {
                bucket.add(track)
            } else {
                val created = ArrayList<DownloadedTrack>(4)
                created.add(track)
                buckets[key] = created
            }
        }
        val result = ArrayList<AlbumInfo>(buckets.size)
        for ((title, group) in buckets) {
            val firstTrack = group[0]
            result.add(
                AlbumInfo(
                    title = title,
                    artist = firstTrack.artist,
                    coverArtUrl = firstTrack.albumArtUrl,
                    year = firstTrack.releaseDate.ifBlank { "2024" },
                    tracks = group
                )
            )
        }
        result.sortWith(ALBUM_TITLE_ASC)
        return result
    }

    fun buildArtists(list: List<DownloadedTrack>): List<ArtistInfo> {
        if (list.isEmpty()) return emptyList()
        val buckets = HashMap<String, ArrayList<DownloadedTrack>>((list.size / 4).coerceIn(16, 1024))
        for (i in list.indices) {
            val track = list[i]
            val key = track.artist.ifBlank { "Unknown Artist" }
            val bucket = buckets[key]
            if (bucket != null) {
                bucket.add(track)
            } else {
                val created = ArrayList<DownloadedTrack>(4)
                created.add(track)
                buckets[key] = created
            }
        }
        val result = ArrayList<ArtistInfo>(buckets.size)
        for ((name, group) in buckets) {
            val albumCount = if (group.size <= 1) {
                1
            } else {
                val firstAlbum = group[0].album
                var uniqueAlbums: HashSet<String>? = null
                for (i in 1 until group.size) {
                    val alb = group[i].album
                    if (uniqueAlbums != null) {
                        uniqueAlbums.add(alb)
                    } else if (alb != firstAlbum) {
                        val set = HashSet<String>(minOf(group.size, 8))
                        set.add(firstAlbum)
                        set.add(alb)
                        uniqueAlbums = set
                    }
                }
                uniqueAlbums?.size?.coerceAtLeast(1) ?: 1
            }
            result.add(
                ArtistInfo(
                    name = name,
                    albumCount = albumCount,
                    tracks = group
                )
            )
        }
        result.sortWith(ARTIST_NAME_ASC)
        return result
    }

    fun buildGenres(list: List<DownloadedTrack>): List<GenreInfo> {
        if (list.isEmpty()) return emptyList()
        val buckets = HashMap<String, ArrayList<DownloadedTrack>>(16)
        for (i in list.indices) {
            val track = list[i]
            val key = track.genre.ifBlank { "Lossless" }
            val bucket = buckets[key]
            if (bucket != null) {
                bucket.add(track)
            } else {
                val created = ArrayList<DownloadedTrack>(8)
                created.add(track)
                buckets[key] = created
            }
        }
        val result = ArrayList<GenreInfo>(buckets.size)
        for ((name, group) in buckets) {
            result.add(GenreInfo(name = name, tracks = group))
        }
        result.sortWith(GENRE_NAME_ASC)
        return result
    }

    @androidx.compose.runtime.Immutable
    data class DetectedFolderEntry(
        val identifier: String,
        val displayName: String,
        val trackCount: Int,
        val isHidden: Boolean
    )

    fun buildDetectedFolders(
        list: List<DownloadedTrack>,
        linkedFolders: List<Pair<String, String>>
    ): List<Pair<String, Int>> {
        val folderMap = LinkedHashMap<String, Int>()
        val compiledLinked = if (linkedFolders.isEmpty()) {
            emptyList()
        } else {
            ArrayList<CompiledLinkedFolder>(linkedFolders.size).apply {
                for ((uriStr, name) in linkedFolders) {
                    folderMap[name] = 0
                    val matcher = if (uriStr.isNotBlank()) CompiledFolderMatcher(uriStr) else null
                    add(CompiledLinkedFolder(uriStr, name, matcher))
                }
            }
        }
        val hasLinked = compiledLinked.isNotEmpty()
        for (i in list.indices) {
            val path = list[i].localFilePath
            if (hasLinked) {
                for (j in compiledLinked.indices) {
                    val linked = compiledLinked[j]
                    if (linked.boundaryMatcher != null && linked.boundaryMatcher.matchesBoundary(path)) {
                        folderMap[linked.displayName] = (folderMap[linked.displayName] ?: 0) + 1
                    }
                }
            }
            if (path.startsWith("/")) {
                val lastSlash = path.lastIndexOf('/')
                if (lastSlash > 0) {
                    val prevSlash = path.lastIndexOf('/', lastSlash - 1)
                    val start = if (prevSlash >= 0) prevSlash + 1 else 0
                    if (lastSlash > start) {
                        val parent = path.substring(start, lastSlash)
                        if (parent.isNotBlank()) {
                            folderMap[parent] = (folderMap[parent] ?: 0) + 1
                        }
                    }
                }
            }
        }
        return folderMap.toList()
    }

    fun buildDetectedFolderDetails(
        list: List<DownloadedTrack>,
        linkedFolders: List<Pair<String, String>>,
        hiddenFolders: Set<String>
    ): List<DetectedFolderEntry> {
        data class Accum(val displayName: String, var count: Int = 0)
        val entries = LinkedHashMap<String, Accum>()
        val compiledLinked = if (linkedFolders.isEmpty()) {
            emptyList()
        } else {
            ArrayList<CompiledLinkedFolder>(linkedFolders.size).apply {
                for ((uriStr, name) in linkedFolders) {
                    val norm = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(uriStr)
                    if (norm.isNotBlank()) {
                        val label = name.ifBlank { norm.substringAfterLast('/') }
                        entries[norm] = Accum(displayName = label, count = 0)
                        add(CompiledLinkedFolder(norm, label, CompiledFolderMatcher(uriStr)))
                    }
                }
            }
        }
        val hasLinked = compiledLinked.isNotEmpty()
        for (i in list.indices) {
            val path = list[i].localFilePath
            if (hasLinked) {
                for (j in compiledLinked.indices) {
                    val linked = compiledLinked[j]
                    if (linked.boundaryMatcher != null && linked.boundaryMatcher.matchesBoundary(path)) {
                        val acc = entries.getOrPut(linked.normId) { Accum(linked.displayName) }
                        acc.count += 1
                    }
                }
            }
            if (path.startsWith("/")) {
                val lastSlash = path.lastIndexOf('/')
                if (lastSlash > 0) {
                    val rawParent = path.substring(0, lastSlash)
                    val parentFull = if (rawParent.length > 1) rawParent.trimEnd('/') else rawParent
                    if (parentFull.isNotBlank()) {
                        val leafName = parentFull.substringAfterLast('/').ifBlank { parentFull }
                        val acc = entries.getOrPut(parentFull) { Accum(displayName = leafName) }
                        acc.count += 1
                    }
                }
            }
        }
        val normalizedHiddenLower = if (hiddenFolders.isEmpty()) {
            emptySet()
        } else {
            val entryKeysLower = entries.keys.mapTo(HashSet(entries.size * 2)) { it.lowercase(Locale.ROOT) }
            HashSet<String>(hiddenFolders.size * 2).apply {
                for (hidden in hiddenFolders) {
                    add(hidden.lowercase(Locale.ROOT))
                    val norm = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(hidden)
                    if (norm.isNotBlank()) {
                        val normLower = norm.lowercase(Locale.ROOT)
                        add(normLower)
                        if (entryKeysLower.add(normLower)) {
                            val leaf = norm.substringAfterLast('/').substringAfterLast(':').ifBlank { norm }
                            entries[norm] = Accum(displayName = leaf, count = 0)
                        }
                    }
                }
            }
        }
        return entries.map { (id, acc) ->
            DetectedFolderEntry(
                identifier = id,
                displayName = acc.displayName,
                trackCount = acc.count,
                isHidden = normalizedHiddenLower.isNotEmpty() &&
                    normalizedHiddenLower.contains(id.lowercase(Locale.ROOT))
            )
        }
    }

    fun isFolderHidden(folderUriOrPath: String, hiddenFolders: Set<String>): Boolean {
        if (hiddenFolders.isEmpty() || folderUriOrPath.isBlank()) return false
        val norm = com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(folderUriOrPath)
        return hiddenFolders.any { hidden ->
            hidden.equals(folderUriOrPath, ignoreCase = true) ||
                com.anuj.obsidian.data.repository.LibraryScannerRepository.normalizeFolderIdentifier(hidden)
                    .equals(norm, ignoreCase = true)
        }
    }

    fun visibleTracks(
        allTracks: List<DownloadedTrack>,
        hiddenFolders: Set<String>
    ): List<DownloadedTrack> {
        if (hiddenFolders.isEmpty() || allTracks.isEmpty()) return allTracks
        val matchers = ArrayList<CompiledFolderMatcher>(hiddenFolders.size).apply {
            for (hidden in hiddenFolders) {
                if (hidden.isNotBlank()) {
                    add(CompiledFolderMatcher(hidden))
                }
            }
        }
        if (matchers.isEmpty()) return allTracks
        val result = ArrayList<DownloadedTrack>(allTracks.size)
        for (i in allTracks.indices) {
            val track = allTracks[i]
            var isHidden = false
            for (j in matchers.indices) {
                if (matchers[j].matches(track)) {
                    isHidden = true
                    break
                }
            }
            if (!isHidden) {
                result.add(track)
            }
        }
        return result
    }

    internal fun matchesFolderFilter(track: DownloadedTrack, folderFilter: String): Boolean {
        val trimmed = folderFilter.trim()
        if (trimmed.isEmpty()) return true
        return CompiledFolderMatcher(trimmed).matches(track)
    }

    fun filterAndSortTracks(
        allTracks: List<DownloadedTrack>,
        sortMode: String,
        isDesc: Boolean,
        folderFilter: String?,
        query: String,
        quickFilter: String
    ): List<DownloadedTrack> {
        if (allTracks.isEmpty()) return emptyList()
        // Filter FIRST before sorting so search/quick-filter updates run in O(M log M) instead of sorting the entire library first
        val folderMatcher = folderFilter?.takeIf { it.isNotBlank() }?.let { CompiledFolderMatcher(it) }
        val hasQuery = query.isNotBlank()
        val hasQuickFilter = quickFilter != "ALL"
        val filtered = if (folderMatcher == null && !hasQuery && !hasQuickFilter) {
            allTracks
        } else {
            val out = ArrayList<DownloadedTrack>(allTracks.size)
            for (i in allTracks.indices) {
                val track = allTracks[i]
                if (folderMatcher != null && !folderMatcher.matches(track)) continue

                if (hasQuickFilter) {
                    val matchesQuick = when (quickFilter) {
                        "FAVORITES" -> track.isFavorite
                        "LOSSLESS" -> isLosslessTrack(track)
                        "LYRICS" -> track.lyrics.isNotBlank()
                        else -> true
                    }
                    if (!matchesQuick) continue
                }

                if (hasQuery) {
                    val matchesQuery = track.title.contains(query, ignoreCase = true) ||
                        track.artist.contains(query, ignoreCase = true) ||
                        track.album.contains(query, ignoreCase = true)
                    if (!matchesQuery) continue
                }

                out.add(track)
            }
            out
        }
        if (filtered.size <= 1) return filtered
        val comparator: Comparator<DownloadedTrack> = when (sortMode) {
            "TITLE" -> if (isDesc) SORT_TITLE_DESC else SORT_TITLE_ASC
            "ARTIST" -> if (isDesc) SORT_ARTIST_DESC else SORT_ARTIST_ASC
            "ALBUM" -> if (isDesc) SORT_ALBUM_DESC else SORT_ALBUM_ASC
            "DURATION" -> if (isDesc) SORT_DURATION_DESC else SORT_DURATION_ASC
            else -> if (isDesc) SORT_DATE_DESC else SORT_DATE_ASC
        }
        return filtered.sortedWith(comparator)
    }

    fun takeDistinctTracks(limit: Int, vararg sources: List<DownloadedTrack>): List<DownloadedTrack> {
        if (limit <= 0) return emptyList()
        val result = ArrayList<DownloadedTrack>(limit)
        val seen = HashSet<String>(limit * 2)
        for (source in sources) {
            for (track in source) {
                val key = "${track.title.trim().lowercase(Locale.ROOT)}::${track.artist.trim().lowercase(Locale.ROOT)}"
                if (seen.add(key)) {
                    result.add(track)
                    if (result.size >= limit) return result
                }
            }
        }
        return result
    }

    /**
     * Album tracks first, then every library track sharing one of the album's genres.
     * Used by "Play Album + Genre"; duplicates are dropped by track id.
     */
    fun buildAlbumGenreQueue(
        albumTracks: List<DownloadedTrack>,
        libraryTracks: List<DownloadedTrack>
    ): List<DownloadedTrack> {
        if (albumTracks.isEmpty()) return emptyList()
        val genres = HashSet<String>()
        for (track in albumTracks) {
            val genre = track.genre.trim().lowercase(Locale.ROOT)
            if (genre.isNotEmpty()) genres.add(genre)
        }
        if (genres.isEmpty()) return albumTracks
        val seenIds = HashSet<Long>(albumTracks.size + 32)
        val merged = ArrayList<DownloadedTrack>(albumTracks.size + 32)
        for (track in albumTracks) {
            if (track.id == 0L || seenIds.add(track.id)) merged.add(track)
        }
        for (track in libraryTracks) {
            if (track.id == 0L || track.id in seenIds) continue
            val genre = track.genre.trim().lowercase(Locale.ROOT)
            if (genre in genres && seenIds.add(track.id)) merged.add(track)
        }
        return merged
    }

    fun buildTrackRadioList(
        seedTrack: DownloadedTrack,
        libraryTracks: List<DownloadedTrack>,
        dailyMixTracks: List<DownloadedTrack>,
        recentTracks: List<DownloadedTrack>
    ): List<DownloadedTrack> {
        val seedIsOnline = PlaybackQueueResolutionHelper.isOnlineTrack(seedTrack)
        val totalCap = libraryTracks.size + dailyMixTracks.size + recentTracks.size
        val seenKeys = HashSet<String>(totalCap.coerceAtLeast(16))
        val sameArtistOrGenre = ArrayList<DownloadedTrack>()
        val others = ArrayList<DownloadedTrack>()
        val seedHasGenre = seedTrack.genre.isNotBlank()

        fun acceptSource(source: List<DownloadedTrack>) {
            for (candidate in source) {
                if (candidate.id == seedTrack.id) continue
                // Never inject online chart/stream tracks into an offline song's radio queue.
                if (!seedIsOnline && PlaybackQueueResolutionHelper.isOnlineTrack(candidate)) continue
                val key = "${candidate.title.trim().lowercase(Locale.ROOT)}::${candidate.artist.trim().lowercase(Locale.ROOT)}"
                if (!seenKeys.add(key)) continue
                val matchesSeed = candidate.artist.equals(seedTrack.artist, ignoreCase = true) ||
                    (seedHasGenre && candidate.genre.equals(seedTrack.genre, ignoreCase = true))
                if (matchesSeed) {
                    sameArtistOrGenre.add(candidate)
                } else {
                    others.add(candidate)
                }
            }
        }
        acceptSource(libraryTracks)
        acceptSource(dailyMixTracks)
        acceptSource(recentTracks)

        SmartShuffleAlgorithms.shuffleUniformInPlace(sameArtistOrGenre)
        SmartShuffleAlgorithms.shuffleUniformInPlace(others)
        return ArrayList<DownloadedTrack>(1 + sameArtistOrGenre.size + minOf(20, others.size)).apply {
            add(seedTrack)
            addAll(sameArtistOrGenre)
            for (i in 0 until minOf(20, others.size)) {
                add(others[i])
            }
        }
    }

    suspend fun buildGlobalSearchResults(
        allTracks: List<DownloadedTrack>,
        query: String,
        filter: GlobalSearchFilter
    ): GlobalSearchResultsState {
        val q = query.trim()
        if (q.isBlank()) {
            return GlobalSearchResultsState(query = query, selectedFilter = filter)
        }
        val unknownAlbumHit = "Unknown Album".contains(q, ignoreCase = true)
        val unknownArtistHit = "Unknown Artist".contains(q, ignoreCase = true)
        val defaultGenreHit = "Lossless".contains(q, ignoreCase = true)

        // Single-pass cancellation-aware scan across tracks, albums, artists, and genres
        val matchedTracks = ArrayList<DownloadedTrack>(minOf(allTracks.size, 32))
        val albumBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>(16)
        val artistBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>(16)
        val genreBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>(8)

        for (idx in allTracks.indices) {
            if ((idx and 0x7F) == 0) coroutineContext.ensureActive()
            val track = allTracks[idx]
            val titleHit = track.title.contains(q, ignoreCase = true)
            val artistHit = track.artist.contains(q, ignoreCase = true)
            val albumHit = track.album.contains(q, ignoreCase = true)
            val genreHit = track.genre.contains(q, ignoreCase = true)

            if (titleHit || artistHit || albumHit || genreHit) {
                matchedTracks.add(track)
            }
            val rawAlbum = track.album
            if (albumHit || artistHit || (unknownAlbumHit && rawAlbum.isBlank())) {
                val albumKey = rawAlbum.ifBlank { "Unknown Album" }
                albumBuckets.getOrPut(albumKey) { ArrayList(4) }.add(track)
            }
            val rawArtist = track.artist
            if (artistHit || (unknownArtistHit && rawArtist.isBlank())) {
                val artistKey = rawArtist.ifBlank { "Unknown Artist" }
                artistBuckets.getOrPut(artistKey) { ArrayList(4) }.add(track)
            }
            val rawGenre = track.genre
            if (genreHit || (defaultGenreHit && rawGenre.isBlank())) {
                val genreKey = rawGenre.ifBlank { "Lossless" }
                genreBuckets.getOrPut(genreKey) { ArrayList(4) }.add(track)
            }
        }
        coroutineContext.ensureActive()

        val matchedAlbums = albumBuckets.mapNotNull { (albumName, list) ->
            val first = list.firstOrNull() ?: return@mapNotNull null
            AlbumInfo(
                title = albumName,
                artist = first.artist,
                coverArtUrl = first.albumArtUrl,
                year = first.releaseDate.ifBlank { "2024" },
                tracks = list
            )
        }
        val matchedArtists = artistBuckets.map { (artistName, list) ->
            val albumCount = if (list.size <= 1) {
                1
            } else {
                val distinctAlbums = HashSet<String>(list.size.coerceAtMost(32))
                for (t in list) distinctAlbums.add(t.album)
                distinctAlbums.size.coerceAtLeast(1)
            }
            ArtistInfo(
                name = artistName,
                albumCount = albumCount,
                tracks = list
            )
        }
        val matchedGenres = genreBuckets.map { (genreName, list) ->
            GenreInfo(name = genreName, tracks = list)
        }
        val total = matchedTracks.size + matchedAlbums.size + matchedArtists.size + matchedGenres.size
        return GlobalSearchResultsState(
            query = query,
            selectedFilter = filter,
            matchingTracks = matchedTracks,
            matchingAlbums = matchedAlbums,
            matchingArtists = matchedArtists,
            matchingGenres = matchedGenres,
            totalCount = total,
            isLoading = false
        )
    }
}
