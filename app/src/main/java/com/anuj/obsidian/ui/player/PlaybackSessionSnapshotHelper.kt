package com.anuj.obsidian.ui.player

import android.content.Context
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.anuj.obsidian.data.model.PlaybackSessionSnapshot
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.createNewPlaybackContext
import com.anuj.obsidian.data.model.toQueueEntry
import com.anuj.obsidian.ui.AutoplayMode

internal object PlaybackSessionSnapshotHelper {

    fun buildSessionSnapshot(
        playerLock: Any,
        getCurrentPositionMs: () -> Long,
        currentPlayingTrackProvider: () -> DownloadedTrack?,
        shuffleManager: ShuffleManager,
        currentRepeatModeProvider: () -> Int,
        autoplayModeProvider: () -> AutoplayMode,
        currentPlaybackSpeedProvider: () -> Float,
        currentPlaybackPitchProvider: () -> Float
    ): PlaybackSessionSnapshot? {
        val currentPosSec = (getCurrentPositionMs().coerceAtLeast(0L)) / 1000f
        return synchronized(playerLock) {
            val cur = currentPlayingTrackProvider() ?: return@synchronized null
            val ctx = shuffleManager.getPlaybackContext()
            val resolvedTracks = ctx.tracks.ifEmpty { listOf(cur) }
            val resolvedPos = if (ctx.tracks.isNotEmpty()) {
                ctx.contextPosition.coerceIn(0, (resolvedTracks.size - 1).coerceAtLeast(0))
            } else 0
            val traversal = shuffleManager.getShuffleTraversal()
            val isShuffled = shuffleManager.isShuffleEnabled()
            val explicitEntries = shuffleManager.getExplicitQueueEntries()
            var playNextPrefixCount = 0
            while (playNextPrefixCount < explicitEntries.size && explicitEntries[playNextPrefixCount].isPlayNext) {
                playNextPrefixCount++
            }
            PlaybackSessionSnapshot(
                currentTrack = cur,
                positionSec = currentPosSec,
                contextTracks = resolvedTracks,
                contextPosition = resolvedPos,
                sourceType = ctx.sourceType,
                sourceId = ctx.sourceId,
                sourceTitle = ctx.sourceTitle,
                explicitQueueTracks = explicitEntries.map { it.track },
                explicitQueuePlayNextCount = playNextPrefixCount,
                explicitQueueManuallyQueuedIndices = explicitEntries.indices.filter { explicitEntries[it].isManuallyQueued },
                isShuffle = isShuffled,
                advancedShuffleMode = traversal.mode,
                smartShuffleMode = shuffleManager.getSmartShuffleMode().name,
                repeatMode = currentRepeatModeProvider(),
                autoplayMode = autoplayModeProvider(),
                speed = currentPlaybackSpeedProvider(),
                pitch = currentPlaybackPitchProvider(),
                savedAtTimestamp = System.currentTimeMillis(),
                shuffledTrackIds = if (isShuffled) traversal.traversalOrder else emptyList(),
                shuffledPosition = if (isShuffled) traversal.shufflePosition else -1
            )
        }
    }

    fun restoreSessionSnapshot(
        context: Context,
        snapshot: PlaybackSessionSnapshot,
        autoPlay: Boolean,
        playerLock: Any,
        shuffleManager: ShuffleManager,
        isSameTrack: (DownloadedTrack?, DownloadedTrack?) -> Boolean,
        registerDirectStreamUrl: (DownloadedTrack, String) -> Unit,
        currentPlayingTrackProvider: () -> DownloadedTrack?,
        isPlayingStateProvider: () -> Boolean,
        applyRestoredStateLocked: (
            repeatMode: Int,
            restoredAutoplayMode: AutoplayMode?,
            speed: Float,
            pitch: Float,
            selectedEntry: QueueEntry,
            initialPosMs: Long,
            clampedStartSec: Float,
            autoPlay: Boolean
        ) -> Unit,
        currentQueueEntryProvider: () -> QueueEntry?,
        internalPlayQueueEntry: (QueueEntry, Float, Boolean) -> Unit,
        onProgressCallbackProvider: () -> ((Float, Int) -> Unit)?,
        emitAuthoritativeState: () -> Unit
    ) {
        val targetTrack = snapshot.currentTrack
            ?: snapshot.contextTracks.getOrNull(snapshot.contextPosition)
            ?: return
        val restoredContextTracks = snapshot.contextTracks.ifEmpty { listOf(targetTrack) }
        val targetIndexInContext = restoredContextTracks.indexOfFirst { isSameTrack(it, targetTrack) }
        val resolvedIdx = targetIndexInContext.takeIf { it >= 0 }
            ?: snapshot.contextPosition.coerceIn(0, (restoredContextTracks.size - 1).coerceAtLeast(0))

        // Register any http stream urls in context/queue
        if (targetTrack.localFilePath.startsWith("http", ignoreCase = true)) {
            registerDirectStreamUrl(targetTrack, targetTrack.localFilePath)
        }
        restoredContextTracks.forEach { t ->
            if (t.localFilePath.startsWith("http", ignoreCase = true)) {
                registerDirectStreamUrl(t, t.localFilePath)
            }
        }
        snapshot.explicitQueueTracks.forEach { t ->
            if (t.localFilePath.startsWith("http", ignoreCase = true)) {
                registerDirectStreamUrl(t, t.localFilePath)
            }
        }

        val ctx = createNewPlaybackContext(
            sourceType = snapshot.sourceType,
            sourceId = snapshot.sourceId,
            sourceTitle = snapshot.sourceTitle,
            tracks = restoredContextTracks,
            contextPosition = resolvedIdx
        )
        val smartMode = ShuffleMode.entries.firstOrNull {
            it.name.equals(snapshot.smartShuffleMode, ignoreCase = true)
        } ?: ShuffleMode.OFF

        synchronized(playerLock) {
            // Do not stomp an already-active user playback session
            if (currentPlayingTrackProvider() != null || isPlayingStateProvider()) return
            val hasSavedShuffleOrder = snapshot.isShuffle && snapshot.shuffledTrackIds.isNotEmpty()
            shuffleManager.setPlaybackContext(
                context = ctx,
                startIndex = resolvedIdx,
                shuffle = snapshot.isShuffle && !hasSavedShuffleOrder,
                shuffleMode = snapshot.advancedShuffleMode,
                forceReshuffle = false
            )
            if (hasSavedShuffleOrder) {
                val restoredOrder = shuffleManager.restoreShuffledFromTrackIds(
                    trackIds = snapshot.shuffledTrackIds,
                    position = snapshot.shuffledPosition,
                    advMode = snapshot.advancedShuffleMode,
                    smartMode = smartMode
                )
                if (!restoredOrder) {
                    if (smartMode != ShuffleMode.OFF && smartMode != ShuffleMode.ALL) {
                        shuffleManager.setShuffleMode(smartMode, targetTrack)
                    } else {
                        shuffleManager.setAdvancedShuffleMode(
                            snapshot.advancedShuffleMode.takeIf { it != com.anuj.obsidian.data.model.AdvancedShuffleMode.SHUFFLE_OFF }
                                ?: com.anuj.obsidian.data.model.AdvancedShuffleMode.SHUFFLE_ALL,
                            targetTrack
                        )
                    }
                }
            } else if (snapshot.isShuffle && smartMode != ShuffleMode.OFF && smartMode != ShuffleMode.ALL) {
                shuffleManager.setShuffleMode(smartMode, targetTrack)
            }
            shuffleManager.clearQueue()
            if (snapshot.explicitQueueTracks.isNotEmpty()) {
                shuffleManager.addToExplicitQueueEntries(
                    val manualIndices = snapshot.explicitQueueManuallyQueuedIndices.toSet()
                    snapshot.explicitQueueTracks.mapIndexed { index, track ->
                        track.toQueueEntry().copy(
                            isPlayNext = index < snapshot.explicitQueuePlayNextCount,
                            isManuallyQueued = index in manualIndices
                        )
                    }
                )
            }

            // If the saved current track isn't in the saved context (e.g. it came from the
            // explicit queue), contextPosition points at some other track — restore the
            // saved track itself instead of silently playing the wrong song.
            val selectedEntry = if (targetIndexInContext >= 0) {
                ctx.entries.getOrNull(resolvedIdx) ?: targetTrack.toQueueEntry()
            } else {
                targetTrack.toQueueEntry()
            }
            val clampedStartSec = snapshot.positionSec.coerceAtLeast(0f).let { pos ->
                val dur = selectedEntry.track.durationSeconds.toFloat()
                if (dur > 2f && pos >= dur) 0f else pos
            }
            val initialPosMs = (clampedStartSec * 1000f).toLong().coerceAtLeast(0L)
            applyRestoredStateLocked(
                snapshot.repeatMode,
                snapshot.autoplayMode,
                snapshot.speed.coerceIn(0.25f, 3.0f),
                snapshot.pitch.coerceIn(0.5f, 2.0f),
                selectedEntry,
                initialPosMs,
                clampedStartSec,
                autoPlay
            )
        }

        val entryToPrepare = synchronized(playerLock) { currentQueueEntryProvider() } ?: return
        val clampedStartSec = snapshot.positionSec.coerceAtLeast(0f).let { pos ->
            val dur = entryToPrepare.track.durationSeconds.toFloat()
            if (dur > 2f && pos >= dur) 0f else pos
        }
        if (autoPlay) {
            internalPlayQueueEntry(entryToPrepare, clampedStartSec, true)
        } else {
            onProgressCallbackProvider()?.invoke(clampedStartSec, entryToPrepare.track.durationSeconds)
            emitAuthoritativeState()
        }
        ObsidianPlaybackTileService.requestTileUpdate(context)
        ObsidianWidgetProvider.updateWidgetsFromSnapshot(context, entryToPrepare.track, isPlaying = autoPlay)
    }
}
