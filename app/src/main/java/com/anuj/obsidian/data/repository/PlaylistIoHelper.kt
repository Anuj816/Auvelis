package com.anuj.obsidian.data.repository

import android.content.Context
import android.net.Uri
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ParsedPlaylistEntry(
    val pathOrUri: String,
    val titleHint: String = "",
    val artistHint: String = "",
    val durationSecHint: Int = -1
)

/**
 * Standard .m3u / .m3u8 and .pls playlist parser, exporter, and library matcher.
 */
object PlaylistIoHelper {

    fun parseM3u(content: String): List<ParsedPlaylistEntry> {
        val entries = mutableListOf<ParsedPlaylistEntry>()
        var pendingTitle = ""
        var pendingArtist = ""
        var pendingDuration = -1

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isBlank()) return@forEach
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> Unit
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val afterPrefix = line.substringAfter(':', "")
                    val durationPart = afterPrefix.substringBefore(',').trim().toIntOrNull() ?: -1
                    val labelPart = afterPrefix.substringAfter(',', "").trim()
                    pendingDuration = durationPart
                    if (" - " in labelPart) {
                        pendingArtist = labelPart.substringBefore(" - ").trim()
                        pendingTitle = labelPart.substringAfter(" - ").trim()
                    } else {
                        pendingArtist = ""
                        pendingTitle = labelPart
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val fileNameFallback = line.substringAfterLast('/').substringAfterLast('\\')
                        .substringBeforeLast('.').trim()
                    entries.add(
                        ParsedPlaylistEntry(
                            pathOrUri = line,
                            titleHint = pendingTitle.ifBlank { fileNameFallback },
                            artistHint = pendingArtist,
                            durationSecHint = pendingDuration
                        )
                    )
                    pendingTitle = ""
                    pendingArtist = ""
                    pendingDuration = -1
                }
            }
        }
        return entries
    }

    fun parsePls(content: String): List<ParsedPlaylistEntry> {
        val files = linkedMapOf<Int, String>()
        val titles = hashMapOf<Int, String>()
        val lengths = hashMapOf<Int, Int>()

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isBlank() || line.startsWith("[") || !line.contains('=')) return@forEach
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=').trim()
            when {
                key.startsWith("File", ignoreCase = true) -> {
                    key.drop(4).toIntOrNull()?.let { idx -> files[idx] = value }
                }
                key.startsWith("Title", ignoreCase = true) -> {
                    key.drop(5).toIntOrNull()?.let { idx -> titles[idx] = value }
                }
                key.startsWith("Length", ignoreCase = true) -> {
                    key.drop(6).toIntOrNull()?.let { idx -> lengths[idx] = value.toIntOrNull() ?: -1 }
                }
            }
        }

        return files.keys.sorted().mapNotNull { idx ->
            val path = files[idx] ?: return@mapNotNull null
            val rawLabel = titles[idx].orEmpty().trim()
            val artist = if (" - " in rawLabel) rawLabel.substringBefore(" - ").trim() else ""
            val title = if (" - " in rawLabel) rawLabel.substringAfter(" - ").trim() else rawLabel
            ParsedPlaylistEntry(
                pathOrUri = path,
                titleHint = title.ifBlank {
                    path.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').trim()
                },
                artistHint = artist,
                durationSecHint = lengths[idx] ?: -1
            )
        }
    }

    fun matchEntriesToLibrary(
        entries: List<ParsedPlaylistEntry>,
        library: List<DownloadedTrack>
    ): List<DownloadedTrack> {
        if (entries.isEmpty() || library.isEmpty()) return emptyList()
        val byExactPath = library.filter { it.localFilePath.isNotBlank() }
            .associateBy { normalizePath(it.localFilePath) }
        val byFileName = library.filter { it.localFilePath.isNotBlank() }
            .associateBy { extractFilename(it.localFilePath).lowercase() }
        val byArtistTitle = library.associateBy {
            "${it.artist.trim().lowercase()}|${it.title.trim().lowercase()}"
        }
        val byTitle = library.groupBy { it.title.trim().lowercase() }

        val matched = mutableListOf<DownloadedTrack>()
        val seenIds = HashSet<Long>()

        for (entry in entries) {
            val pathKey = normalizePath(entry.pathOrUri)
            val fileKey = extractFilename(entry.pathOrUri).lowercase()
            val artistTitleKey = "${entry.artistHint.trim().lowercase()}|${entry.titleHint.trim().lowercase()}"
            val titleKey = entry.titleHint.trim().lowercase()

            val hit = byExactPath[pathKey]
                ?: byFileName[fileKey]
                ?: (if (entry.artistHint.isNotBlank()) byArtistTitle[artistTitleKey] else null)
                ?: byTitle[titleKey]?.firstOrNull()

            if (hit != null && seenIds.add(hit.id)) {
                matched.add(hit)
            }
        }
        return matched
    }

    fun exportM3u(playlistName: String, tracks: List<DownloadedTrack>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:$playlistName")
        tracks.forEach { t ->
            val label = if (t.artist.isNotBlank()) "${t.artist} - ${t.title}" else t.title
            appendLine("#EXTINF:${t.durationSeconds},$label")
            appendLine(
                ObsidianBackupManager.sanitizePathOrUrlForBackup(t.localFilePath)
                    .ifBlank { "${t.artist} - ${t.title}.${t.format.lowercase()}" }
            )
        }
    }

    fun exportPls(playlistName: String, tracks: List<DownloadedTrack>): String = buildString {
        appendLine("[playlist]")
        appendLine("X-GNOME-Title=$playlistName")
        tracks.forEachIndexed { idx, t ->
            val n = idx + 1
            val label = if (t.artist.isNotBlank()) "${t.artist} - ${t.title}" else t.title
            appendLine("File$n=${ObsidianBackupManager.sanitizePathOrUrlForBackup(t.localFilePath).ifBlank { "${t.artist} - ${t.title}.${t.format.lowercase()}" }}")
            appendLine("Title$n=$label")
            appendLine("Length$n=${t.durationSeconds}")
        }
        appendLine("NumberOfEntries=${tracks.size}")
        appendLine("Version=2")
    }

    suspend fun readPlaylistFromUri(
        context: Context,
        uri: Uri,
        fileNameHint: String = ""
    ): List<ParsedPlaylistEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.use { stream ->
                // Bounded read: a huge .m3u/.pls must not be pulled into one String and OOM.
                // (readNBytes is API 33+, so read manually.)
                val limit = 5 * 1024 * 1024
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    out.write(buf, 0, read)
                    require(out.size() <= limit) { "Playlist file exceeds 5 MB limit" }
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }.orEmpty()
            if (text.isBlank()) return@runCatching emptyList()
            val isPls = fileNameHint.endsWith(".pls", ignoreCase = true) ||
                text.lineSequence().take(5).any { it.trim().equals("[playlist]", ignoreCase = true) }
            if (isPls) parsePls(text) else parseM3u(text)
        }.getOrDefault(emptyList())
    }

    suspend fun writeTextToUri(context: Context, uri: Uri, content: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return@withContext false
            true
        }.getOrDefault(false)
    }

    private fun normalizePath(raw: String): String =
        raw.removePrefix("file://").replace('\\', '/').trim().lowercase()

    private fun extractFilename(raw: String): String =
        File(raw.replace('\\', '/')).name.ifBlank { raw.substringAfterLast('/') }
}
