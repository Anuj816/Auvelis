package com.anuj.obsidian.util

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.DownloadedTrack
import java.io.File
import java.util.LinkedHashMap

/**
 * Resolves single or multiple [DownloadedTrack] items into shareable Android [Intent]s.
 * Prefers sharing actual local audio files via [FileProvider] (and direct `content://` URIs
 * when tracks were imported via SAF), falling back cleanly to formatted track metadata /
 * stream info when no local audio file is available on disk.
 */
object TrackShareHelper {

    fun shareTrack(context: Context, track: DownloadedTrack) {
        shareTracks(context, listOf(track))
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
            val chooserTitle = if (tracks.size == 1) {
                "Share ${tracks.first().title}"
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
            "${uniqueTracks.first().title} - ${uniqueTracks.first().artist}"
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
        val contentUri = runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.onFailure { e ->
            ObsidianCrashLogger.logException(e, "TrackShareHelper.FileProvider($filePath)")
        }.getOrNull() ?: return null

        return contentUri to mime
    }

    internal fun inferAudioMimeType(pathOrName: String): String {
        val ext = pathOrName.substringAfterLast('.', "").substringBefore('?').trim().lowercase()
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

    private fun formatTrackSummaryLine(track: DownloadedTrack): String {
        val artistPart = track.artist.ifBlank { "Unknown Artist" }
        val base = "${track.title.ifBlank { "Untitled" }} — $artistPart"
        val rawPath = track.localFilePath.trim()
        return if (rawPath.startsWith("https://", ignoreCase = true) || rawPath.startsWith("http://", ignoreCase = true)) {
            "$base ($rawPath)"
        } else {
            base
        }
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
