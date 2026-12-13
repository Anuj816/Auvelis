package com.anuj.obsidian.ui

import androidx.compose.runtime.Immutable
import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.ui.player.ShuffleMode

enum class AppTab {
    HOME,
    LIBRARY,
    PLAYER,
    QUEUE,
    SETTINGS,
    FOLDER_SELECTION,
    FOLDER_EXPLORER,
    DJ_STUDIO,
    LIBRARY_HEALTH
}

enum class AutoplayMode(val title: String) {
    AUTOPLAY_LIBRARY("Autoplay Library"),
    REPEAT_ALL("Repeat All"),
    REPEAT_ONE("Repeat One"),
    STOP_AFTER_TRACK("Stop After Track")
}

@Immutable
data class FileNodeItem(
    val name: String,
    val path: String,
    val audioCount: Int = 0,
    val audioTrackCount: Int = audioCount,
    val subfolderCount: Int = 0,
    val lastModified: Long = 0L
)

@Immutable
data class PlayerState(
    val currentTrack: DownloadedTrack? = null,
    val previousTrack: DownloadedTrack? = null,
    val nextTrack: DownloadedTrack? = null,
    val isPlaying: Boolean = false,
    val durationSeconds: Int = 0,
    val isShuffle: Boolean = false,
    val shuffleMode: AdvancedShuffleMode = AdvancedShuffleMode.SHUFFLE_OFF,
    val smartShuffleMode: ShuffleMode = ShuffleMode.OFF,
    val autoplayMode: AutoplayMode = AutoplayMode.AUTOPLAY_LIBRARY,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val loadingType: PlaybackLoadingType = PlaybackLoadingType.NONE,
    val queueEntries: List<QueueEntry> = emptyList(),
    val upcomingEntries: List<QueueEntry> = emptyList(),
    val isFullPlayerVisible: Boolean = false,
    val isLyricsVisible: Boolean = false,
    val isDriveModeVisible: Boolean = false,
    val isTagInspectorVisible: Boolean = false,
    val tagInspectorTrack: DownloadedTrack? = null,
    val isImmersiveVisualizerVisible: Boolean = false,
    val isVisualizerSelectorVisible: Boolean = false
)
