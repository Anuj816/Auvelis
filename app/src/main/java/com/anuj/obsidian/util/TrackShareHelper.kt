package com.anuj.obsidian.util

import android.app.Activity
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.LinkedHashMap

/**
 * Resolves single or multiple [DownloadedTrack] items into shareable Android [Intent]s.
 * Prefers sharing actual local audio files via narrowed app-owned [FileProvider] directories
 * (and direct `content://` URIs when tracks were imported via SAF or MediaStore), falling back
 * cleanly to sanitized track metadata (title + artist) without ever leaking remote stream URLs,
 * query parameters, credentials, tokens, salts, sessions, PINs, or signatures.
 */
object TrackShareHelper {

    private const val SHARED_TRACKS_CACHE_DIR = "shared_tracks"
    private const val MAX_STAGED_SHARE_FILES = 16
    private const val STAGED_SHARE_TTL_MS = 60L * 60L * 1000L // 1 hour
    private val SAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s{2,}")
    private val RAW_URL_REGEX = Regex("""(?i)\b(?:https?|rtsp|ftp)://\S+""")
    private val SENSITIVE_KV_REGEX = Regex(
        """(?i)\b(?:token|auth|authorization|password|pass|pwd|p|t|s|salt|session|sid|pin|secret|sig|signature|api[_-]?key|access[_-]?token|refresh[_-]?token|key)\s*[:=]\s*[^\s&;#]+"""
    )

    fun shareTrack(context: Context, track: DownloadedTrack) {
        shareTrackRich(context, track)
    }

    /**
     * Shares a single track with a rich preview: album art image + deep link so recipients
     * can open the track directly in Auvelis. Falls back to plain text if artwork can't be resolved.
     */
    private fun shareTrackRich(context: Context, track: DownloadedTrack) {
        if (track.title.isBlank() && track.artist.isBlank()) {
            Toast.makeText(context, "Nothing to share", Toast.LENGTH_SHORT).show()
            return
        }

        // Unsaved tracks (id <= 0) have no stable deep link: a negated hash can collide with
        // a real track id and opens the wrong song, so omit the link line entirely.
        val deepLink = if (track.id > 0L) buildTrackDeepLink(track.id) else null
        val shareText = buildString {
            append(track.title.ifBlank { "Untitled" })
            if (track.artist.isNotBlank()) {
                append(" • ${track.artist}")
            }
            if (deepLink != null) {
                append("\nListen on Auvelis: $deepLink")
            }
        }

        val shareSubject = sanitizeShareMetadataField(track.title).ifBlank { "Untitled" }
        val shareTextSanitized = sanitizeShareMetadataField(shareText)

        // Try to resolve album art as a shareable image URI
        val artUri = resolveAlbumArtUri(context, track)

        if (artUri != null) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, artUri)
                putExtra(Intent.EXTRA_SUBJECT, shareSubject)
                putExtra(Intent.EXTRA_TEXT, shareTextSanitized)
                clipData = ClipData.newUri(context.contentResolver, shareSubject, artUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            launchShareChooser(context, intent, "Share ${track.title}")
        } else {
            // No artwork available — share text-only with deep link
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, shareSubject)
                putExtra(Intent.EXTRA_TEXT, shareTextSanitized)
            }
            launchShareChooser(context, intent, "Share ${track.title}")
        }
    }

    private fun hashCodeOf(track: DownloadedTrack): Int {
        return "${track.title}::${track.artist}::${track.album}".hashCode()
    }

    private fun launchShareChooser(context: Context, intent: Intent, chooserTitle: String) {
        runCatching {
            val chooser = Intent.createChooser(intent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // NEW_TASK is required when starting from a non-Activity context, and
                // harmful when the context already is an Activity.
                val activity = context as? Activity
                if (activity == null) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
        }.onFailure { e ->
            ObsidianCrashLogger.logException(e, "TrackShareHelper.launchShareChooser")
            Toast.makeText(context, "Unable to launch share dialog", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Resolves the track's album art as a shareable [Uri] via FileProvider, or null if unavailable.
     * Looks for embedded artwork bytes, then a cached art file, then falls back to null.
     */
    private fun resolveAlbumArtUri(context: Context, track: DownloadedTrack): Uri? {
        val authority = "${context.packageName}.fileprovider"
        val shareDir = File(context.cacheDir, "shared_art").apply { mkdirs() }
        val artFile = File(shareDir, "art_${track.id}_${track.albumArtUrl.hashCode()}.jpg")

        // If we already have a staged art file, reuse it
        if (artFile.exists() && artFile.length() > 0L) {
            return runCatching {
                FileProvider.getUriForFile(context, authority, artFile)
            }.getOrNull()
        }

        // Try to extract artwork from the audio file via JaudiotaggerHelper
        val artBytes = runCatching {
            com.anuj.obsidian.data.local.JaudiotaggerHelper.readDetailedMetadata(
                context = context,
                filePathOrUri = track.localFilePath,
                decodeArtworkBitmap = false,
                extractArtworkBytes = true
            ).rawArtworkBytes
        }.getOrNull()

        if (artBytes != null && artBytes.isNotEmpty()) {
            return try {
                FileOutputStream(artFile).use { out -> out.write(artBytes) }
                FileProvider.getUriForFile(context, authority, artFile)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "TrackShareHelper.writeArtFile")
                null
            }
        }

        // Try to load from coverUrl (online track) — download synchronously is too heavy;
        // instead share a placeholder-free text-only link.
        if (track.albumArtUrl.isNotBlank() && (track.albumArtUrl.startsWith("http://") || track.albumArtUrl.startsWith("https://"))) {
            // Can't synchronously download images safely here; skip artwork for online tracks.
            return null
        }

        // Try local artwork file referenced by the track
        val localArtPath = track.localFilePath
        if (localArtPath.isNotBlank()) {
            val artCandidate = File(localArtPath.substringBeforeLast('.') + ".jpg")
            if (!artCandidate.exists()) {
                val artCandidate2 = File(localArtPath.substringBeforeLast('.') + ".png")
                if (artCandidate2.exists()) {
                    return runCatching {
                        FileProvider.getUriForFile(context, authority, artCandidate2)
                    }.getOrNull()
                }
            } else {
                return runCatching {
                    FileProvider.getUriForFile(context, authority, artCandidate)
                }.getOrNull()
            }
        }

        return null
    }

    fun shareTracks(context: Context, tracks: List<DownloadedTrack>) {
        if (tracks.isEmpty()) {
            Toast.makeText(context, "Select at least one song to share", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = buildShareIntent(context, tracks)
        if (intent == null) {
            Toast.makeText(context, "Unable to prepare songs for sharing", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val cleanFirstTitle = sanitizeShareMetadataField(tracks.first().title).ifBlank { "song" }
            val chooserTitle = if (tracks.size == 1) {
                "Share $cleanFirstTitle"
            } else {
                "Share ${tracks.size} songs"
            }
            val chooser = Intent.createChooser(intent, chooserTitle).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
        }.onFailure { e ->
            ObsidianCrashLogger.logException(e, "TrackShareHelper.shareTracks")
            Toast.makeText(context, "Unable to launch share dialog", Toast.LENGTH_SHORT).show()
        }
    }

    internal fun buildShareIntent(context: Context, tracks: List<DownloadedTrack>): Intent? {
        val uniqueTracks = deduplicateTracks(tracks)
        if (uniqueTracks.isEmpty()) return null

        val resolvedUris = ArrayList<Uri>(uniqueTracks.size)
        val mimeTypes = LinkedHashSet<String>()
        val fallbackLines = ArrayList<String>(uniqueTracks.size)

        for (track in uniqueTracks) {
            fallbackLines.add(formatTrackSummaryLine(track))
            val resolved = resolveShareUriAndMime(context, track)
            if (resolved != null) {
                resolvedUris.add(resolved.first)
                mimeTypes.add(resolved.second)
            }
        }

        val shareSubject = if (uniqueTracks.size == 1) {
            val cleanTitle = sanitizeShareMetadataField(uniqueTracks.first().title).ifBlank { "Untitled" }
            val cleanArtist = sanitizeShareMetadataField(uniqueTracks.first().artist).ifBlank { "Unknown Artist" }
            "$cleanTitle - $cleanArtist"
        } else {
            "${uniqueTracks.size} songs shared from Auvelis"
        }
        val shareSummary = buildString {
            if (uniqueTracks.size == 1) {
                append(fallbackLines.first())
            } else {
                append("Sharing ${uniqueTracks.size} songs:\n")
                fallbackLines.take(25).forEachIndexed { idx, line ->
                    append("${idx + 1}. $line")
                    if (idx < minOf(25, fallbackLines.size) - 1) append('\n')
                }
                if (fallbackLines.size > 25) {
                    append("\n…and ${fallbackLines.size - 25} more")
                }
            }
        }

        if (resolvedUris.isEmpty()) {
            return Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, shareSubject)
                putExtra(Intent.EXTRA_TEXT, shareSummary)
            }
        }

        val combinedMime = when {
            mimeTypes.size == 1 -> mimeTypes.first()
            else -> "audio/*"
        }

        if (resolvedUris.size == 1) {
            val uri = resolvedUris.first()
            return Intent(Intent.ACTION_SEND).apply {
                type = combinedMime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, shareSubject)
                putExtra(Intent.EXTRA_TEXT, shareSummary)
                clipData = ClipData.newUri(context.contentResolver, shareSubject, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = combinedMime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, resolvedUris)
            putExtra(Intent.EXTRA_SUBJECT, shareSubject)
            putExtra(Intent.EXTRA_TEXT, shareSummary)
            val clip = ClipData.newUri(context.contentResolver, shareSubject, resolvedUris.first())
            for (i in 1 until resolvedUris.size) {
                clip.addItem(ClipData.Item(resolvedUris[i]))
            }
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun resolveShareUriAndMime(context: Context, track: DownloadedTrack): Pair<Uri, String>? {
        val rawPath = track.localFilePath.trim()
        if (rawPath.isBlank()) return null

        // Remote HTTP(S) streams are never passed as file URIs or leaked in plain text.
        if (rawPath.startsWith("http://", ignoreCase = true) ||
            rawPath.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        val mime = inferAudioMimeType(rawPath)

        if (rawPath.startsWith("content://", ignoreCase = true)) {
            val uri = runCatching { Uri.parse(rawPath) }.getOrNull() ?: return null
            return uri to mime
        }

        val filePath = if (rawPath.startsWith("file://", ignoreCase = true)) {
            runCatching { Uri.parse(rawPath).path }.getOrNull().orEmpty()
        } else {
            rawPath
        }
        if (filePath.isBlank()) return null

        val file = File(filePath)
        if (!file.exists() || !file.isFile) return null

        val authority = "${context.packageName}.fileprovider"

        // 1. Prefer direct FileProvider URI when the file already lives inside an approved app-owned directory.
        val directUri = runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.getOrNull()
        if (directUri != null) {
            return directUri to mime
        }

        // 2. For external-storage tracks backed by MediaStore, share the native content:// URI directly
        // without copying or exposing the entire external storage root via FileProvider.
        if (track.id > 0L) {
            val mediaStoreUri = ContentUris.withAppendedId(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                track.id
            )
            val readable = runCatching {
                context.contentResolver.openFileDescriptor(mediaStoreUri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (readable) {
                return mediaStoreUri to mime
            }
        }

        // 3. Stage a bounded copy inside app-private `cacheDir/shared_tracks/` so local files from
        // external storage remain shareable even with narrowed FileProvider roots.
        val stagedFile = stageFileForShare(context, file) ?: return null
        val stagedUri = runCatching {
            FileProvider.getUriForFile(context, authority, stagedFile)
        }.onFailure { e ->
            ObsidianCrashLogger.logException(e, "TrackShareHelper.FileProvider.staged(${stagedFile.name})")
        }.getOrNull() ?: return null

        return stagedUri to mime
    }

    private fun stageFileForShare(context: Context, sourceFile: File): File? {
        return try {
            val shareDir = File(context.cacheDir, SHARED_TRACKS_CACHE_DIR).apply { mkdirs() }
            pruneStagedShareFiles(shareDir)
            val safeName = sourceFile.name.replace(SAFE_FILE_CHARS, "_").take(80).ifBlank { "shared_track.audio" }
            val prefix = (sourceFile.absolutePath.hashCode().toLong() and 0xFFFFFFFFL).toString(16)
            val staged = File(shareDir, "${prefix}_$safeName")
            if (!staged.exists() || staged.length() != sourceFile.length() || staged.lastModified() < sourceFile.lastModified()) {
                val tmp = File(shareDir, "${prefix}_${System.nanoTime()}.tmp")
                try {
                    sourceFile.inputStream().use { input ->
                        FileOutputStream(tmp).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                            output.flush()
                        }
                    }
                    if (staged.exists()) staged.delete()
                    if (!tmp.renameTo(staged)) {
                        tmp.copyTo(staged, overwrite = true)
                        tmp.delete()
                    }
                } catch (e: Throwable) {
                    runCatching { tmp.delete() }
                    throw e
                }
            }
            staged.setLastModified(System.currentTimeMillis())
            staged
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is LinkageError) throw e
            ObsidianCrashLogger.logException(e, "TrackShareHelper.stageFileForShare")
            null
        }
    }

    private fun pruneStagedShareFiles(shareDir: File) {
        val now = System.currentTimeMillis()
        val files = shareDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        files.forEachIndexed { idx, f ->
            if (idx >= MAX_STAGED_SHARE_FILES || (now - f.lastModified()) > STAGED_SHARE_TTL_MS) {
                runCatching { f.delete() }
            }
        }
    }

    internal fun inferAudioMimeType(pathOrName: String): String {
        val ext = pathOrName.substringAfterLast('.', "").substringBefore('?').substringBefore('#').trim().lowercase()
        return when (ext) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "aac", "mp4" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "alac" -> "audio/alac"
            "wma" -> "audio/x-ms-wma"
            else -> "audio/*"
        }
    }

    /**
     * Sanitizes user-visible share text so raw URLs, credentials, query parameters, fragments,
     * tokens, salts, sessions, PINs, passwords, secrets, or signatures can never leak into
     * shared intents.
     */
    internal fun sanitizeShareMetadataField(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withoutUrls = RAW_URL_REGEX.replace(trimmed, "").trim()
        val withoutSecrets = SENSITIVE_KV_REGEX.replace(withoutUrls, "").trim()
        return MULTI_WHITESPACE_REGEX.replace(withoutSecrets, " ").trim()
    }

    /**
     * Extracts ONLY the credential-free host from a URL (stripping userinfo, port credentials,
     * path, query parameters, and fragments). Returns null if invalid or blank.
     */
    internal fun sanitizeHostOnly(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val host = URI(trimmed).host?.trim()?.takeIf { it.isNotEmpty() }
            host?.takeIf { !it.contains('@') && !it.contains('?') && !it.contains('#') }
        }.getOrNull()
    }

    /**
     * Formats clean share summary metadata ("Title — Artist") without ever embedding remote
     * streaming URLs, query parameters, fragments, userinfo, passwords, tokens, salts, sessions,
     * PINs, secrets, or signatures.
     */
    internal fun formatTrackSummaryLine(track: DownloadedTrack): String {
        val titlePart = sanitizeShareMetadataField(track.title).ifBlank { "Untitled" }
        val artistPart = sanitizeShareMetadataField(track.artist).ifBlank { "Unknown Artist" }
        return "$titlePart — $artistPart"
    }

    private fun deduplicateTracks(tracks: List<DownloadedTrack>): List<DownloadedTrack> {
        val map = LinkedHashMap<String, DownloadedTrack>(tracks.size)
        for (track in tracks) {
            val key = when {
                track.id > 0L -> "id_${track.id}"
                track.localFilePath.isNotBlank() -> "path_${track.localFilePath.trim()}"
                else -> "meta_${track.title.trim().lowercase()}::${track.artist.trim().lowercase()}"
            }
            if (!map.containsKey(key)) {
                map[key] = track
            }
        }
        return map.values.toList()
    }
}
