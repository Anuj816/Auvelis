package com.anuj.obsidian.data.cue

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.anuj.obsidian.data.model.DownloadedTrack
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

object CueVirtualTrackManager {
    private const val TAG = "CueVirtualTrackManager"
    private val cueCache = ConcurrentHashMap<String, CueSheet>()

    /**
     * Checks if a .cue file exists alongside the given audio file and actually references it
     * (or is the sole .cue file matching its base name in that folder).
     */
    fun findCueSheetForAudioFile(audioFile: File): File? {
        val parent = audioFile.parentFile ?: return null
        val baseName = audioFile.nameWithoutExtension
        val candidates = mutableListOf<File>()

        listOf("$baseName.cue", "$baseName.CUE", "${audioFile.name}.cue").forEach { name ->
            val f = File(parent, name)
            if (f.exists() && f.canRead()) candidates.add(f)
        }

        parent.listFiles { f -> f.isFile && f.extension.equals("cue", ignoreCase = true) }
            ?.forEach { if (!candidates.contains(it)) candidates.add(it) }

        for (cueFile in candidates) {
            val sheet = parseCueFile(cueFile) ?: continue
            val referencedFiles = buildSet {
                if (sheet.audioFileName.isNotBlank()) add(sheet.audioFileName.trim().lowercase())
                sheet.tracks.forEach { ct ->
                    if (ct.audioFileName.isNotBlank()) add(ct.audioFileName.trim().lowercase())
                }
            }
            val targetName = audioFile.name.trim().lowercase()
            val matchesExplicitly = referencedFiles.isEmpty() ||
                referencedFiles.any { ref ->
                    ref == targetName ||
                        ref.substringAfterLast('/').substringAfterLast('\\') == targetName ||
                        ref.substringBeforeLast('.') == baseName.lowercase()
                }
            if (matchesExplicitly && sheet.tracks.size > 1) {
                return cueFile
            }
        }
        return null
    }

    private const val MAX_CUE_FILE_BYTES = 2L * 1024L * 1024L
    private const val MAX_CUE_CACHE_ENTRIES = 256

    fun parseCueFile(cueFile: File): CueSheet? {
        return try {
            if (!cueFile.exists() || cueFile.length() !in 1L..MAX_CUE_FILE_BYTES) return null
            if (cueCache.size >= MAX_CUE_CACHE_ENTRIES) cueCache.clear()
            cueCache.getOrPut(cueFile.absolutePath) {
                FileInputStream(cueFile).use { ins ->
                    CueSheetParser.parseCueContent(ins, cueFile.absolutePath)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed parsing CUE sheet ${cueFile.name}: ${e.message}")
            null
        }
    }

    private fun resolveContainerDurationMs(context: Context?, baseAudioTrack: DownloadedTrack): Long {
        if (baseAudioTrack.durationSeconds > 0) {
            return baseAudioTrack.durationSeconds * 1000L
        }
        if (context == null || baseAudioTrack.localFilePath.isBlank()) return 0L
        val mmr = MediaMetadataRetriever()
        return try {
            if (baseAudioTrack.localFilePath.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(baseAudioTrack.localFilePath))
            } else {
                mmr.setDataSource(baseAudioTrack.localFilePath)
            }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    /**
     * Parses a .cue file and generates virtual DownloadedTrack items for each track in the CUE sheet.
     */
    fun generateVirtualTracks(
        cueFile: File,
        baseAudioTrack: DownloadedTrack,
        context: Context? = null
    ): List<DownloadedTrack> {
        val cueSheet = parseCueFile(cueFile) ?: return emptyList()
        return buildVirtualTracksFromSheet(cueSheet, baseAudioTrack, context)
    }

    fun generateVirtualTracksFromStream(
        inputStream: InputStream,
        cueSourceUri: String,
        baseAudioTrack: DownloadedTrack,
        context: Context? = null
    ): List<DownloadedTrack> {
        return try {
            if (cueCache.size >= MAX_CUE_CACHE_ENTRIES) cueCache.clear()
            val cueSheet = cueCache.getOrPut(cueSourceUri) {
                CueSheetParser.parseCueContent(inputStream, cueSourceUri)
            }
            buildVirtualTracksFromSheet(cueSheet, baseAudioTrack, context)
        } catch (e: Throwable) {
            Log.e(TAG, "Error generating CUE tracks from stream: ${e.message}")
            emptyList()
        }
    }

    private fun buildVirtualTracksFromSheet(
        cueSheet: CueSheet,
        baseAudioTrack: DownloadedTrack,
        context: Context?
    ): List<DownloadedTrack> {
        return try {
            if (cueSheet.tracks.isEmpty()) return emptyList()
            val totalDurationMs = resolveContainerDurationMs(context, baseAudioTrack)
            val targetAudioFileName = File(baseAudioTrack.localFilePath).name.lowercase()
            val matchingTracks = cueSheet.tracks.filter { ct ->
                ct.audioFileName.isBlank() ||
                    baseAudioTrack.localFilePath.startsWith("content://") ||
                    ct.audioFileName.substringAfterLast('/').substringAfterLast('\\').equals(targetAudioFileName, ignoreCase = true) ||
                    ct.audioFileName.substringBeforeLast('.').equals(File(baseAudioTrack.localFilePath).nameWithoutExtension, ignoreCase = true)
            }.ifEmpty { cueSheet.tracks }

            matchingTracks.map { ct ->
                val trackDurationMs = if (ct.durationMs > 0L) {
                    ct.durationMs
                } else if (totalDurationMs > ct.startOffsetMs) {
                    totalDurationMs - ct.startOffsetMs
                } else {
                    0L
                }

                baseAudioTrack.copy(
                    id = 0L,
                    tagsLoaded = true,
                    title = ct.title,
                    artist = ct.performer.ifBlank { cueSheet.albumPerformer.ifBlank { baseAudioTrack.artist } },
                    album = cueSheet.albumTitle.ifBlank { baseAudioTrack.album },
                    trackNumber = ct.trackNumber,
                    durationSeconds = (trackDurationMs / 1000L).toInt().coerceAtLeast(0),
                    isVirtualCueTrack = true,
                    cueStartOffsetMs = ct.startOffsetMs,
                    cueDurationMs = trackDurationMs,
                    cueSheetPath = cueSheet.cueFilePath
                )
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error generating virtual tracks from ${cueSheet.cueFilePath}: ${e.message}")
            emptyList()
        }
    }
}
