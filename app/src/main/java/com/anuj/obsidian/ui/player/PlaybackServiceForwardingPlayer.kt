package com.anuj.obsidian.ui.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.data.model.DownloadedTrack
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

@OptIn(UnstableApi::class)
internal fun createObsidianForwardingPlayer(
    rawPlayer: Player,
    forwardingListeners: CopyOnWriteArraySet<Player.Listener>,
    rawListenerDelegates: ConcurrentHashMap<Player.Listener, Player.Listener>,
    buildLiveSessionMediaMetadata: (DownloadedTrack) -> MediaMetadata
): Player {
    lateinit var wrapperPlayer: Player
    wrapperPlayer = object : ForwardingPlayer(rawPlayer) {
        override fun play() {
            ObsidianApplication.getPlayerManagerOrNull()?.play()
        }

        override fun pause() {
            ObsidianApplication.getPlayerManagerOrNull()?.pause()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) {
                ObsidianApplication.getPlayerManagerOrNull()?.play()
            } else {
                ObsidianApplication.getPlayerManagerOrNull()?.pause()
            }
        }

        private fun isOnMainLooper(): Boolean =
            Looper.myLooper() == Looper.getMainLooper()

        override fun isPlaying(): Boolean {
            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return false
            if (pm.getCurrentTrack() == null) return false
            val superPlaying = if (isOnMainLooper()) {
                runCatching { super.isPlaying() }.getOrDefault(false)
            } else false
            return superPlaying || pm.isPlaying()
        }

        override fun getPlayWhenReady(): Boolean {
            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return false
            if (pm.getCurrentTrack() == null) return false
            val superPwr = if (isOnMainLooper()) {
                runCatching { super.getPlayWhenReady() }.getOrDefault(false)
            } else false
            return superPwr || pm.playWhenReady()
        }

        override fun getPlaybackState(): Int {
            val pm = ObsidianApplication.getPlayerManagerOrNull()
            val rawState = if (isOnMainLooper()) {
                runCatching { super.getPlaybackState() }.getOrDefault(Player.STATE_IDLE)
            } else Player.STATE_IDLE
            if (rawState == Player.STATE_IDLE || rawState == Player.STATE_ENDED) {
                if (pm?.getCurrentTrack() != null) {
                    return Player.STATE_READY
                }
            }
            return rawState
        }

        override fun getPlaybackSuppressionReason(): Int {
            return Player.PLAYBACK_SUPPRESSION_REASON_NONE
        }

        override fun seekToNext() {
            ObsidianApplication.getPlayerManagerOrNull()?.skipToNext()
        }

        override fun seekToNextMediaItem() {
            ObsidianApplication.getPlayerManagerOrNull()?.skipToNext()
        }

        override fun seekToPrevious() {
            ObsidianApplication.getPlayerManagerOrNull()?.skipToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            ObsidianApplication.getPlayerManagerOrNull()?.skipToPrevious()
        }

        override fun getAvailableCommands(): Player.Commands {
            val baseBuilder = if (isOnMainLooper()) {
                runCatching { super.getAvailableCommands().buildUpon() }.getOrElse { Player.Commands.Builder() }
            } else {
                Player.Commands.Builder()
            }
            return baseBuilder
                .add(Player.COMMAND_PLAY_PAUSE)
                .add(Player.COMMAND_PREPARE)
                .add(Player.COMMAND_STOP)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_GET_METADATA)
                .add(Player.COMMAND_GET_TIMELINE)
                .remove(Player.COMMAND_SET_SHUFFLE_MODE)
                .remove(Player.COMMAND_SET_REPEAT_MODE)
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE -> true
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE -> false
                else -> if (isOnMainLooper()) {
                    runCatching { super.isCommandAvailable(command) }.getOrDefault(false)
                } else false
            }
        }

        override fun hasNextMediaItem(): Boolean = true
        override fun hasPreviousMediaItem(): Boolean = true

        override fun addListener(listener: Player.Listener) {
            forwardingListeners.add(listener)
            val normalized = rawListenerDelegates.getOrPut(listener) {
                object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        runCatching { listener.onEvents(wrapperPlayer, events) }
                    }

                    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                        listener.onTimelineChanged(wrapperPlayer.currentTimeline, reason)
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        listener.onMediaItemTransition(wrapperPlayer.currentMediaItem ?: mediaItem, reason)
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        listener.onTracksChanged(tracks)
                    }

                    override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                        val live = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                            ?.let { buildLiveSessionMediaMetadata(it) } ?: mediaMetadata
                        listener.onMediaMetadataChanged(live)
                    }

                    override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
                        listener.onPlaylistMetadataChanged(mediaMetadata)
                    }

                    override fun onIsLoadingChanged(isLoading: Boolean) {
                        listener.onIsLoadingChanged(isLoading)
                    }

                    override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                        // Never let ExoPlayer's transient STATE_IDLE/empty timeline strip Play/Pause/Prev/Next from MediaSession
                        listener.onAvailableCommandsChanged(wrapperPlayer.availableCommands)
                    }

                    override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
                        listener.onTrackSelectionParametersChanged(parameters)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        listener.onPlaybackStateChanged(wrapperPlayer.playbackState)
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        listener.onPlayWhenReadyChanged(wrapperPlayer.playWhenReady, reason)
                    }

                    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                        listener.onPlaybackSuppressionReasonChanged(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        listener.onIsPlayingChanged(wrapperPlayer.isPlaying)
                    }

                    override fun onRepeatModeChanged(repeatMode: Int) {
                        listener.onRepeatModeChanged(repeatMode)
                    }

                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                        listener.onShuffleModeEnabledChanged(shuffleModeEnabled)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        listener.onPlayerError(error)
                    }

                    override fun onPlayerErrorChanged(error: PlaybackException?) {
                        listener.onPlayerErrorChanged(error)
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        listener.onPositionDiscontinuity(oldPosition, newPosition, reason)
                    }

                    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                        listener.onPlaybackParametersChanged(playbackParameters)
                    }

                    override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
                        listener.onSeekBackIncrementChanged(seekBackIncrementMs)
                    }

                    override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
                        listener.onSeekForwardIncrementChanged(seekForwardIncrementMs)
                    }

                    override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) {
                        listener.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
                    }

                    override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) {
                        listener.onAudioAttributesChanged(audioAttributes)
                    }

                    override fun onAudioSessionIdChanged(audioSessionId: Int) {
                        listener.onAudioSessionIdChanged(audioSessionId)
                    }

                    override fun onVolumeChanged(volume: Float) {
                        listener.onVolumeChanged(volume)
                    }

                    override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) {
                        listener.onDeviceInfoChanged(deviceInfo)
                    }

                    override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
                        listener.onDeviceVolumeChanged(volume, muted)
                    }
                }
            }
            if (isOnMainLooper()) {
                runCatching { rawPlayer.addListener(normalized) }
            }
        }

        override fun removeListener(listener: Player.Listener) {
            forwardingListeners.remove(listener)
            val normalized = rawListenerDelegates.remove(listener)
            if (normalized != null && isOnMainLooper()) {
                runCatching { rawPlayer.removeListener(normalized) }
            }
        }

        override fun getCurrentPosition(): Long {
            val pmPos = runCatching { ObsidianApplication.getPlayerManagerOrNull()?.getCurrentPositionMs() ?: -1L }.getOrDefault(-1L)
            if (pmPos >= 0L) return pmPos
            return if (isOnMainLooper()) {
                runCatching { super.getCurrentPosition() }.getOrDefault(0L)
            } else 0L
        }

        override fun getDuration(): Long {
            val superDur = if (isOnMainLooper()) {
                runCatching { super.getDuration() }.getOrDefault(0L)
            } else 0L
            if (superDur > 0L) return superDur
            val pm = ObsidianApplication.getPlayerManagerOrNull()
            val pmSec = runCatching { pm?.getDurationSeconds() ?: 0 }.getOrDefault(0)
            val curSec = pm?.getCurrentTrack()?.durationSeconds ?: 0
            val bestSec = if (pmSec > 0) pmSec else curSec
            return if (bestSec > 0) bestSec * 1000L else superDur
        }

        override fun getCurrentTimeline(): Timeline {
            val baseTimeline = if (isOnMainLooper()) {
                runCatching { super.getCurrentTimeline() }.getOrElse { Timeline.EMPTY }
            } else Timeline.EMPTY
            if (!baseTimeline.isEmpty) return baseTimeline
            ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() ?: return baseTimeline
            val liveItem = getCurrentMediaItem() ?: return baseTimeline
            val durMs = getDuration().takeIf { it > 0L } ?: C.TIME_UNSET
            val durUs = if (durMs != C.TIME_UNSET) durMs * 1000L else C.TIME_UNSET
            return SingleTrackFallbackTimeline(liveItem, durUs)
        }

        override fun getCurrentMediaItemIndex(): Int {
            val baseEmpty = if (isOnMainLooper()) {
                runCatching { super.getCurrentTimeline().isEmpty }.getOrDefault(true)
            } else true
            if (baseEmpty && ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() != null) return 0
            return if (isOnMainLooper()) {
                runCatching { super.getCurrentMediaItemIndex() }.getOrDefault(0)
            } else 0
        }

        override fun getCurrentMediaItem(): MediaItem? {
            val base = if (isOnMainLooper()) {
                runCatching { super.getCurrentMediaItem() }.getOrNull()
            } else null
            val cur = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() ?: return base
            val liveMeta = buildLiveSessionMediaMetadata(cur)
            return (base?.buildUpon() ?: MediaItem.Builder().setMediaId(cur.id.toString()))
                .setMediaMetadata(liveMeta)
                .build()
        }

        override fun getMediaMetadata(): MediaMetadata {
            val cur = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
            if (cur != null) {
                return buildLiveSessionMediaMetadata(cur)
            }
            return if (isOnMainLooper()) {
                runCatching { super.getMediaMetadata() }.getOrElse { MediaMetadata.EMPTY }
            } else MediaMetadata.EMPTY
        }
    }
    return wrapperPlayer
}

@OptIn(UnstableApi::class)
internal class SingleTrackFallbackTimeline(
    private val mediaItem: MediaItem,
    private val durationUs: Long
) : Timeline() {
    override fun getWindowCount(): Int = 1

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        return window.set(
            Window.SINGLE_WINDOW_UID,
            mediaItem,
            null,
            C.TIME_UNSET,
            C.TIME_UNSET,
            C.TIME_UNSET,
            true,
            false,
            null,
            0L,
            durationUs,
            0,
            0,
            0L
        )
    }

    override fun getPeriodCount(): Int = 1

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        val uid = if (setIds) mediaItem.mediaId else null
        return period.set(uid, uid, 0, durationUs, 0L)
    }

    override fun getIndexOfPeriod(uid: Any): Int = if (uid == mediaItem.mediaId) 0 else C.INDEX_UNSET

    override fun getUidOfPeriod(periodIndex: Int): Any = mediaItem.mediaId
}
