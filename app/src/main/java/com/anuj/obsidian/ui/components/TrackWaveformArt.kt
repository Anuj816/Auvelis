package com.anuj.obsidian.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.theme.ObsidianTheme

/**
 * Thread-safe in-memory negative cache populated asynchronously on Dispatchers.IO by
 * [com.anuj.obsidian.data.local.TrackArtworkInterceptor] so Compose composition never executes
 * blocking File.exists() / stat() syscalls on the Main thread.
 */
object ArtworkAvailabilityCache {
    private const val MAX_MISSING_PATHS = 1024
    private const val MAX_MISSING_TRACKS = 4096

    // Lock-free sets so UI-thread hasRealArtwork() checks never contend with Dispatchers.IO writes during fast scrolling
    private val knownMissingPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>(256)
    private val knownMissingTrackKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>(512)

    private fun trackKey(track: DownloadedTrack): Long {
        var hash = track.id * 31L
        hash = hash * 31L + track.localFilePath.hashCode().toLong()
        hash = hash * 31L + track.albumArtUrl.hashCode().toLong()
        return hash
    }

    private val _playbackArtworkRevision = kotlinx.coroutines.flow.MutableStateFlow(0)
    val playbackArtworkRevision: kotlinx.coroutines.flow.StateFlow<Int> = _playbackArtworkRevision

    fun notifyPlaybackWindowArtworkResolved() {
        _playbackArtworkRevision.value = _playbackArtworkRevision.value + 1
    }

    fun isKnownMissing(path: String): Boolean = knownMissingPaths.contains(path)

    fun markMissing(path: String) {
        if (path.isNotBlank()) {
            if (knownMissingPaths.size >= MAX_MISSING_PATHS) knownMissingPaths.clear()
            knownMissingPaths.add(path)
        }
    }

    fun clearMissing(path: String) {
        if (path.isNotBlank()) knownMissingPaths.remove(path)
    }

    fun isTrackKnownMissing(track: DownloadedTrack): Boolean =
        knownMissingTrackKeys.contains(trackKey(track))

    fun markTrackMissing(track: DownloadedTrack) {
        if (knownMissingTrackKeys.size >= MAX_MISSING_TRACKS) knownMissingTrackKeys.clear()
        knownMissingTrackKeys.add(trackKey(track))
    }

    fun clearTrackMissing(track: DownloadedTrack): Boolean =
        knownMissingTrackKeys.remove(trackKey(track))

    fun clearAll() {
        knownMissingPaths.clear()
        knownMissingTrackKeys.clear()
    }
}

/**
 * Zero-I/O validation checking whether a track has a plausible embedded, local, MediaStore, or remote artwork source.
 * Never performs synchronous disk stat() calls on the Main thread.
 */
fun hasRealArtwork(track: DownloadedTrack?): Boolean {
    if (track == null) return false
    if (hasRealArtwork(track.albumArtUrl)) return true
    if (track.localFilePath.isNotBlank() || track.id > 0L || track.title.isNotBlank()) {
        return true
    }
    return false
}

/**
 * Zero-I/O validation checking whether an artwork URI or file path looks genuine.
 */
fun hasRealArtwork(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed == "NO_ART" || trimmed.contains("picsum.photos")) {
        return false
    }
    if (trimmed.startsWith("/") || trimmed.startsWith("file://")) {
        val path = if (trimmed.startsWith("file://")) android.net.Uri.parse(trimmed).path ?: "" else trimmed
        if (path.length <= 1) return false
        if (ArtworkAvailabilityCache.isKnownMissing(path)) return false
    }
    return true
}

/**
 * TrackWaveformArt delegates to TrackArtworkPlaceholder for a consistent, honest placeholder.
 */
@Composable
fun TrackWaveformArt(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
    tint: Color = ObsidianTheme.colors.primary
) {
    TrackArtworkPlaceholder(
        modifier = modifier,
        cornerRadius = cornerRadius,
        tint = tint
    )
}


