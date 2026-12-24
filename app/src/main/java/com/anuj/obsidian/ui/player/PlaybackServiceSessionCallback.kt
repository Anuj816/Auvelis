package com.anuj.obsidian.ui.player

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
internal class PlaybackServiceSessionCallback(
    private val packageName: String,
    private val serviceScope: CoroutineScope,
    private val getCustomLayoutButtons: () -> ImmutableList<CommandButton>,
    private val buildMediaSessionExtras: () -> Bundle,
    private val onToggleFavorite: () -> Unit,
    private val onDismissNotificationAndPause: () -> Unit,
    private val onScheduleCoalescedNotificationUpdate: () -> Unit,
    private val onForceUpdateNotification: () -> Unit,
    private val onNotificationControllerPostConnect: () -> Unit
) : MediaLibrarySession.Callback {

    private val mediaButtonDispatcher = PlaybackServiceMediaButtonHandler(
        onStateChanged = { onScheduleCoalescedNotificationUpdate() }
    )

    private val appSpecificActions = setOf(
        ObsidianPlaybackService.ACTION_SHUFFLE,
        ObsidianPlaybackService.ACTION_REPEAT,
        ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE,
        ObsidianPlaybackService.ACTION_FAST_FORWARD,
        ObsidianPlaybackService.ACTION_REWIND,
        ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION,
        ObsidianPlaybackService.ACTION_CLOSE_APP,
        ObsidianPlaybackService.ACTION_STOP
    )

    fun cleanup() {
        mediaButtonDispatcher.cleanup()
    }

    internal fun handleMediaButtonKeyEvent(keyEvent: KeyEvent): Boolean =
        mediaButtonDispatcher.handleMediaButtonKeyEvent(keyEvent)

    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        intent: Intent
    ): Boolean {
        val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
        }
        if (keyEvent != null && handleMediaButtonKeyEvent(keyEvent)) {
            return true
        }
        return super.onMediaButtonEvent(session, controllerInfo, intent)
    }

    internal fun isTrustedLifecycleController(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): Boolean {
        if (controller.packageName == packageName) return true
        if (controller.uid == Process.myUid() || controller.uid == Process.SYSTEM_UID) return true
        if (session.isMediaNotificationController(controller) ||
            session.isAutomotiveController(controller) ||
            session.isAutoCompanionController(controller)
        ) return true
        val pkg = controller.packageName
        return pkg == "com.android.systemui" || pkg == "com.android.bluetooth"
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): MediaSession.ConnectionResult {
        val connectionResult = super.onConnect(session, controller)
        val trusted = isTrustedLifecycleController(session, controller)
        val sessionCmdBuilder = connectionResult.availableSessionCommands.buildUpon()
        if (trusted) {
            // App-specific commands (shuffle/repeat/favorite/seek/stop/close) are only advertised to
            // trusted controllers; onCustomCommand enforces the same check at execution time.
            sessionCmdBuilder
                .add(SessionCommand(ObsidianPlaybackService.ACTION_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_FAST_FORWARD, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_REWIND, Bundle.EMPTY))
                // Only expose destructive stop/close lifecycle commands to trusted app/SystemUI controllers
                .add(SessionCommand(ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_CLOSE_APP, Bundle.EMPTY))
                .add(SessionCommand(ObsidianPlaybackService.ACTION_STOP, Bundle.EMPTY))
        }
        val sessionCommands = sessionCmdBuilder.build()

        val playerCommands = connectionResult.availablePlayerCommands.buildUpon()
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

        val customLayout = getCustomLayoutButtons()

        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(playerCommands)
            .setSessionExtras(buildMediaSessionExtras())
            .setMediaButtonPreferences(customLayout)
            .setCustomLayout(customLayout)
            .build()
    }

    override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
        super.onPostConnect(session, controller)
        runCatching {
            val buttons = getCustomLayoutButtons()
            val extras = buildMediaSessionExtras()
            session.setSessionExtras(controller, extras)
            session.setSessionExtras(extras)
            session.setMediaButtonPreferences(controller, buttons)
            session.setMediaButtonPreferences(buttons)
            session.setCustomLayout(controller, buttons)
            session.setCustomLayout(buttons)
            if (session.isMediaNotificationController(controller)) {
                onNotificationControllerPostConnect()
            }
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle
    ): ListenableFuture<SessionResult> {
        val action = customCommand.customAction
        if (action in appSpecificActions && !isTrustedLifecycleController(session, controller)) {
            Log.w(
                "ObsidianPlaybackService",
                "Rejected unauthorized custom command '$action' from ${controller.packageName} (uid=${controller.uid})"
            )
            return SettableFuture.create<SessionResult>().apply {
                set(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
        }
        when (action) {
            ObsidianPlaybackService.ACTION_SHUFFLE -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull()
                    ?: return SettableFuture.create<SessionResult>().apply {
                        set(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                playerManager.toggleShuffle()
                val buttons = getCustomLayoutButtons()
                runCatching { session.setMediaButtonPreferences(buttons) }
                session.setCustomLayout(buttons)
                onForceUpdateNotification()
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            ObsidianPlaybackService.ACTION_REPEAT -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull()
                    ?: return SettableFuture.create<SessionResult>().apply {
                        set(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                playerManager.cycleAutoplayMode()
                onScheduleCoalescedNotificationUpdate()
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE -> {
                onToggleFavorite()
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION,
            ObsidianPlaybackService.ACTION_STOP,
            ObsidianPlaybackService.ACTION_CLOSE_APP -> {
                onDismissNotificationAndPause()
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            ObsidianPlaybackService.ACTION_FAST_FORWARD -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull()
                    ?: return SettableFuture.create<SessionResult>().apply {
                        set(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                playerManager.withPlayer {
                    val currentPos = currentPosition
                    val dur = duration
                    val newPos = (currentPos + 10000L).coerceAtMost(if (dur > 0) dur else Long.MAX_VALUE)
                    seekTo(newPos)
                }
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            ObsidianPlaybackService.ACTION_REWIND -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull()
                    ?: return SettableFuture.create<SessionResult>().apply {
                        set(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                playerManager.withPlayer {
                    val currentPos = currentPosition
                    val newPos = (currentPos - 10000L).coerceAtLeast(0L)
                    seekTo(newPos)
                }
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }

            else -> {
                Log.w(
                    "ObsidianPlaybackService",
                    "Rejected unsupported custom command '$action' from ${controller.packageName}"
                )
                return SettableFuture.create<SessionResult>().apply {
                    set(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                }
            }
        }
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> {
        return SettableFuture.create<LibraryResult<MediaItem>>().apply {
            set(ObsidianMediaLibraryTree.buildRootItem(params))
        }
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                future.set(ObsidianMediaLibraryTree.getChildren(parentId, page, pageSize, params))
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onGetChildren")
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val future = SettableFuture.create<LibraryResult<MediaItem>>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                future.set(ObsidianMediaLibraryTree.getItem(mediaId))
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onGetItem")
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> {
        session.notifySearchResultChanged(browser, query, 10, params)
        return SettableFuture.create<LibraryResult<Void>>().apply {
            set(LibraryResult.ofVoid(params))
        }
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                future.set(ObsidianMediaLibraryTree.searchTracks(query, page, pageSize, params))
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onGetSearchResult")
                future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>
    ): ListenableFuture<MutableList<MediaItem>> {
        val future = SettableFuture.create<MutableList<MediaItem>>()
        // onAddMediaItems starts playback as a side effect; only trusted/automotive
        // controllers may trigger that. Everyone else gets their items back untouched.
        if (!isTrustedLifecycleController(mediaSession, controller)) {
            future.set(mediaItems)
            return future
        }
        serviceScope.launch(Dispatchers.IO) {
            try {
                val resolved = ObsidianMediaLibraryTree.resolveAndPlayMediaItems(mediaItems)
                future.set(resolved.toMutableList())
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(false)
                throw ce
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onAddMediaItems")
                future.set(mediaItems)
            }
        }
        return future
    }
}
