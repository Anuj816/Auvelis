package com.anuj.obsidian.ui.player

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackSourceType
import com.google.common.collect.ImmutableList

/**
 * Android Auto & Wear OS MediaLibraryService browse tree and voice search coordinator.
 * Exposes structured folders (All Songs, Favorites, Hi-Res Masters, Albums, Artists, Playlists)
 * and maps selected items back to [AudioPlayerManager] with full collection context.
 */
@OptIn(UnstableApi::class)
object ObsidianMediaLibraryTree {

    const val ROOT_ID = "obsidian_root"
    const val NODE_ALL_SONGS = "node_all_songs"
    const val NODE_FAVORITES = "node_favorites"
    const val NODE_HI_RES = "node_hi_res"
    const val NODE_ALBUMS = "node_albums"
    const val NODE_ARTISTS = "node_artists"
    const val NODE_PLAYLISTS = "node_playlists"

    private const val PREFIX_ALBUM = "album:"
    private const val PREFIX_ARTIST = "artist:"
    private const val PREFIX_PLAYLIST = "playlist:"
    private const val PREFIX_TRACK = "track:"

    private val MAP_KEY_COMPARATOR = Comparator<Map.Entry<String, List<DownloadedTrack>>> { a, b ->
        a.key.compareTo(b.key, ignoreCase = true)
    }
    private val ALBUM_TRACK_COMPARATOR = compareBy<DownloadedTrack>(
        { it.discNumber },
        { it.trackNumber },
        { it.title }
    )
    private val ARTIST_TRACK_COMPARATOR = compareBy<DownloadedTrack>(
        { it.album },
        { it.trackNumber },
        { it.title }
    )
    private val DISC_TRACK_COMPARATOR = compareBy<DownloadedTrack>(
        { it.discNumber },
        { it.trackNumber }
    )

    fun buildRootItem(params: LibraryParams?): LibraryResult<MediaItem> {
        val extras = Bundle().apply {
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1) // LIST
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
        }
        val rootMetadata = MediaMetadata.Builder()
            .setTitle("Obsidian")
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .setExtras(extras)
            .build()
        val item = MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(rootMetadata)
            .build()
        return LibraryResult.ofItem(item, params)
    }

    private data class AlbumSummary(
        val firstArtist: String,
        val artUri: Uri,
        var count: Int
    )

    private data class ArtistSummary(
        val artUri: Uri,
        var count: Int
    )

    private val SUMMARY_COMPARATOR = Comparator<Map.Entry<String, *>> { a, b ->
        a.key.compareTo(b.key, ignoreCase = true)
    }

    private fun isHiResTrack(track: DownloadedTrack): Boolean {
        return track.bitDepth.contains("24") ||
            track.bitDepth.contains("32") ||
            track.sampleRate.contains("96") ||
            track.sampleRate.contains("192") ||
            track.format.equals("FLAC", ignoreCase = true) ||
            track.format.equals("WAV", ignoreCase = true)
    }

    suspend fun getChildren(
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?
    ): LibraryResult<ImmutableList<MediaItem>> {
        return getChildrenWithDaos(
            parentId = parentId,
            page = page,
            pageSize = pageSize,
            params = params,
            trackDao = ObsidianApplication.database.trackDao(),
            playlistDao = ObsidianApplication.database.playlistDao()
        )
    }

    internal suspend fun getChildrenWithDaos(
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
        trackDao: com.anuj.obsidian.data.local.TrackDao,
        playlistDao: com.anuj.obsidian.data.local.PlaylistDao
    ): LibraryResult<ImmutableList<MediaItem>> {
        val safePage = page.coerceAtLeast(0).toLong()
        val safeSize = pageSize.coerceAtLeast(1).toLong()
        val fromLong = safePage * safeSize
        val toLong = fromLong + safeSize

        val paged: List<MediaItem> = when {
            parentId == ROOT_ID -> {
                val trackCount = com.anuj.obsidian.util.runCatchingCancellable { trackDao.getTrackCount() }.getOrDefault(0)
                val rootItems = listOf(
                    browsableFolder(NODE_ALL_SONGS, "All Songs ($trackCount)", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    browsableFolder(NODE_FAVORITES, "Favorites", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    browsableFolder(NODE_HI_RES, "Hi-Res Masters", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    browsableFolder(NODE_ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                    browsableFolder(NODE_ARTISTS, "Artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                    browsableFolder(NODE_PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                )
                paginate(rootItems, page, pageSize)
            }
            parentId == NODE_ALL_SONGS -> {
                if (fromLong <= Int.MAX_VALUE && safeSize <= 2000L) {
                    val pageTracks = com.anuj.obsidian.util.runCatchingCancellable {
                        trackDao.getTracksPaged(safeSize.toInt(), fromLong.toInt())
                    }.getOrDefault(emptyList())
                    pageTracks.map { trackToMediaItem(it, NODE_ALL_SONGS) }
                } else {
                    collectPagedTracksMatching(trackDao, fromLong, toLong) { true }
                        .map { trackToMediaItem(it, NODE_ALL_SONGS) }
                }
            }
            parentId == NODE_FAVORITES -> {
                collectPagedTracksMatching(trackDao, fromLong, toLong) { it.isFavorite }
                    .map { trackToMediaItem(it, NODE_FAVORITES) }
            }
            parentId == NODE_HI_RES -> {
                collectPagedTracksMatching(trackDao, fromLong, toLong, ::isHiResTrack)
                    .map { trackToMediaItem(it, NODE_HI_RES) }
            }
            parentId == NODE_ALBUMS -> {
                val albums = LinkedHashMap<String, AlbumSummary>()
                com.anuj.obsidian.util.runCatchingCancellable {
                    trackDao.forEachTrackPage(500) { batch ->
                        for (track in batch) {
                            val albumName = track.album.ifBlank { "Unknown Album" }
                            val existing = albums[albumName]
                            if (existing == null) {
                                albums[albumName] = AlbumSummary(
                                    firstArtist = track.artist.ifBlank { "Various Artists" },
                                    artUri = Uri.parse(ObsidianMediaItemFactory.buildCanonicalArtworkUri(track)),
                                    count = 1
                                )
                            } else {
                                existing.count++
                            }
                        }
                    }
                }
                val sorted = albums.entries.sortedWith(SUMMARY_COMPARATOR)
                val slice = paginateEntries(sorted, page, pageSize)
                slice.map { (albumName, summary) ->
                    browsableFolder(
                        mediaId = "$PREFIX_ALBUM$albumName",
                        title = albumName,
                        mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
                        subtitle = "${summary.firstArtist} • ${summary.count} tracks",
                        artUri = summary.artUri
                    )
                }
            }
            parentId == NODE_ARTISTS -> {
                val artists = LinkedHashMap<String, ArtistSummary>()
                com.anuj.obsidian.util.runCatchingCancellable {
                    trackDao.forEachTrackPage(500) { batch ->
                        for (track in batch) {
                            val artistName = track.artist.ifBlank { "Unknown Artist" }
                            val existing = artists[artistName]
                            if (existing == null) {
                                artists[artistName] = ArtistSummary(
                                    artUri = Uri.parse(ObsidianMediaItemFactory.buildCanonicalArtworkUri(track)),
                                    count = 1
                                )
                            } else {
                                existing.count++
                            }
                        }
                    }
                }
                val sorted = artists.entries.sortedWith(SUMMARY_COMPARATOR)
                val slice = paginateEntries(sorted, page, pageSize)
                slice.map { (artistName, summary) ->
                    browsableFolder(
                        mediaId = "$PREFIX_ARTIST$artistName",
                        title = artistName,
                        mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
                        subtitle = "${summary.count} tracks",
                        artUri = summary.artUri
                    )
                }
            }
            parentId == NODE_PLAYLISTS -> {
                val playlists = com.anuj.obsidian.util.runCatchingCancellable { playlistDao.getAllPlaylistsList() }.getOrDefault(emptyList())
                val allItems = playlists.map { pl ->
                    browsableFolder(
                        mediaId = "$PREFIX_PLAYLIST${pl.id}",
                        title = pl.name,
                        mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                        subtitle = pl.description.ifBlank { "Playlist" }
                    )
                }
                paginate(allItems, page, pageSize)
            }
            parentId.startsWith(PREFIX_ALBUM) -> {
                val albumName = parentId.removePrefix(PREFIX_ALBUM)
                val matched = collectAllTracksMatching(trackDao) { it.album.ifBlank { "Unknown Album" } == albumName }
                    .sortedWith(ALBUM_TRACK_COMPARATOR)
                paginate(matched.map { trackToMediaItem(it, parentId) }, page, pageSize)
            }
            parentId.startsWith(PREFIX_ARTIST) -> {
                val artistName = parentId.removePrefix(PREFIX_ARTIST)
                val matched = collectAllTracksMatching(trackDao) { it.artist.ifBlank { "Unknown Artist" } == artistName }
                    .sortedWith(ARTIST_TRACK_COMPARATOR)
                paginate(matched.map { trackToMediaItem(it, parentId) }, page, pageSize)
            }
            parentId.startsWith(PREFIX_PLAYLIST) -> {
                val pid = parentId.removePrefix(PREFIX_PLAYLIST).toLongOrNull()
                if (pid == null) {
                    emptyList()
                } else {
                    val refs = com.anuj.obsidian.util.runCatchingCancellable { playlistDao.getPlaylistTracks(pid) }.getOrDefault(emptyList())
                    val refIds = refs.map { it.trackId }.distinct()
                    val byId = if (refIds.isEmpty()) {
                        emptyMap()
                    } else {
                        com.anuj.obsidian.util.runCatchingCancellable { trackDao.getTracksByIdsChunked(refIds) }
                            .getOrDefault(emptyList())
                            .associateBy { it.id }
                    }
                    val ordered = refs.mapNotNull { ref -> byId[ref.trackId] }.map { trackToMediaItem(it, parentId) }
                    paginate(ordered, page, pageSize)
                }
            }
            else -> emptyList()
        }

        return LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
    }

    suspend fun getItem(mediaId: String): LibraryResult<MediaItem> {
        val rawId = mediaId.removePrefix(PREFIX_TRACK).toLongOrNull()
            ?: return LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE)
        val track = ObsidianApplication.database.trackDao().getTrackById(rawId)
            ?: return LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE)
        return LibraryResult.ofItem(trackToMediaItem(track, NODE_ALL_SONGS), null)
    }

    suspend fun searchTracks(
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?
    ): LibraryResult<ImmutableList<MediaItem>> {
        return searchTracksWithDao(
            query = query,
            page = page,
            pageSize = pageSize,
            params = params,
            trackDao = ObsidianApplication.database.trackDao()
        )
    }

    internal suspend fun searchTracksWithDao(
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
        trackDao: com.anuj.obsidian.data.local.TrackDao
    ): LibraryResult<ImmutableList<MediaItem>> {
        val q = query.trim()
        val safePage = page.coerceAtLeast(0).toLong()
        val safeSize = pageSize.coerceAtLeast(1).toLong()
        val fromLong = safePage * safeSize
        val toLong = fromLong + safeSize

        val items = if (q.isBlank()) {
            val firstForty = com.anuj.obsidian.util.runCatchingCancellable { trackDao.getTracksPaged(40, 0) }
                .getOrDefault(emptyList())
            paginate(firstForty.map { trackToMediaItem(it, NODE_ALL_SONGS) }, page, pageSize)
        } else {
            val sliced = collectPagedTracksMatching(trackDao, fromLong, toLong) {
                it.title.contains(q, ignoreCase = true) ||
                    it.artist.contains(q, ignoreCase = true) ||
                    it.album.contains(q, ignoreCase = true) ||
                    it.genre.contains(q, ignoreCase = true)
            }
            sliced.map { trackToMediaItem(it, NODE_ALL_SONGS) }
        }
        return LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
    }

    suspend fun resolveAndPlayMediaItems(requestedItems: List<MediaItem>): List<MediaItem> {
        val first = requestedItems.firstOrNull() ?: return emptyList()
        val trackDao = ObsidianApplication.database.trackDao()
        val playlistDao = ObsidianApplication.database.playlistDao()
        val parentContextId = first.mediaMetadata.extras?.getString("obsidian_parent_id") ?: NODE_ALL_SONGS
        val trackId = first.mediaId.removePrefix(PREFIX_TRACK).toLongOrNull()

        val selectedTrack: DownloadedTrack? = when {
            trackId != null -> com.anuj.obsidian.util.runCatchingCancellable { trackDao.getTrackById(trackId) }.getOrNull()
            !first.mediaMetadata.title.isNullOrBlank() -> {
                val q = first.mediaMetadata.title.toString().trim()
                findFirstTrackMatching(trackDao) {
                    it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
                }
            }
            else -> null
        }
        // Unknown id/title: play nothing instead of silently playing the first library
        // track (voice/Auto misfires must not start the wrong song).

        if (selectedTrack != null) {
            val (contextList, sourceType, sourceId) = when {
                parentContextId == NODE_FAVORITES -> Triple(
                    collectAllTracksMatching(trackDao) { it.isFavorite },
                    PlaybackSourceType.FAVORITES,
                    "favorites"
                )
                parentContextId == NODE_HI_RES -> Triple(
                    collectAllTracksMatching(trackDao, ::isHiResTrack),
                    PlaybackSourceType.HI_RES,
                    "hi_res"
                )
                parentContextId.startsWith(PREFIX_ALBUM) -> {
                    val album = parentContextId.removePrefix(PREFIX_ALBUM)
                    Triple(
                        collectAllTracksMatching(trackDao) { it.album.ifBlank { "Unknown Album" } == album }
                            .sortedWith(DISC_TRACK_COMPARATOR),
                        PlaybackSourceType.ALBUM,
                        album
                    )
                }
                parentContextId.startsWith(PREFIX_ARTIST) -> {
                    val artist = parentContextId.removePrefix(PREFIX_ARTIST)
                    Triple(
                        collectAllTracksMatching(trackDao) { it.artist.ifBlank { "Unknown Artist" } == artist },
                        PlaybackSourceType.ARTIST,
                        artist
                    )
                }
                parentContextId.startsWith(PREFIX_PLAYLIST) -> {
                    val pid = parentContextId.removePrefix(PREFIX_PLAYLIST).toLongOrNull()
                    val list = if (pid != null) {
                        val refs = com.anuj.obsidian.util.runCatchingCancellable { playlistDao.getPlaylistTracks(pid) }
                            .getOrDefault(emptyList())
                        val refIds = refs.map { it.trackId }.distinct()
                        val byId = if (refIds.isEmpty()) {
                            emptyMap()
                        } else {
                            com.anuj.obsidian.util.runCatchingCancellable { trackDao.getTracksByIdsChunked(refIds) }
                                .getOrDefault(emptyList())
                                .associateBy { it.id }
                        }
                        refs.mapNotNull { byId[it.trackId] }
                    } else emptyList()
                    Triple(
                        list.ifEmpty { listOf(selectedTrack) },
                        PlaybackSourceType.PLAYLIST,
                        pid?.toString().orEmpty()
                    )
                }
                else -> Triple(
                    collectAllTracksMatching(trackDao) { true },
                    PlaybackSourceType.ALL_SONGS,
                    "all"
                )
            }

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                ObsidianApplication.playerManager.playTrack(
                    track = selectedTrack,
                    contextTracks = contextList.ifEmpty { listOf(selectedTrack) },
                    sourceType = sourceType,
                    sourceId = sourceId
                )
            }
            return listOf(trackToMediaItem(selectedTrack, parentContextId))
        }
        return emptyList()
    }

    private suspend fun collectPagedTracksMatching(
        trackDao: com.anuj.obsidian.data.local.TrackDao,
        fromIndex: Long,
        toIndex: Long,
        predicate: (DownloadedTrack) -> Boolean
    ): List<DownloadedTrack> {
        if (toIndex <= fromIndex) return emptyList()
        val out = mutableListOf<DownloadedTrack>()
        var matchIndex = 0L
        com.anuj.obsidian.util.runCatchingCancellable {
            trackDao.forEachTrackPageWhile(500) { batch ->
                for (track in batch) {
                    if (predicate(track)) {
                        if (matchIndex >= fromIndex && matchIndex < toIndex) {
                            out.add(track)
                        }
                        matchIndex++
                        if (matchIndex >= toIndex) {
                            return@forEachTrackPageWhile false
                        }
                    }
                }
                true
            }
        }
        return out
    }

    private suspend fun collectAllTracksMatching(
        trackDao: com.anuj.obsidian.data.local.TrackDao,
        predicate: (DownloadedTrack) -> Boolean
    ): List<DownloadedTrack> {
        val out = mutableListOf<DownloadedTrack>()
        com.anuj.obsidian.util.runCatchingCancellable {
            trackDao.forEachTrackPage(500) { batch ->
                for (track in batch) {
                    if (predicate(track)) {
                        out.add(track)
                    }
                }
            }
        }
        return out
    }

    private suspend fun findFirstTrackMatching(
        trackDao: com.anuj.obsidian.data.local.TrackDao,
        predicate: (DownloadedTrack) -> Boolean
    ): DownloadedTrack? {
        var found: DownloadedTrack? = null
        com.anuj.obsidian.util.runCatchingCancellable {
            trackDao.forEachTrackPageWhile(500) { batch ->
                for (track in batch) {
                    if (predicate(track)) {
                        found = track
                        return@forEachTrackPageWhile false
                    }
                }
                true
            }
        }
        return found
    }

    private fun <T> paginateEntries(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (items.isEmpty()) return emptyList()
        val safePage = page.coerceAtLeast(0).toLong()
        val safeSize = pageSize.coerceAtLeast(1).toLong()
        val fromLong = safePage * safeSize
        if (fromLong >= items.size.toLong()) return emptyList()
        val from = fromLong.toInt()
        val to = (fromLong + safeSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(from, to).toList()
    }

    private fun browsableFolder(
        mediaId: String,
        title: String,
        mediaType: Int,
        subtitle: String? = null,
        artUri: Uri? = null
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .apply {
                if (!subtitle.isNullOrBlank()) setSubtitle(subtitle)
                if (artUri != null) setArtworkUri(artUri)
            }
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun trackToMediaItem(track: DownloadedTrack, parentId: String): MediaItem {
        val extras = Bundle().apply {
            putString("obsidian_parent_id", parentId)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(Uri.parse(ObsidianMediaItemFactory.buildCanonicalArtworkUri(track)))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId("$PREFIX_TRACK${track.id}")
            .setMediaMetadata(metadata)
            .build()
    }

    private fun paginate(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (items.isEmpty()) return emptyList()
        val safePage = page.coerceAtLeast(0).toLong()
        val safeSize = pageSize.coerceAtLeast(1).toLong()
        val fromLong = safePage * safeSize
        if (fromLong >= items.size.toLong()) return emptyList()
        val from = fromLong.toInt()
        val to = (fromLong + safeSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(from, to).toList()
    }
}
