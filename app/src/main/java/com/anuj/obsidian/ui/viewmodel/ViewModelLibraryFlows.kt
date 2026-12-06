package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.data.model.AlbumInfo
import com.anuj.obsidian.data.model.ArtistInfo
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.GenreInfo
import com.anuj.obsidian.data.model.GlobalSearchFilter
import com.anuj.obsidian.data.model.GlobalSearchResultsState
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

    fun buildAlbums(list: List<DownloadedTrack>): List<AlbumInfo> {
        return list.groupBy { it.album.ifBlank { "Unknown Album" } }.mapNotNull { (title, group) ->
            val firstTrack = group.firstOrNull() ?: return@mapNotNull null
            AlbumInfo(
                title = title,
                artist = firstTrack.artist,
                coverArtUrl = firstTrack.albumArtUrl,
                year = firstTrack.releaseDate.ifBlank { "2024" },
                tracks = group
            )
        }.sortedWith(ALBUM_TITLE_ASC)
    }

    fun buildArtists(list: List<DownloadedTrack>): List<ArtistInfo> {
        return list.groupBy { it.artist.ifBlank { "Unknown Artist" } }.map { (name, group) ->
            val uniqueAlbums = HashSet<String>(minOf(group.size, 8))
            for (t in group) uniqueAlbums.add(t.album)
            ArtistInfo(
                name = name,
                albumCount = uniqueAlbums.size.coerceAtLeast(1),
                tracks = group
            )
        }.sortedWith(ARTIST_NAME_ASC)
    }

    fun buildGenres(list: List<DownloadedTrack>): List<GenreInfo> {
        return list.groupBy { it.genre.ifBlank { "Lossless" } }.map { (name, group) ->
            GenreInfo(name = name, tracks = group)
        }.sortedWith(GENRE_NAME_ASC)
    }

    fun buildDetectedFolders(
        list: List<DownloadedTrack>,
        linkedFolders: List<Pair<String, String>>
    ): List<Pair<String, Int>> {
        val folderMap = LinkedHashMap<String, Int>()
        linkedFolders.forEach { (_, name) -> folderMap[name] = 0 }
        list.forEach { tr ->
            val path = tr.localFilePath
            for ((uriStr, name) in linkedFolders) {
                if (path.startsWith(uriStr)) {
                    folderMap[name] = (folderMap[name] ?: 0) + 1
                }
            }
            if (path.startsWith("/")) {
                val parentPath = path.substringBeforeLast('/', "")
                val parent = parentPath.substringAfterLast('/', "")
                if (parent.isNotBlank()) {
                    folderMap[parent] = (folderMap[parent] ?: 0) + 1
                }
            }
        }
        return folderMap.toList()
    }

    fun filterAndSortTracks(
        allTracks: List<DownloadedTrack>,
        sortMode: String,
        isDesc: Boolean,
        folderFilter: String?,
        query: String,
        quickFilter: String
    ): List<DownloadedTrack> {
        // Filter FIRST before sorting so search/quick-filter updates run in O(M log M) instead of sorting the entire library first
        val filtered = if (folderFilter.isNullOrBlank() && query.isBlank() && quickFilter == "ALL") {
            allTracks
        } else {
            allTracks.filter { track ->
                val matchesFolder = folderFilter.isNullOrBlank() ||
                    track.localFilePath.contains(folderFilter, ignoreCase = true)
                if (!matchesFolder) return@filter false

                val matchesQuick = when (quickFilter) {
                    "FAVORITES" -> track.isFavorite
                    "LOSSLESS" -> isLosslessTrack(track)
                    "LYRICS" -> track.lyrics.isNotBlank()
                    else -> true
                }
                if (!matchesQuick) return@filter false

                if (query.isBlank()) {
                    true
                } else {
                    track.title.contains(query, ignoreCase = true) ||
                        track.artist.contains(query, ignoreCase = true) ||
                        track.album.contains(query, ignoreCase = true)
                }
            }
        }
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
                val key = "${track.title.lowercase(Locale.ROOT).trim()}::${track.artist.lowercase(Locale.ROOT).trim()}"
                if (seen.add(key)) {
                    result.add(track)
                    if (result.size >= limit) return result
                }
            }
        }
        return result
    }

    fun buildTrackRadioList(
        seedTrack: DownloadedTrack,
        libraryTracks: List<DownloadedTrack>,
        dailyMixTracks: List<DownloadedTrack>,
        recentTracks: List<DownloadedTrack>
    ): List<DownloadedTrack> {
        val combined = ArrayList<DownloadedTrack>(
            libraryTracks.size + dailyMixTracks.size + recentTracks.size
        ).apply {
            addAll(libraryTracks)
            addAll(dailyMixTracks)
            addAll(recentTracks)
        }
        val seenKeys = HashSet<String>(combined.size.coerceAtLeast(16))
        val sameArtistOrGenre = ArrayList<DownloadedTrack>()
        val others = ArrayList<DownloadedTrack>()
        for (candidate in combined) {
            if (candidate.id == seedTrack.id) continue
            val key = "${candidate.title.lowercase(Locale.ROOT).trim()}::${candidate.artist.lowercase(Locale.ROOT).trim()}"
            if (!seenKeys.add(key)) continue
            val matchesSeed = candidate.artist.equals(seedTrack.artist, ignoreCase = true) ||
                (seedTrack.genre.isNotBlank() && candidate.genre.equals(seedTrack.genre, ignoreCase = true))
            if (matchesSeed) {
                sameArtistOrGenre.add(candidate)
            } else {
                others.add(candidate)
            }
        }
        sameArtistOrGenre.shuffle()
        others.shuffle()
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
        // Single-pass cancellation-aware scan across tracks, albums, artists, and genres
        val matchedTracks = ArrayList<DownloadedTrack>()
        val albumBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>()
        val artistBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>()
        val genreBuckets = LinkedHashMap<String, MutableList<DownloadedTrack>>()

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
            val albumKey = track.album.ifBlank { "Unknown Album" }
            if (albumHit || artistHit || albumKey.contains(q, ignoreCase = true)) {
                albumBuckets.getOrPut(albumKey) { ArrayList() }.add(track)
            }
            val artistKey = track.artist.ifBlank { "Unknown Artist" }
            if (artistHit || artistKey.contains(q, ignoreCase = true)) {
                artistBuckets.getOrPut(artistKey) { ArrayList() }.add(track)
            }
            val genreKey = track.genre.ifBlank { "Lossless" }
            if (genreHit || genreKey.contains(q, ignoreCase = true)) {
                genreBuckets.getOrPut(genreKey) { ArrayList() }.add(track)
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
            val distinctAlbums = HashSet<String>(list.size.coerceAtMost(32))
            for (t in list) distinctAlbums.add(t.album)
            ArtistInfo(
                name = artistName,
                albumCount = distinctAlbums.size.coerceAtLeast(1),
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
