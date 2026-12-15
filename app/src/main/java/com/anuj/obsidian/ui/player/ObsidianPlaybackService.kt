package com.anuj.obsidian.ui.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.R
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.PlaybackLoadingType
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * =========================================================================================
 * Obsidian Playback Service (Media3 MediaSessionService)
 * =========================================================================================
 * EXPORTED STATUS: android:exported="true"
 * REASON:
 * Media3 MediaSessionService requires exported="true" so external system clients (Android Auto,
 * System Media Controls in notification shade/lock screen, Bluetooth AVRCP hardware headsets,
 * Google Assistant voice search intents, and WearOS) can bind to the service via the standard
 * `androidx.media3.session.MediaSessionService` and `MediaBrowserService` intent actions.
 *
 * SECURITY MODEL:
 * - Direct intent communication is constrained to standard Media3 Session commands and internal actions.
 * - MediaController access is gated through `onGetSession(controllerInfo)`, which enforces MediaSession
 *   token validation before returning the active player session instance.
 * =========================================================================================
 */
@OptIn(UnstableApi::class)
class ObsidianPlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private var customSessionCallback: PlaybackServiceSessionCallback? = null
    private var notificationProvider: MediaNotificationManager? = null
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianPlaybackService.serviceScope")
    )
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val artworkCoordinator by lazy {
        PlaybackServiceArtworkCoordinator(
            context = this,
            serviceScope = serviceScope,
            notificationProviderSupplier = { notificationProvider },
            scheduleCoalescedNotificationUpdate = { scheduleCoalescedNotificationUpdate() },
            forceUpdateNotification = { forceUpdateNotification() }
        )
    }
    @Volatile private var pendingCoalescedNotifUpdate: Boolean = false
    @Volatile private var isScreenPowerReceiverRegistered: Boolean = false

    private val screenPowerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Immediately disable visualizer PCM tapping & FFT work while screen is off;
                    // real-time audio playback continues uninterrupted.
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onScreenInteractiveChanged(false)
                }
                Intent.ACTION_SCREEN_ON -> {
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onScreenInteractiveChanged(true)
                }
                android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onPowerSaveModeChanged()
                }
            }
        }
    }

    private fun syncWakeLockWithPlaybackState(activePlayback: Boolean) {
        val wl = wakeLock ?: return
        try {
            if (activePlayback) {
                if (!wl.isHeld) {
                    // Bounded 2-hour wakelock strictly while actively playing or buffering
                    wl.acquire(2L * 60L * 60L * 1000L)
                }
            } else {
                if (wl.isHeld) {
                    wl.release()
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ObsidianPlaybackService", "WakeLock sync warning: ${e.message}")
        }
    }

    private var wrappedUnderlyingPlayer: Player? = null
    private var forwardingPlayerRef: Player? = null
    private val forwardingListeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()
    private val rawListenerDelegates = java.util.concurrent.ConcurrentHashMap<Player.Listener, Player.Listener>()
    @Volatile private var userRequestedStop: Boolean = false
    @Volatile internal var isNotificationForeground: Boolean = false
    @Volatile private var lastSyncedPlaybackState: Int? = null
    @Volatile private var lastSyncedIsPlaying: Boolean? = null
    @Volatile private var lastSyncedPlayWhenReady: Boolean? = null
    @Volatile private var lastSyncedCommands: Player.Commands? = null
    @Volatile private var lastSyncedTrackId: Long? = null
    @Volatile private var lastSyncedMetaKey: String? = null

    private fun detachRawListenersFrom(oldPlayer: Player?) {
        if (oldPlayer != null) {
            val delegates = rawListenerDelegates.values.toList()
            for (delegate in delegates) {
                runCatching { oldPlayer.removeListener(delegate) }
            }
        }
        rawListenerDelegates.clear()
    }

    companion object {
        const val ACTION_CLOSE_NOTIFICATION = "ACTION_CLOSE_NOTIFICATION"
        const val ACTION_CLOSE_APP = "com.anuj.obsidian.action.CLOSE_APP"
        const val ACTION_STOP = "com.anuj.obsidian.action.STOP"
        const val ACTION_PLAY_PAUSE = "com.anuj.obsidian.action.PLAY_PAUSE"
        const val ACTION_PREVIOUS = "com.anuj.obsidian.action.PREVIOUS"
        const val ACTION_NEXT = "com.anuj.obsidian.action.NEXT"
        const val ACTION_SHUFFLE = "com.anuj.obsidian.action.SHUFFLE"
        const val ACTION_REPEAT = "com.anuj.obsidian.action.REPEAT"
        const val ACTION_TOGGLE_FAVORITE = "com.anuj.obsidian.action.TOGGLE_FAVORITE"
        const val ACTION_FAST_FORWARD = "com.anuj.obsidian.action.FAST_FORWARD"
        const val ACTION_REWIND = "com.anuj.obsidian.action.REWIND"
        const val ACTION_SEEK_TO = "com.anuj.obsidian.action.SEEK_TO"
        const val EXTRA_SEEK_PERCENT = "com.anuj.obsidian.extra.SEEK_PERCENT"
        const val EXTRA_SEEK_POSITION_MS = "com.anuj.obsidian.extra.SEEK_POSITION_MS"
        const val DEFAULT_NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "obsidian_playback_channel"

        var actionCallback: ((String) -> Unit)? = null
        @Volatile
        var instance: ObsidianPlaybackService? = null

        fun isServiceNotificationActive(): Boolean {
            val svc = instance ?: return false
            return svc.isNotificationForeground && !svc.userRequestedStop
        }

        fun updateNotification() {
            instance?.forceUpdateNotification()
        }

        fun onLyricsStateChanged() {
            val svc = instance ?: return
            svc.notificationProvider?.invalidateLyricsState()
            svc.artworkCoordinator.invalidateLiveMetaCache()
            svc.forceUpdateNotification()
        }

        fun syncActivePlayer() {
            instance?.syncPlayerWithManager()
        }

        fun onPlaybackProgressTick(positionMs: Long) {
            instance?.handleProgressTick(positionMs)
        }
    }

    internal fun createBitmapLoader(): PlaybackServiceBitmapLoader = PlaybackServiceBitmapLoader(
        context = this,
        serviceScope = serviceScope,
        artworkCoordinator = artworkCoordinator,
        notificationProviderSupplier = { notificationProvider }
    )

    private fun createForwardingPlayer(rawPlayer: Player): Player {
        val wrapperPlayer = createObsidianForwardingPlayer(
            rawPlayer = rawPlayer,
            forwardingListeners = forwardingListeners,
            rawListenerDelegates = rawListenerDelegates,
            buildLiveSessionMediaMetadata = { track -> buildLiveSessionMediaMetadata(track) }
        )
        forwardingPlayerRef = wrapperPlayer
        return wrapperPlayer
    }

    @Volatile private var lastCustomButtonsShuffleState: Boolean? = null

    internal fun getPinnedArtworkTrack(): DownloadedTrack? =
        artworkCoordinator.getPinnedArtworkTrack()

    internal fun getPinnedArtworkBitmap(track: DownloadedTrack?): Bitmap? =
        artworkCoordinator.getPinnedArtworkBitmap(track)

    internal fun isTrackPinnedFallback(track: DownloadedTrack?): Boolean =
        track != null && artworkCoordinator.getPinnedArtworkBitmap(track) != null && artworkCoordinator.cachedArtIsFallback

    internal fun hasReadyEncodedArtworkFor(track: DownloadedTrack?): Boolean =
        artworkCoordinator.hasReadyEncodedArtworkFor(track)

    internal fun isArtworkLoadingFor(track: DownloadedTrack): Boolean =
        artworkCoordinator.isArtworkLoadingFor(track)

    internal fun onTrackArtworkLoaded(
        track: DownloadedTrack,
        bitmap: Bitmap,
        isFallback: Boolean = false,
        preEncodedJpegBytes: ByteArray? = null
    ) = artworkCoordinator.onTrackArtworkLoaded(track, bitmap, isFallback, preEncodedJpegBytes)

    internal fun buildLiveSessionMediaMetadata(cur: DownloadedTrack): androidx.media3.common.MediaMetadata =
        artworkCoordinator.buildLiveSessionMediaMetadata(cur)

    private fun buildMediaSessionExtras(): Bundle = Bundle().apply {
        putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS", true)
        putBoolean("android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT", true)
    }

    fun syncPlayerWithManager() {
        val runSync = Runnable {
            try {
                val currentExo = ObsidianApplication.getPlayerManagerOrNull()?.getExoPlayerOrNull() ?: return@Runnable
                val session = mediaSession
                if (session != null && wrappedUnderlyingPlayer !== currentExo) {
                    detachRawListenersFrom(wrappedUnderlyingPlayer)
                    wrappedUnderlyingPlayer = currentExo
                    session.player = createForwardingPlayer(currentExo)
                }
                refreshCustomButtonPreferences()
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.syncPlayerWithManager")
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runSync.run()
        } else {
            mainHandler.post(runSync)
        }
    }

    fun refreshCustomButtonPreferences() {
        val runRefresh = Runnable {
            val session = mediaSession ?: return@Runnable
            val buttons = getCustomLayoutButtons()
            runCatching {
                session.setSessionExtras(buildMediaSessionExtras())
                session.setMediaButtonPreferences(buttons)
                session.setCustomLayout(buttons)
                onUpdateNotification(session, true)
            }.onFailure {
                runCatching { session.setCustomLayout(buttons) }
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            runRefresh.run()
        } else {
            mainHandler.post(runRefresh)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        
        createNotificationChannel()
        
        // Initialize WakeLock
        try {
            val powerManager = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            wakeLock = powerManager?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Obsidian:PlaybackWakeLock")?.apply {
                setReferenceCounted(false)
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onCreate - attempt")
            
            android.util.Log.e("ObsidianPlaybackService", "Failed to create WakeLock", e)
        }
        
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        val rawPlayer = pm?.getExoPlayerOrNull()
        if (pm == null || rawPlayer == null) {
            android.util.Log.w("ObsidianPlaybackService", "playerManager unavailable during onCreate; stopping service safely")
            stopSelf()
            return
        }
        wrappedUnderlyingPlayer = rawPlayer
        val forwardingPlayer = createForwardingPlayer(rawPlayer)

        val pendingIntent = runCatching {
            com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
                context = this,
                requestCode = 0,
                resumeFromTile = false
            )
        }.onFailure { e ->
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onCreate - session PendingIntent")
            android.util.Log.e("ObsidianPlaybackService", "Failed to create session PendingIntent", e)
        }.getOrNull()

        val provider = MediaNotificationManager(this)
        notificationProvider = provider
        setMediaNotificationProvider(provider)

        val customLayout = getCustomLayoutButtons()

        val callback = PlaybackServiceSessionCallback(
            packageName = packageName,
            serviceScope = serviceScope,
            getCustomLayoutButtons = { getCustomLayoutButtons() },
            buildMediaSessionExtras = { buildMediaSessionExtras() },
            onToggleFavorite = { toggleCurrentTrackFavorite() },
            onDismissNotificationAndPause = { dismissNotificationAndPause() },
            onScheduleCoalescedNotificationUpdate = { scheduleCoalescedNotificationUpdate() },
            onForceUpdateNotification = { forceUpdateNotification() },
            onNotificationControllerPostConnect = {
                lastSyncedPlaybackState = null
                lastSyncedMetaKey = null
                forceUpdateNotification()
            }
        )
        customSessionCallback = callback

        val bitmapLoader = createBitmapLoader()

        mediaSession = try {
            MediaLibrarySession.Builder(this, forwardingPlayer, callback)
                .apply { if (pendingIntent != null) setSessionActivity(pendingIntent) }
                .setBitmapLoader(bitmapLoader)
                .setSessionExtras(buildMediaSessionExtras())
                .setMediaButtonPreferences(customLayout)
                .setCustomLayout(customLayout)
                .build()
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.onCreate - session fallback")
            MediaLibrarySession.Builder(this, forwardingPlayer, callback)
                .setId("obsidian_session_${System.currentTimeMillis()}")
                .apply { if (pendingIntent != null) setSessionActivity(pendingIntent) }
                .setBitmapLoader(bitmapLoader)
                .setSessionExtras(buildMediaSessionExtras())
                .setMediaButtonPreferences(customLayout)
                .setCustomLayout(customLayout)
                .build()
        }

        mediaSession?.let { session ->
            session.setSessionExtras(buildMediaSessionExtras())
            session.setMediaButtonPreferences(customLayout)
            session.setCustomLayout(customLayout)
            // CRITICAL for Media3 1.9.3 + OriginOS 6 (Android 15/16):
            // Registering the session with MediaSessionService binds the internal
            // mediaNotificationController so MediaSessionLegacyStub sees our custom
            // SessionCommands (ACTION_SHUFFLE, ACTION_CLOSE_NOTIFICATION) and publishes
            // them to platform PlaybackState.getCustomActions().
            runCatching { addSession(session) }
        }

        // Register lightweight screen-off & Battery Saver receiver so audio-thread visualizer tapping
        // suspends immediately whenever screen turns off or Battery Saver engages.
        runCatching {
            val pmPower = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            if (pmPower != null) {
                com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onScreenInteractiveChanged(pmPower.isInteractive)
            }
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                screenPowerReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isScreenPowerReceiverRegistered = true
        }.onFailure {
            android.util.Log.w("ObsidianPlaybackService", "Screen/power receiver registration warning: ${it.message}")
        }
    }

    private fun buildCustomLayoutButtons(isShuffle: Boolean): ImmutableList<CommandButton> {
        val shuffleIcon = if (isShuffle) R.drawable.ic_notif_shuffle_on else R.drawable.ic_notif_shuffle_off
        val shuffleCommand = CommandButton.Builder(
            if (isShuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF
        )
            .setSessionCommand(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            .setCustomIconResId(shuffleIcon)
            .setDisplayName(if (isShuffle) "Shuffle On" else "Shuffle Off")
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build()

        val closeCommand = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setSessionCommand(SessionCommand(ACTION_CLOSE_NOTIFICATION, Bundle.EMPTY))
            .setCustomIconResId(R.drawable.ic_notif_close)
            .setDisplayName("Close")
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build()

        return ImmutableList.of(shuffleCommand, closeCommand)
    }

    private val cachedButtonsShuffleOn: ImmutableList<CommandButton> by lazy { buildCustomLayoutButtons(true) }
    private val cachedButtonsShuffleOff: ImmutableList<CommandButton> by lazy { buildCustomLayoutButtons(false) }

    fun getCustomLayoutButtons(): ImmutableList<CommandButton> {
        val isShuffle = try {
            ObsidianApplication.getPlayerManagerOrNull()?.isShuffleEnabled() ?: false
        } catch (e: Exception) {
            android.util.Log.w("ObsidianPlaybackService", "Failed reading shuffle state for custom layout: ${e.message}")
            false
        }
        return if (isShuffle) cachedButtonsShuffleOn else cachedButtonsShuffleOff
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                enableVibration(false)
                enableLights(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val playerManager = ObsidianApplication.getPlayerManagerOrNull()
        if (playerManager == null) {
            userRequestedStop = true
            runCatching { stopSelf() }
            super.onTaskRemoved(rootIntent)
            return
        }
        runCatching {
            playerManager.buildSessionSnapshot()?.let { snap ->
                ObsidianApplication.getRepositoryOrNull()?.savePlaybackSessionSnapshot(snap, urgent = true)
            }
        }
        val isActivePlayback = playerManager.isPlaying() ||
            playerManager.playWhenReady() ||
            playerManager.getCurrentLoadingType() != PlaybackLoadingType.NONE
        val hasActiveDownloads = com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry.hasActiveDownloads()
        if (!isActivePlayback && !hasActiveDownloads) {
            userRequestedStop = true
            mainHandler.post {
                runCatching { stopSelf() }
            }
            super.onTaskRemoved(rootIntent)
        }
        // When actively playing, buffering, transitioning tracks, or downloading, do NOT call
        // super.onTaskRemoved() — MediaSessionService's default calls stopSelf() during brief
        // inter-track transitions, which would silently kill playback.
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaSession
    }

    private fun recoverColdSessionAndDispatch(action: String) {
        serviceScope.launch {
            val snap = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { ObsidianApplication.getRepositoryOrNull()?.restorePlaybackSessionSnapshot() }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrNull()
            }
            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return@launch
            if (snap?.currentTrack != null) {
                pm.restoreSessionSnapshot(snap, autoPlay = true)
                when (action) {
                    ACTION_NEXT -> pm.skipToNext()
                    ACTION_PREVIOUS -> pm.skipToPrevious(forceSkip = true)
                    ACTION_SHUFFLE -> {
                        pm.toggleShuffle()
                        refreshCustomButtonPreferences()
                    }
                    ACTION_TOGGLE_FAVORITE -> toggleCurrentTrackFavorite()
                }
                forceUpdateNotification()
                ObsidianPlaybackTileService.requestTileUpdate(this@ObsidianPlaybackService)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incomingAction = intent?.action
        if (incomingAction == ACTION_STOP || incomingAction == ACTION_CLOSE_NOTIFICATION) {
            // Promote briefly if required by startForegroundService contract before immediate dismissal
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    val notification = buildInitialMediaNotification()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            DEFAULT_NOTIFICATION_ID,
                            notification,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(DEFAULT_NOTIFICATION_ID, notification)
                    }
                }
            }
            actionCallback?.invoke(incomingAction)
            dismissNotificationAndPause()
            return START_NOT_STICKY
        }

        cancelPendingDismissRunnable()
        userRequestedStop = false
        val cmdStartNs = System.nanoTime()

        val isCustomTransportAction = incomingAction == ACTION_PLAY_PAUSE ||
            incomingAction == ACTION_PREVIOUS ||
            incomingAction == ACTION_NEXT ||
            incomingAction == ACTION_FAST_FORWARD ||
            incomingAction == ACTION_REWIND ||
            incomingAction == ACTION_SEEK_TO ||
            incomingAction == ACTION_SHUFFLE ||
            incomingAction == ACTION_TOGGLE_FAVORITE ||
            incomingAction == ACTION_REPEAT

        // Cold start: satisfy Android O+ startForegroundService() contract immediately.
        // Warm foreground service: dispatch transport action FIRST with 0ms pre-rebuild latency!
        if (!isNotificationForeground) {
            val initialNotif = buildInitialMediaNotification()
            promoteForegroundNotification(initialNotif)
        }

        incomingAction?.let { action ->
            val pm = ObsidianApplication.getPlayerManagerOrNull()
            if (pm == null) {
                android.util.Log.w("ObsidianPlaybackService", "Ignoring onStartCommand($action): playerManager unavailable")
                stopForegroundAndSelfSafely()
                return START_NOT_STICKY
            }
            val curTrack = pm.getCurrentTrack()
            val hasTrack = curTrack != null
            when (action) {
                ACTION_STOP, ACTION_CLOSE_NOTIFICATION -> {
                    actionCallback?.invoke(action)
                    dismissNotificationAndPause()
                    return START_NOT_STICKY
                }
                ACTION_PLAY_PAUSE -> {
                    if (hasTrack) {
                        pm.togglePlayPause()
                        val liveTrack = pm.getCurrentTrack() ?: curTrack
                        val liveDurSec = pm.getDurationSeconds()
                        val durMs = if (liveDurSec > 0) liveDurSec * 1000L else liveTrack.durationSeconds.coerceAtLeast(1) * 1000L
                        ObsidianWidgetProvider.updateProgressTickIfNeeded(
                            context = this,
                            track = liveTrack,
                            positionMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L),
                            durationMs = durMs,
                            isPlaying = pm.isPlaying() || pm.playWhenReady(),
                            force = true
                        )
                        mainHandler.post { ObsidianPlaybackTileService.requestTileUpdate(this) }
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_PREVIOUS -> {
                    if (hasTrack) {
                        pm.skipToPrevious()
                        mainHandler.post { ObsidianPlaybackTileService.requestTileUpdate(this) }
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_NEXT -> {
                    if (hasTrack) {
                        pm.skipToNext()
                        mainHandler.post { ObsidianPlaybackTileService.requestTileUpdate(this) }
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_SEEK_TO -> {
                    if (hasTrack) {
                        val liveDurSec = pm.getDurationSeconds()
                        val durMs = if (liveDurSec > 0) liveDurSec * 1000L else curTrack.durationSeconds.coerceAtLeast(1) * 1000L
                        val targetMs = ObsidianWidgetActionReceiver.computeSeekTargetMs(
                            durationMs = durMs,
                            seekPercent = intent?.getFloatExtra(EXTRA_SEEK_PERCENT, -1f) ?: -1f,
                            explicitPositionMs = intent?.getLongExtra(EXTRA_SEEK_POSITION_MS, -1L) ?: -1L
                        )
                        if (targetMs >= 0L) {
                            pm.seekTo(targetMs / 1000f, isScrubbing = false)
                        }
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_FAST_FORWARD -> {
                    if (hasTrack) {
                        val liveDurSec = pm.getDurationSeconds()
                        val durMs = if (liveDurSec > 0) liveDurSec * 1000L else curTrack.durationSeconds.coerceAtLeast(1) * 1000L
                        val curPos = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L)
                        val maxSafe = if (durMs > 1_500L) durMs - 1_500L else durMs
                        val newPos = if (maxSafe > 0L) (curPos + 10_000L).coerceAtMost(maxSafe) else curPos + 10_000L
                        pm.seekTo(newPos / 1000f, isScrubbing = false)
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_REWIND -> {
                    if (hasTrack) {
                        val curPos = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L)
                        val newPos = (curPos - 10_000L).coerceAtLeast(0L)
                        pm.seekTo(newPos / 1000f, isScrubbing = false)
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_SHUFFLE -> {
                    if (hasTrack) {
                        pm.toggleShuffle()
                        ObsidianWidgetProvider.updateToggleControlsImmediate(
                            context = this,
                            isShuffle = runCatching { pm.isShuffleEnabled() }.getOrDefault(false),
                            isFavorite = curTrack.isFavorite
                        )
                        refreshCustomButtonPreferences()
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_TOGGLE_FAVORITE -> {
                    if (hasTrack) {
                        toggleCurrentTrackFavorite()
                    } else {
                        recoverColdSessionAndDispatch(action)
                    }
                }
                ACTION_REPEAT -> {
                    pm.cycleAutoplayMode()
                    refreshCustomButtonPreferences()
                }
            }
            val dispatchLatencyMs = (System.nanoTime() - cmdStartNs) / 1_000_000L
            com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                action = action,
                latencyMs = dispatchLatencyMs
            )
            // Custom transport actions are already executed authoritatively on AudioPlayerManager above;
            // invoking actionCallback for them would double-toggle shuffle/repeat or double-seek.
            if (!isCustomTransportAction) {
                actionCallback?.invoke(action)
            }
        }

        // Sync WakeLock strictly with active playback state (never hold 10h wakelock while paused)
        val pmNow = ObsidianApplication.getPlayerManagerOrNull()
        val isActiveNow = pmNow != null && (pmNow.isPlaying() || pmNow.playWhenReady() || pmNow.getExoPlayerPlaybackState() == Player.STATE_BUFFERING)
        syncWakeLockWithPlaybackState(isActiveNow)

        // Only delegate to super.onStartCommand for standard Media3 intents (not already-handled custom actions)
        if (!isCustomTransportAction) {
            runCatching { super.onStartCommand(intent, flags, startId) }
        }
        // Single coalesced live session + notification refresh (collapses burst callbacks into 1 rebuild)
        scheduleCoalescedNotificationUpdate()
        return START_STICKY
    }

    private fun promoteForegroundNotification(notification: android.app.Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    DEFAULT_NOTIFICATION_ID,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(DEFAULT_NOTIFICATION_ID, notification)
            }
            isNotificationForeground = true
            true
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.promoteForegroundNotification")
            runCatching {
                val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(DEFAULT_NOTIFICATION_ID, notification)
            }
            false
        }
    }

    @Volatile
    private var lastNotificationTickCheckMs: Long = 0L
    @Volatile
    private var lastPowerInteractiveCheckMs: Long = 0L
    private val cachedPowerManager: android.os.PowerManager? by lazy {
        runCatching { getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager }.getOrNull()
    }

    fun handleProgressTick(positionMs: Long) {
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (!com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.isScreenInteractive) {
            if (nowElapsed - lastPowerInteractiveCheckMs < 2_000L) return
            lastPowerInteractiveCheckMs = nowElapsed
            val pmInteractive = runCatching { cachedPowerManager?.isInteractive }.getOrNull() ?: false
            if (!pmInteractive) return
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onScreenInteractiveChanged(true)
        }
        if (nowElapsed - lastNotificationTickCheckMs < 200L) return
        lastNotificationTickCheckMs = nowElapsed

        val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return
        val track = pm.getCurrentTrack() ?: return
        val durSec = pm.getDurationSeconds()
        val durMs = if (durSec > 0) durSec * 1000L else track.durationSeconds.coerceAtLeast(1) * 1000L
        val isPlaying = pm.isPlaying() || pm.playWhenReady()
        val provider = notificationProvider
        val subtitleChanged = provider?.hasNotificationDisplayChanged(positionMs) == true
        ObsidianWidgetProvider.updateProgressTickIfNeeded(
            context = this,
            track = track,
            positionMs = positionMs,
            durationMs = durMs,
            isPlaying = isPlaying,
            force = false
        )
        if (subtitleChanged) {
            forceUpdateNotification()
        }
    }

    fun toggleCurrentTrackFavorite() {
        val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return
        val cur = pm.getCurrentTrack() ?: return
        val optimistic = cur.copy(isFavorite = !cur.isFavorite)
        pm.updateTrackMetadataOnly(optimistic)
        ObsidianWidgetProvider.updateToggleControlsImmediate(
            context = this,
            isShuffle = runCatching { pm.isShuffleEnabled() }.getOrDefault(false),
            isFavorite = optimistic.isFavorite
        )
        serviceScope.launch(Dispatchers.IO) {
            val saved = runCatching { ObsidianApplication.getRepositoryOrNull()?.toggleFavorite(cur) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrNull()
            if (saved != null) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    pm.updateTrackMetadataOnly(saved)
                }
            }
        }
    }

    private val coalescedNotifRunnable = Runnable {
        pendingCoalescedNotifUpdate = false
        executeNotificationUpdateNow()
    }

    private fun scheduleCoalescedNotificationUpdate() {
        if (pendingCoalescedNotifUpdate) return
        pendingCoalescedNotifUpdate = true
        mainHandler.post(coalescedNotifRunnable)
    }

    private fun forceUpdateNotification() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            if (pendingCoalescedNotifUpdate) {
                mainHandler.removeCallbacks(coalescedNotifRunnable)
                pendingCoalescedNotifUpdate = false
            }
            executeNotificationUpdateNow()
        } else {
            scheduleCoalescedNotificationUpdate()
        }
    }

    private fun executeNotificationUpdateNow() {
        val session = mediaSession ?: return
        try {
            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return
            val currentExo = pm.getExoPlayerOrNull() ?: return
            if (wrappedUnderlyingPlayer !== currentExo) {
                detachRawListenersFrom(wrappedUnderlyingPlayer)
                wrappedUnderlyingPlayer = currentExo
                session.player = createForwardingPlayer(currentExo)
                lastCustomButtonsShuffleState = null
                lastSyncedPlaybackState = null
                lastSyncedIsPlaying = null
                lastSyncedPlayWhenReady = null
                lastSyncedCommands = null
            }
            val shuffleNow = runCatching { pm.isShuffleEnabled() }.getOrDefault(false)
            if (lastCustomButtonsShuffleState != shuffleNow) {
                lastCustomButtonsShuffleState = shuffleNow
                val customButtons = getCustomLayoutButtons()
                runCatching {
                    session.setSessionExtras(buildMediaSessionExtras())
                    session.setMediaButtonPreferences(customButtons)
                }
                session.setCustomLayout(customButtons)
            }
            val activePlayer = forwardingPlayerRef ?: session.player
            val curPlaybackState = activePlayer.playbackState
            val curIsPlaying = activePlayer.isPlaying
            val curPlayWhenReady = activePlayer.playWhenReady
            val curCommands = activePlayer.availableCommands
            val stateChanged = curPlaybackState != lastSyncedPlaybackState ||
                curIsPlaying != lastSyncedIsPlaying ||
                curPlayWhenReady != lastSyncedPlayWhenReady ||
                curCommands != lastSyncedCommands
            val curTrack = pm.getCurrentTrack()
            val trackChanged = curTrack?.id != lastSyncedTrackId
            val liveMeta = curTrack?.let { buildLiveSessionMediaMetadata(it) }
            val curMetaKey = artworkCoordinator.cachedLiveMetaKey
            val metadataChanged = curTrack != null && (trackChanged || curMetaKey != lastSyncedMetaKey)

            val eventFlagsBuilder = androidx.media3.common.FlagSet.Builder()
            if (stateChanged) {
                lastSyncedPlaybackState = curPlaybackState
                lastSyncedIsPlaying = curIsPlaying
                lastSyncedPlayWhenReady = curPlayWhenReady
                lastSyncedCommands = curCommands
                eventFlagsBuilder.add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
                eventFlagsBuilder.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
                eventFlagsBuilder.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                eventFlagsBuilder.add(Player.EVENT_IS_PLAYING_CHANGED)
                for (listener in forwardingListeners) {
                    runCatching { listener.onAvailableCommandsChanged(curCommands) }
                    runCatching { listener.onPlaybackStateChanged(curPlaybackState) }
                    runCatching {
                        listener.onPlayWhenReadyChanged(
                            curPlayWhenReady,
                            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                        )
                    }
                    runCatching { listener.onIsPlayingChanged(curIsPlaying) }
                }
            }
            if (curTrack != null && liveMeta != null && metadataChanged) {
                lastSyncedTrackId = curTrack.id
                lastSyncedMetaKey = curMetaKey
                if (trackChanged) {
                    eventFlagsBuilder.add(Player.EVENT_TIMELINE_CHANGED)
                    eventFlagsBuilder.add(Player.EVENT_MEDIA_ITEM_TRANSITION)
                    val liveItem = activePlayer.currentMediaItem
                    val liveTimeline = activePlayer.currentTimeline
                    for (listener in forwardingListeners) {
                        runCatching {
                            listener.onTimelineChanged(liveTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                        }
                        runCatching {
                            listener.onMediaItemTransition(liveItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                        }
                    }
                }
                eventFlagsBuilder.add(Player.EVENT_MEDIA_METADATA_CHANGED)
                for (listener in forwardingListeners) {
                    runCatching { listener.onMediaMetadataChanged(liveMeta) }
                }
            }
            val flags = eventFlagsBuilder.build()
            if (flags.size() > 0) {
                val events = Player.Events(flags)
                for (listener in forwardingListeners) {
                    runCatching { listener.onEvents(activePlayer, events) }
                }
            }
            val activeNow = curIsPlaying || curPlayWhenReady
            if (activeNow) {
                userRequestedStop = false
                cancelPendingDismissRunnable()
            }
            // Dynamically hold WakeLock strictly while actively playing or requested to play; always release on pause/idle
            syncWakeLockWithPlaybackState(activeNow)

            val provider = notificationProvider ?: MediaNotificationManager(this).also { notificationProvider = it }
            val shouldDisplayNotification = !userRequestedStop && (activeNow || curTrack != null)
            var wasJustPromoted = false
            if (shouldDisplayNotification && !isNotificationForeground) {
                val liveNotif = provider.buildNotification(session).notification
                wasJustPromoted = promoteForegroundNotification(liveNotif)
                runCatching { onUpdateNotification(session, true) }
            }
            if (!provider.hasActionFactory()) {
                runCatching { onUpdateNotification(session, shouldDisplayNotification) }
            } else if (shouldDisplayNotification) {
                provider.pushLiveNotificationUpdate(session, forceDirectNotify = wasJustPromoted)
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.forceUpdateNotification - attempt")
        }
    }

    @Volatile
    private var pendingDismissRunnable: Runnable? = null

    private fun cancelPendingDismissRunnable() {
        val pending = pendingDismissRunnable
        if (pending != null) {
            pendingDismissRunnable = null
            mainHandler.removeCallbacks(pending)
        }
    }

    private fun stopForegroundAndSelfSafely() {
        isNotificationForeground = false
        mainHandler.post {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            runCatching { nm?.cancel(DEFAULT_NOTIFICATION_ID) }
            runCatching { stopSelf() }
        }
    }

    fun dismissNotificationAndPause() {
        val wasAlreadyStopping = userRequestedStop
        userRequestedStop = true
        isNotificationForeground = false
        ObsidianApplication.getPlayerManagerOrNull()?.pause()
        
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.dismissNotificationAndPause - attempt")
            
            android.util.Log.e("ObsidianPlaybackService", "Failed to release WakeLock inside dismissNotificationAndPause", e)
        }

        cancelPendingDismissRunnable()
        val dismissRunnable = Runnable {
            pendingDismissRunnable = null
            if (!userRequestedStop) {
                return@Runnable
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                .onFailure { com.anuj.obsidian.ObsidianCrashLogger.logException(it, "ObsidianPlaybackService.stopForeground") }
            
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            runCatching { notificationManager?.cancel(DEFAULT_NOTIFICATION_ID) }

            // Broadcast close app event once to terminate activity without re-triggering dismiss receivers
            if (!wasAlreadyStopping) {
                try {
                    val closeAppIntent = Intent(ACTION_CLOSE_APP).apply {
                        setPackage(packageName)
                    }
                    sendBroadcast(closeAppIntent)
                } catch (e: Exception) {
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.broadcastCloseApp - attempt")
                }
            }

            runCatching { stopSelf() }
                .onFailure { com.anuj.obsidian.ObsidianCrashLogger.logException(it, "ObsidianPlaybackService.stopSelf") }
        }
        pendingDismissRunnable = dismissRunnable
        mainHandler.post(dismissRunnable)
    }

    /**
     * Safe shutdown path for "remove queue completely".
     * Sets userRequestedStop, cancels pending dismiss/coalesced runnables,
     * releases wakelock, and stops foreground/notification/self without ACTION_CLOSE_APP.
     */
    fun safeStopPlayback() {
        userRequestedStop = true
        isNotificationForeground = false
        pendingCoalescedNotifUpdate = false
        cancelPendingDismissRunnable()
        mainHandler.removeCallbacks(coalescedNotifRunnable)
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "ObsidianPlaybackService.safeStopPlayback - wakeLock")
        }
        stopForegroundAndSelfSafely()
    }

    override fun onDestroy() {
        isNotificationForeground = false
        pendingCoalescedNotifUpdate = false
        mainHandler.removeCallbacksAndMessages(null)
        if (isScreenPowerReceiverRegistered) {
            runCatching { unregisterReceiver(screenPowerReceiver) }
            isScreenPowerReceiverRegistered = false
        }
        artworkCoordinator.clear()
        if (instance == this) instance = null
        actionCallback = null
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        runCatching {
            pm?.buildSessionSnapshot()?.let { snap ->
                ObsidianApplication.getRepositoryOrNull()?.savePlaybackSessionSnapshot(snap, urgent = true)
            }
        }
        val shouldPauseAndReleaseDsp = userRequestedStop || pm == null || (
            !pm.isPlaying() &&
                !pm.playWhenReady() &&
                pm.getCurrentLoadingType() == PlaybackLoadingType.NONE
            )
        if (shouldPauseAndReleaseDsp) {
            runCatching { pm?.pause() }
        }
        detachRawListenersFrom(wrappedUnderlyingPlayer)
        wrappedUnderlyingPlayer = null
        forwardingPlayerRef = null
        forwardingListeners.clear()
        
        syncWakeLockWithPlaybackState(false)
        isNotificationForeground = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }

        runCatching { notificationProvider?.release() }
        notificationProvider = null
        runCatching { customSessionCallback?.cleanup() }
        customSessionCallback = null
        runCatching {
            mediaSession?.let { session ->
                runCatching { removeSession(session) }
                session.release()
            }
        }
        mediaSession = null
        if (shouldPauseAndReleaseDsp) {
            runCatching { com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer.detachAudioSession() }
            runCatching { com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.detachAudioSession() }
            runCatching { com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.onPlaybackStateChanged(com.anuj.obsidian.ui.visualizer.AudioPlaybackState.STOPPED) }
            runCatching { com.anuj.obsidian.ui.dsp.ObsidianDspEngine.releaseAudioEffects() }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    internal fun dispatchMediaButtonKeyEventForTesting(keyEvent: android.view.KeyEvent): Boolean {
        return customSessionCallback?.handleMediaButtonKeyEvent(keyEvent) == true
    }

    private fun buildInitialMediaNotification(): android.app.Notification {
        val session = mediaSession
        if (session != null) {
            runCatching {
                val buttons = getCustomLayoutButtons()
                session.setMediaButtonPreferences(buttons)
                session.setCustomLayout(buttons)
                val provider = notificationProvider ?: MediaNotificationManager(this).also { notificationProvider = it }
                return provider.buildNotification(session).notification
            }
        }
        return buildFallbackInitialMediaNotification(
            context = this,
            mediaSession = session,
            serviceScope = serviceScope,
            onArtworkDecodedForCurrentTrack = { forceUpdateNotification() }
        )
    }
}
