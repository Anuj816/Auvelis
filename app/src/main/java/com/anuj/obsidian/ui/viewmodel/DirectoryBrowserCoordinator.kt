package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import android.net.Uri
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.FileNodeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Isolated single-level directory & SAF browser cache coordinator extracted from ObsidianViewModel.
 * Keeps filesystem and DocumentFile enumeration strictly on Dispatchers.IO with bounded LRU caching.
 */
internal class DirectoryBrowserCoordinator(
    private val application: Application
) {
    private data class CachedDirectoryListing(
        val folders: List<FileNodeItem>,
        val tracks: List<DownloadedTrack>,
        val tracksIdentityHash: Int,
        val tracksCount: Int,
        val timestampMs: Long
    )

    private val directoryCacheLock = Any()
    private val directoryCache = object : LinkedHashMap<String, CachedDirectoryListing>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDirectoryListing>?): Boolean =
            size > 64
    }

    fun invalidateCache() {
        synchronized(directoryCacheLock) {
            directoryCache.clear()
        }
    }

    suspend fun getDirectoryContents(
        path: String,
        allTracks: List<DownloadedTrack>,
        forceRefresh: Boolean = false
    ): Pair<List<FileNodeItem>, List<DownloadedTrack>> {
        val normalizedPath = path.trim().let { p ->
            if (p.length > 1 && !p.startsWith("content://")) p.trimEnd('/') else p
        }
        val tracksIdentity = System.identityHashCode(allTracks)
        val tracksCount = allTracks.size
        val nowMs = android.os.SystemClock.elapsedRealtime()

        if (!forceRefresh) {
            synchronized(directoryCacheLock) {
                val cached = directoryCache[normalizedPath]
                // Keyed on count + 30s TTL only: list identity changes on every library
                // row write (lyrics/favorite/tag enrich), which used to miss the cache
                // and re-run the O(N) grouping scan on each navigation. Folder contents
                // are display-only, so a <=30s stale count is acceptable; forceRefresh
                // still bypasses.
                if (cached != null &&
                    cached.tracksCount == tracksCount &&
                    (nowMs - cached.timestampMs) < 30_000L
                ) {
                    return cached.folders to cached.tracks
                }
            }
        }

        // Phase 1: CPU grouping of indexed tracks on Dispatchers.Default (zero filesystem syscalls)
        val indexedPaths = HashSet<String>(allTracks.size)
        for (tr in allTracks) {
            val fp = tr.localFilePath
            if (fp.isNotBlank()) indexedPaths.add(fp)
        }
        val (indexedDirectTracks, indexedSubfolderCounts, rootGroups) = withContext(Dispatchers.Default) {
            if (normalizedPath.isBlank() || normalizedPath == "/") {
                val fallbackMusicDir = application.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC)?.absolutePath
                    ?: application.filesDir.absolutePath
                val groups = HashMap<String, Int>(64)
                for (i in allTracks.indices) {
                    if ((i and 0xFF) == 0) kotlin.coroutines.coroutineContext.ensureActive()
                    val p = allTracks[i].localFilePath
                    val parent = if (p.startsWith("content://")) {
                        p
                    } else {
                        val slash = p.lastIndexOf('/')
                        if (slash > 0) p.substring(0, slash) else fallbackMusicDir
                    }
                    groups[parent] = (groups[parent] ?: 0) + 1
                }
                Triple(emptyList<DownloadedTrack>(), emptyMap<String, Int>(), groups)
            } else {
                val prefixWithSlash = "$normalizedPath/"
                val direct = ArrayList<DownloadedTrack>()
                val subCounts = HashMap<String, Int>(32)
                for (i in allTracks.indices) {
                    if ((i and 0xFF) == 0) kotlin.coroutines.coroutineContext.ensureActive()
                    val tr = allTracks[i]
                    val fp = tr.localFilePath
                    if (fp.startsWith("content://")) {
                        if (normalizedPath.startsWith("content://") && fp.startsWith(normalizedPath)) {
                            direct.add(tr)
                        }
                        continue
                    }
                    val slash = fp.lastIndexOf('/')
                    val parent = if (slash > 0) fp.substring(0, slash) else continue
                    if (parent == normalizedPath) {
                        direct.add(tr)
                    } else if (parent.startsWith(prefixWithSlash)) {
                        val rel = parent.substring(prefixWithSlash.length)
                        val firstSeg = rel.substringBefore('/')
                        if (firstSeg.isNotEmpty()) {
                            val childPath = "$normalizedPath/$firstSeg"
                            subCounts[childPath] = (subCounts[childPath] ?: 0) + 1
                        }
                    }
                }
                Triple(direct, subCounts, emptyMap<String, Int>())
            }
        }

        // Phase 2: Single-level, non-recursive filesystem/SAF inspection strictly on Dispatchers.IO
        val (rawFolders, resolvedTracks) = withContext(Dispatchers.IO) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val folderMap = LinkedHashMap<String, FileNodeItem>()
            // Audio files on disk that are not in the library index yet still show up and play.
            val unindexedTracks = ArrayList<DownloadedTrack>()

            if (normalizedPath.isBlank() || normalizedPath == "/") {
                for ((folderPath, count) in rootGroups) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val dir = if (folderPath.startsWith("content://")) null else File(folderPath)
                    val displayName = dir?.name?.ifBlank { folderPath } ?: folderPath.substringAfterLast('/')
                    folderMap[folderPath] = FileNodeItem(
                        name = displayName,
                        path = folderPath,
                        audioCount = count,
                        audioTrackCount = count,
                        subfolderCount = 0,
                        lastModified = runCatching { dir?.lastModified() ?: 0L }.getOrDefault(0L)
                    )
                }
                return@withContext folderMap.values.toList() to emptyList<DownloadedTrack>()
            }

            // Seed from indexed tracks first (O(1), zero child dir.listFiles() N+1 syscalls!)
            for ((subPath, count) in indexedSubfolderCounts) {
                val dir = File(subPath)
                folderMap[subPath] = FileNodeItem(
                    name = dir.name.ifBlank { subPath },
                    path = subPath,
                    audioCount = count,
                    audioTrackCount = count,
                    subfolderCount = 0,
                    lastModified = runCatching { dir.lastModified() }.getOrDefault(0L)
                )
            }

            if (normalizedPath.startsWith("content://")) {
                // Single-level SAF directory listing (safe against revoked URI permissions)
                runCatching {
                    val uri = Uri.parse(normalizedPath)
                    val docDir = androidx.documentfile.provider.DocumentFile.fromTreeUri(application, uri)
                        ?: androidx.documentfile.provider.DocumentFile.fromSingleUri(application, uri)
                    if (docDir != null && docDir.exists() && docDir.canRead() && docDir.isDirectory) {
                        val children = docDir.listFiles()
                        for (idx in children.indices) {
                            if ((idx and 0x3F) == 0) kotlin.coroutines.coroutineContext.ensureActive()
                            val child = children[idx]
                            if (child.isDirectory) {
                                val childUriStr = child.uri.toString()
                                if (!folderMap.containsKey(childUriStr)) {
                                    folderMap[childUriStr] = FileNodeItem(
                                        name = child.name ?: "Folder",
                                        path = childUriStr,
                                        audioCount = 0,
                                        audioTrackCount = 0,
                                        subfolderCount = 0,
                                        lastModified = child.lastModified()
                                    )
                                }
                            } else {
                                val childUriStr = child.uri.toString()
                                val displayName = child.name ?: ""
                                if (isAudioFileName(displayName) && childUriStr !in indexedPaths) {
                                    unindexedTracks.add(
                                        buildUnindexedTrack(
                                            path = childUriStr,
                                            displayName = displayName,
                                            sizeBytes = child.length()
                                        )
                                    )
                                    indexedPaths.add(childUriStr)
                                }
                            }
                        }
                    }
                }
            } else {
                // Single-level local filesystem enumeration (never recursive, never N+1 child listFiles)
                val currentDir = File(normalizedPath)
                if (runCatching { currentDir.exists() && currentDir.isDirectory && currentDir.canRead() }.getOrDefault(false)) {
                    val entries = runCatching { currentDir.listFiles() }.getOrNull()
                    if (entries != null) {
                        for (idx in entries.indices) {
                            if ((idx and 0x7F) == 0) kotlin.coroutines.coroutineContext.ensureActive()
                            val entry = entries[idx]
                            val isDir = runCatching { entry.isDirectory && !entry.isHidden && entry.canRead() }.getOrDefault(false)
                            if (isDir) {
                                val childPath = entry.absolutePath
                                val existing = folderMap[childPath]
                                if (existing == null) {
                                    folderMap[childPath] = FileNodeItem(
                                        name = entry.name.ifBlank { childPath },
                                        path = childPath,
                                        audioCount = 0,
                                        audioTrackCount = 0,
                                        subfolderCount = 0,
                                        lastModified = runCatching { entry.lastModified() }.getOrDefault(0L)
                                    )
                                }
                            } else if (!entry.isHidden &&
                                runCatching { entry.isFile && entry.canRead() }.getOrDefault(false) &&
                                isAudioFileName(entry.name)
                            ) {
                                val childPath = entry.absolutePath
                                if (childPath !in indexedPaths) {
                                    unindexedTracks.add(
                                        buildUnindexedTrack(
                                            path = childPath,
                                            displayName = entry.name,
                                            sizeBytes = runCatching { entry.length() }.getOrDefault(0L)
                                        )
                                    )
                                    indexedPaths.add(childPath)
                                }
                            }
                        }
                    }
                }
            }

            if (unindexedTracks.isEmpty()) {
                folderMap.values.toList() to indexedDirectTracks
            } else {
                folderMap.values.toList() to (indexedDirectTracks + unindexedTracks)
            }
        }

        // Phase 3: Deterministic sorting on Dispatchers.Default
        val sortedResult = withContext(Dispatchers.Default) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val sortedFolders = rawFolders.sortedWith(
                compareByDescending<FileNodeItem> { it.audioCount > 0 }
                    .thenBy { it.name.lowercase(java.util.Locale.ROOT) }
            )
            val sortedTracks = resolvedTracks.sortedWith(
                compareBy<DownloadedTrack> { if (it.discNumber > 0) it.discNumber else 1 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy { it.title.lowercase(java.util.Locale.ROOT) }
            )
            sortedFolders to sortedTracks
        }

        synchronized(directoryCacheLock) {
            directoryCache[normalizedPath] = CachedDirectoryListing(
                folders = sortedResult.first,
                tracks = sortedResult.second,
                tracksIdentityHash = tracksIdentity,
                tracksCount = tracksCount,
                timestampMs = android.os.SystemClock.elapsedRealtime()
            )
        }
        return sortedResult
    }

    private fun isAudioFileName(name: String): Boolean {
        if (name.isBlank()) return false
        val ext = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        return ext in AUDIO_EXTENSIONS
    }

    private fun buildUnindexedTrack(path: String, displayName: String, sizeBytes: Long): DownloadedTrack {
        val safeName = displayName.ifBlank { path.substringAfterLast('/') }
        val ext = safeName.substringAfterLast('.', "").uppercase(java.util.Locale.ROOT)
        return DownloadedTrack(
            id = 0L,
            title = safeName.substringBeforeLast('.', safeName).ifBlank { safeName },
            artist = "Unknown Artist",
            album = "",
            durationSeconds = 0,
            format = ext.ifBlank { "AUDIO" },
            localFilePath = path,
            fileSizeMb = if (sizeBytes > 0L) sizeBytes / 1_048_576f else 0f,
            genre = "",
            providerSource = "Local",
            tagsLoaded = false
        )
    }

    companion object {
        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "m4a", "aac", "wav", "wave", "ogg", "oga", "opus", "alac",
            "wma", "aiff", "aif", "aifc", "ape", "dsf", "dff", "mka", "mp4", "3gp", "amr", "mid", "midi"
        )
    }
}
