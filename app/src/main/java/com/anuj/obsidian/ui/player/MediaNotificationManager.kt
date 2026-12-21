package com.anuj.obsidian.ui.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import coil.imageLoader
import coil.request.ImageRequest
import com.anuj.obsidian.MainActivity
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.R
import com.anuj.obsidian.audio.lyrics.SyncedLyricLine
import com.anuj.obsidian.audio.lyrics.SyncedLyricsParser
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Notification Player for Obsidian Audio Engine (Media3 1.6+).
 *
 * Uses [MediaNotification.ActionFactory] so Media3 binds transport & custom overflow
 * buttons directly into the SystemUI / OriginOS / OneUI / Pixel media card slots,
 * while maintaining PendingIntent fallbacks for synchronous foreground startup.
 * Supports live synced lyrics display with automatic fallback to audio tag info.
 */
@OptIn(UnstableApi::class)
class MediaNotificationManager(
    private val context: Context
) : MediaNotification.Provider {

    private val notificationManager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private val artworkLock = Any()
    private val lyricsLock = Any()
    private var currentTrackKey: String? = null
    private var currentBitmap: Bitmap? = null
    private var currentBitmapIsFallback: Boolean = false
    private var imageLoadJob: Job? = null
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("MediaNotificationManager")
    )
    private var activeCallback: MediaNotification.Provider.Callback? = null
    private var lastActionFactory: MediaNotification.ActionFactory? = null

    private var widgetUpdateJob: Job? = null
    @Volatile
    private var lastPushedNotificationSignature: String? = null

    fun hasActionFactory(): Boolean = lastActionFactory != null

    internal fun getCurrentArtworkBitmap(track: DownloadedTrack?): Bitmap? {
        if (track == null) return null
        val key = computeTrackKey(track) ?: return null
        return synchronized(artworkLock) {
            if (key == currentTrackKey && !currentBitmapIsFallback) {
                currentBitmap?.takeIf { !it.isRecycled }
            } else {
                null
            }
        }
    }

    internal fun onTrackArtworkReady(track: DownloadedTrack, bitmap: Bitmap, isFallback: Boolean = false) {
        if (bitmap.isRecycled) return
        val key = computeTrackKey(track) ?: return
        synchronized(artworkLock) {
            if (key == currentTrackKey && (currentBitmap == null || currentBitmapIsFallback || !isFallback)) {
                currentBitmap = bitmap
                currentBitmapIsFallback = isFallback
                lastPushedNotificationSignature = null
            }
        }
    }

    internal fun pushLiveNotificationUpdate(mediaSession: MediaSession, forceDirectNotify: Boolean = false) {
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        val curTrack = pm?.getCurrentTrack()
        val trackKey = computeTrackKey(curTrack)
        val isPlayingNow = (pm?.isPlaying() == true || pm?.playWhenReady() == true) && curTrack != null
        val isShuffleNow = runCatching { pm?.isShuffleEnabled() == true }.getOrDefault(false)
        val (artGenBefore, isFbBefore, sameTrackBefore) = synchronized(artworkLock) {
            Triple(
                currentBitmap?.takeIf { !it.isRecycled && trackKey == currentTrackKey }?.generationId ?: 0,
                currentBitmapIsFallback,
                currentTrackKey == trackKey
            )
        }
        val sig = "$trackKey|$isPlayingNow|$isShuffleNow|${curTrack?.isFavorite ?: false}|${lastRenderedBaseSubtitle.orEmpty()}|$artGenBefore|$isFbBefore"

        if (!forceDirectNotify && sig == lastPushedNotificationSignature && sameTrackBefore) {
            return
        }

        val notif = buildNotification(mediaSession)
        val (finalArtGen, isFbAfter) = synchronized(artworkLock) {
            Pair(
                currentBitmap?.takeIf { !it.isRecycled && trackKey == currentTrackKey }?.generationId ?: 0,
                currentBitmapIsFallback
            )
        }
        lastPushedNotificationSignature = if (finalArtGen == artGenBefore && isFbAfter == isFbBefore) {
            sig
        } else {
            "$trackKey|$isPlayingNow|$isShuffleNow|${curTrack?.isFavorite ?: false}|${lastRenderedBaseSubtitle.orEmpty()}|$finalArtGen|$isFbAfter"
        }

        val fallbackNoIcon: () -> MediaNotification = {
            buildNotificationInternal(
                mediaSession = mediaSession,
                customLayout = lastCustomLayout,
                actionFactory = lastActionFactory,
                allowLargeIcon = false
            )
        }
        val cb = activeCallback
        if (cb != null) {
            runCatching { cb.onNotificationChanged(notif) }
                .onFailure { notifySafely(notif, fallbackNoIcon) }
            if (forceDirectNotify) {
                notifySafely(notif, fallbackNoIcon)
            }
        } else {
            notifySafely(notif, fallbackNoIcon)
        }
    }
    private var lastCustomLayout: ImmutableList<CommandButton>? = null
    private var lastKnownTitle: String? = null
    private var lastKnownArtist: String? = null
    private var lastKnownAlbum: String? = null

    private var cachedLyricsKey: String? = null
    private var cachedLyricsHash: Int = 0
    private var cachedParsedLyrics: List<SyncedLyricLine> = emptyList()
    @Volatile
    private var lastRenderedSubtitle: String? = null

    init {
        createNotificationChannel()
    }

    private fun computeTrackKey(track: DownloadedTrack?): String? {
        if (track == null) return null
        return "${track.id}_${track.localFilePath}_${track.title}_${track.artist}_${track.albumArtUrl}"
    }

    internal fun getParsedLyricsForTrack(track: DownloadedTrack?): List<SyncedLyricLine> {
        if (track == null || track.lyrics.isBlank()) return emptyList()
        val key = computeTrackKey(track)
        val hash = track.lyrics.hashCode()
        synchronized(lyricsLock) {
            if (key == cachedLyricsKey && hash == cachedLyricsHash && cachedParsedLyrics.isNotEmpty()) {
                return cachedParsedLyrics
            }
        }
        // Plain (untimed) lyrics are dead weight in the notification: only keep lines that are
        // actually time-synced, so unsynced lyrics never render as a static wall of text.
        val parsed = SyncedLyricsParser.parse(track.lyrics)
            .takeIf { lines -> lines.any { it.startMs >= 0L } }
            ?: emptyList()
        synchronized(lyricsLock) {
            cachedLyricsKey = key
            cachedLyricsHash = hash
            cachedParsedLyrics = parsed
        }
        return parsed
    }

    @Volatile
    private var lastRenderedTrackId: Long = -1L
    @Volatile
    private var lastRenderedLineStartMs: Long = -1L
    @Volatile
    private var lastRenderedLineNextStartMs: Long = -1L
    @Volatile
    private var lastRenderedLyricsHash: Int = 0
    @Volatile
    private var lastRenderedLiveLyricsEnabled: Boolean = true
    @Volatile
    private var lastRenderedOffsetMs: Long = 0L
    @Volatile
    private var lastRenderedBaseSubtitle: String? = null
    @Volatile
    private var lastWidgetStructuralKey: String? = null

    private var cachedBoundedLargeIconKey: String? = null
    private var cachedBoundedLargeIconBitmap: Bitmap? = null

    private val pendingIntentFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private val cachedCloseBroadcastPendingIntent: PendingIntent by lazy {
        val intent = Intent(context, ObsidianNotificationDismissReceiver::class.java).apply {
            action = ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION
        }
        PendingIntent.getBroadcast(context, 104, intent, pendingIntentFlags)
    }

    private val cachedActivityPendingIntent: PendingIntent by lazy {
        com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
            context = context,
            requestCode = 0,
            resumeFromTile = false
        )
    }

    private fun getServicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, ObsidianPlaybackService::class.java).apply {
            this.action = action
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(context, reqCode, intent, pendingIntentFlags)
        } else {
            PendingIntent.getService(context, reqCode, intent, pendingIntentFlags)
        }
    }

    private val cachedPrevPI: PendingIntent by lazy { getServicePendingIntent(ObsidianPlaybackService.ACTION_PREVIOUS, 101) }
    private val cachedPlayPausePI: PendingIntent by lazy { getServicePendingIntent(ObsidianPlaybackService.ACTION_PLAY_PAUSE, 102) }
    private val cachedNextPI: PendingIntent by lazy { getServicePendingIntent(ObsidianPlaybackService.ACTION_NEXT, 103) }
    private val cachedShufflePI: PendingIntent by lazy { getServicePendingIntent(ObsidianPlaybackService.ACTION_SHUFFLE, 105) }

    fun invalidateLyricsState() {
        lastRenderedLineStartMs = -1L
        lastRenderedLineNextStartMs = -1L
        lastRenderedLyricsHash = 0
        lastRenderedBaseSubtitle = null
        synchronized(lyricsLock) {
            cachedLyricsKey = null
            cachedLyricsHash = 0
        }
    }

    private fun updateActiveLyricWindow(
        track: DownloadedTrack?,
        shiftedPosMs: Long,
        liveLyricsEnabled: Boolean,
        offsetMs: Long,
        lines: List<SyncedLyricLine>?
    ) {
        if (track == null) return
        lastRenderedLyricsHash = track.lyrics.hashCode()
        lastRenderedLiveLyricsEnabled = liveLyricsEnabled
        lastRenderedOffsetMs = offsetMs

        if (lines != null && lines.isNotEmpty() && lines[0].startMs >= 0L) {
            if (shiftedPosMs < lines[0].startMs) {
                lastRenderedLineStartMs = 0L
                lastRenderedLineNextStartMs = lines[0].startMs
            } else {
                val snap = SyncedLyricsParser.evaluatePlaybackSnapshot(lines, shiftedPosMs)
                val activeLine = lines.getOrNull(snap.currentLineIndex)
                val nextLine = lines.getOrNull(snap.currentLineIndex + 1)
                if (activeLine != null) {
                    val gapFallbackAtMs = if (activeLine.endMs > activeLine.startMs) {
                        activeLine.endMs + INSTRUMENTAL_GAP_GRACE_MS
                    } else {
                        Long.MAX_VALUE
                    }
                    val nextStartMs = nextLine?.startMs ?: Long.MAX_VALUE
                    if (shiftedPosMs >= gapFallbackAtMs && gapFallbackAtMs < nextStartMs) {
                        // Currently inside an instrumental break until the next line starts
                        lastRenderedLineStartMs = gapFallbackAtMs
                        lastRenderedLineNextStartMs = nextStartMs
                    } else {
                        lastRenderedLineStartMs = activeLine.startMs
                        lastRenderedLineNextStartMs = minOf(gapFallbackAtMs, nextStartMs)
                    }
                } else {
                    lastRenderedLineStartMs = 0L
                    lastRenderedLineNextStartMs = Long.MAX_VALUE
                }
            }
        } else {
            lastRenderedLineStartMs = 0L
            lastRenderedLineNextStartMs = Long.MAX_VALUE
        }
    }

    fun hasNotificationDisplayChanged(positionMs: Long): Boolean {
        val track = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() ?: return false
        val liveLyricsEnabled = runCatching {
            ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
        }.getOrDefault(true)
        val hasLrcTags = liveLyricsEnabled && track.lyrics.indexOf('[') >= 0
        val offsetMs = if (hasLrcTags) {
            com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, track.id)
        } else {
            0L
        }
        val shiftedPosMs = (positionMs + offsetMs).coerceAtLeast(0L)
        val lyricsHash = track.lyrics.hashCode()

        // O(1) zero-allocation fast path: MediaSession natively animates the notification seekbar,
        // so only rebuild when track, lyrics payload, setting toggle, offset, or active lyric line changes.
        if (track.id == lastRenderedTrackId &&
            lastRenderedBaseSubtitle != null &&
            lyricsHash == lastRenderedLyricsHash &&
            liveLyricsEnabled == lastRenderedLiveLyricsEnabled &&
            offsetMs == lastRenderedOffsetMs
        ) {
            if (!hasLrcTags) {
                return false
            }
            if (shiftedPosMs in lastRenderedLineStartMs until lastRenderedLineNextStartMs) {
                return false
            }
        }

        val lines = if (liveLyricsEnabled && track.lyrics.isNotBlank()) {
            getParsedLyricsForTrack(track)
        } else null

        updateActiveLyricWindow(track, shiftedPosMs, liveLyricsEnabled, offsetMs, lines)

        val trackChanged = track.id != lastRenderedTrackId
        lastRenderedTrackId = track.id

        val nextBaseSubtitle = resolveNotificationSubtitle(track, shiftedPosMs, liveLyricsEnabled, lines)
        val changed = trackChanged || nextBaseSubtitle != lastRenderedBaseSubtitle
        if (changed) {
            lastPushedNotificationSignature = null
        }
        return changed
    }

    fun release() {
        imageLoadJob?.cancel()
        imageLoadJob = null
        widgetUpdateJob?.cancel()
        widgetUpdateJob = null
        scope.cancel()
        activeCallback = null
        lastActionFactory = null
        lastCustomLayout = null
        synchronized(artworkLock) {
            currentBitmap = null
            currentTrackKey = null
            currentBitmapIsFallback = false
            cachedBoundedLargeIconKey = null
            cachedBoundedLargeIconBitmap = null
        }
        synchronized(lyricsLock) {
            cachedLyricsKey = null
            cachedLyricsHash = 0
            cachedParsedLyrics = emptyList()
        }
        lastRenderedSubtitle = null
        lastRenderedBaseSubtitle = null
        lastRenderedTrackId = -1L
        lastRenderedLineStartMs = -1L
        lastRenderedLineNextStartMs = -1L
        lastRenderedLyricsHash = 0
        lastWidgetStructuralKey = null
        lastPushedNotificationSignature = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Auvelis Audio Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Auvelis Audio Playback and Transport Controls"
                setShowBadge(false)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                enableVibration(false)
                enableLights(false)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun encodeNotificationJpegOffMain(bitmap: Bitmap): ByteArray? {
        return runCatching {
            if (bitmap.isRecycled) return null
            val bounded = SafeArtworkBitmapHelper.ensureBoundedArgb8888(
                source = bitmap,
                maxDimPx = SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
            ) ?: return null
            val baos = java.io.ByteArrayOutputStream()
            if (bounded.compress(Bitmap.CompressFormat.JPEG, 88, baos)) {
                baos.toByteArray().takeIf { it.isNotEmpty() }
            } else null
        }.getOrNull()
    }

    private fun scheduleAsyncWidgetUpdate(
        title: String,
        artist: String,
        isPlaying: Boolean,
        art: Bitmap?,
        subtitleOverride: String?,
        positionMs: Long,
        durationMs: Long,
        isShuffle: Boolean,
        isFavorite: Boolean,
        formatBadge: String
    ) {
        widgetUpdateJob?.cancel()
        val expectedVersion = ObsidianWidgetProvider.widgetStateVersion.incrementAndGet()
        widgetUpdateJob = scope.launch(Dispatchers.Default) {
            try {
                if (expectedVersion < ObsidianWidgetProvider.currentStateVersion()) return@launch
                ObsidianWidgetProvider.updateAllWidgets(
                    context = context,
                    title = title,
                    artist = artist,
                    isPlaying = isPlaying,
                    art = art?.takeIf { !it.isRecycled },
                    subtitleOverride = subtitleOverride,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    isShuffle = isShuffle,
                    isFavorite = isFavorite,
                    formatBadge = formatBadge,
                    expectedVersion = expectedVersion
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is LinkageError) throw e
                android.util.Log.w("MediaNotificationManager", "Async widget structural sync warning: ${e.message}")
            }
        }
    }

    private fun syncTrackArtworkIfNeeded(mediaSession: MediaSession) {
        val service = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
        val currentTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
            ?: service?.getPinnedArtworkTrack()
        val newKey = computeTrackKey(currentTrack)

        val keyChanged: Boolean
        val needsLoadOrUpgrade: Boolean
        val shouldSeedFallback: Boolean
        synchronized(artworkLock) {
            keyChanged = newKey != currentTrackKey
            val needsUpgradeFromFallback = newKey != null && newKey == currentTrackKey && (currentBitmap == null || currentBitmapIsFallback)
            needsLoadOrUpgrade = keyChanged || needsUpgradeFromFallback
            if (keyChanged) {
                currentTrackKey = newKey
                imageLoadJob?.cancel()
                imageLoadJob = null
                currentBitmap = null
                currentBitmapIsFallback = false
                lastPushedNotificationSignature = null
            }
        }

        if (needsLoadOrUpgrade && currentTrack != null && newKey != null) {
            val svc = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
            val memKey = FastAlbumArtHelper.buildTrackCacheKey(currentTrack, "384")
            val svcPinned = svc?.getPinnedArtworkBitmap(currentTrack)?.takeIf { !it.isRecycled }
            val svcIsFallback = svc?.isTrackPinnedFallback(currentTrack) == true
            val cached = (if (svcPinned != null && !svcIsFallback) svcPinned else null)
                ?: FastAlbumArtHelper.findWarmBitmapForNotification(context, currentTrack, 384)?.takeIf { !it.isRecycled }
            if (cached != null) {
                synchronized(artworkLock) {
                    if (currentTrackKey == newKey) {
                        currentBitmap = cached
                        currentBitmapIsFallback = false
                        lastPushedNotificationSignature = null
                    }
                }
                if (svc != null && !svc.hasReadyEncodedArtworkFor(currentTrack)) {
                    svc.onTrackArtworkLoaded(currentTrack, cached, isFallback = false)
                }
            } else if (imageLoadJob?.isActive != true && svc?.isArtworkLoadingFor(currentTrack) != true) {
                shouldSeedFallback = svcPinned != null
                if (shouldSeedFallback) {
                    synchronized(artworkLock) {
                        if (currentTrackKey == newKey && currentBitmap == null) {
                            currentBitmap = svcPinned
                            currentBitmapIsFallback = true
                        }
                    }
                }
                val trackSnapshot = currentTrack
                imageLoadJob = scope.launch {
                    try {
                        val (loadedBmp, resolvedBmp, preEncodedJpeg) = withContext(Dispatchers.IO) {
                            val loaded = FastAlbumArtHelper.findWarmBitmapForNotification(context, trackSnapshot, 384)
                                ?.takeIf { !it.isRecycled }
                                ?: FastAlbumArtHelper.getArtworkBitmap(context, trackSnapshot, targetSize = 384)
                                ?.takeIf { !it.isRecycled }
                                ?: run {
                                    val request = ImageRequest.Builder(context)
                                        .data(trackSnapshot)
                                        .memoryCacheKey("notif_art_${trackSnapshot.id}_${trackSnapshot.albumArtUrl.hashCode()}")
                                        .size(384, 384)
                                        .allowHardware(false)
                                        .allowRgb565(false)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(false)
                                        .build()
                                    val result = context.imageLoader.execute(request)
                                    (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
                                }
                            val resolved = loaded?.takeIf { !it.isRecycled }
                                ?: FastAlbumArtHelper.getOrCreateFallbackNotificationBitmap(context)
                            val bounded = resolved?.takeIf { !it.isRecycled }?.let {
                                SafeArtworkBitmapHelper.ensureBoundedArgb8888(it, SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX)
                            }
                            val jpeg = bounded?.let { encodeNotificationJpegOffMain(it) }
                            Triple(loaded, bounded ?: resolved, jpeg)
                        }

                        // Strict stale-track guard: never allow an older track's slow artwork to overwrite a newer track
                        val latestTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                        val stillCurrent = synchronized(artworkLock) {
                            currentTrackKey == newKey && computeTrackKey(latestTrack) == newKey
                        }
                        if (!stillCurrent) {
                            return@launch
                        }

                        if (resolvedBmp != null && !resolvedBmp.isRecycled) {
                            synchronized(artworkLock) {
                                if (currentTrackKey != newKey) return@launch
                                currentBitmap = resolvedBmp
                                currentBitmapIsFallback = (loadedBmp == null)
                                lastPushedNotificationSignature = null
                            }
                            if (loadedBmp != null && !loadedBmp.isRecycled) {
                                FastAlbumArtHelper.putMemoryCachedBitmap(memKey, resolvedBmp)
                            }
                            ((context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance)
                                ?.onTrackArtworkLoaded(
                                    track = trackSnapshot,
                                    bitmap = resolvedBmp,
                                    isFallback = (loadedBmp == null),
                                    preEncodedJpegBytes = preEncodedJpeg
                                )
                            val updatedNotif = buildNotificationInternal(
                                mediaSession = mediaSession,
                                customLayout = lastCustomLayout,
                                actionFactory = lastActionFactory
                            )
                            activeCallback?.onNotificationChanged(updatedNotif) ?: notifySafely(updatedNotif)
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        if (e is VirtualMachineError || e is LinkageError) throw e
                        ObsidianCrashLogger.logException(e, "MediaNotificationManager.syncTrackArtworkIfNeeded")
                    }
                }
            }
        }
    }

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification {
        activeCallback = onNotificationChangedCallback
        lastActionFactory = actionFactory
        lastCustomLayout = customLayout
        syncTrackArtworkIfNeeded(mediaSession)
        return buildNotificationInternal(
            mediaSession = mediaSession,
            customLayout = customLayout,
            actionFactory = actionFactory
        )
    }

    private fun notifySafely(
        mediaNotification: MediaNotification,
        fallbackProvider: (() -> MediaNotification)? = null
    ) {
        try {
            notificationManager?.notify(NOTIFICATION_ID, mediaNotification.notification)
        } catch (e: SecurityException) {
            ObsidianCrashLogger.logWarning("MediaNotificationManager", "POST_NOTIFICATIONS not granted: ${e.message}")
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is LinkageError) throw e
            val isBinderOverflow = e is android.os.TransactionTooLargeException ||
                e.cause is android.os.TransactionTooLargeException ||
                e is RuntimeException
            android.util.Log.w("MediaNotificationManager", "Notification notify failed (binderOverflow=$isBinderOverflow): ${e.message}")
            if (isBinderOverflow && fallbackProvider != null) {
                try {
                    val fallbackNotif = fallbackProvider()
                    notificationManager?.notify(NOTIFICATION_ID, fallbackNotif.notification)
                    return
                } catch (retryErr: Throwable) {
                    if (retryErr is VirtualMachineError || retryErr is LinkageError) throw retryErr
                    ObsidianCrashLogger.logException(retryErr, "MediaNotificationManager.notify fallback retry failed")
                }
            } else {
                ObsidianCrashLogger.logException(e, "MediaNotificationManager.notify failed")
            }
        }
    }

    fun buildNotification(mediaSession: MediaSession): MediaNotification {
        syncTrackArtworkIfNeeded(mediaSession)
        val serviceButtons = ((context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance)
            ?.getCustomLayoutButtons()
            ?.let { ImmutableList.copyOf(it) }
        return buildNotificationInternal(
            mediaSession = mediaSession,
            customLayout = serviceButtons ?: lastCustomLayout,
            actionFactory = lastActionFactory
        )
    }

    private fun buildNotificationInternal(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>?,
        actionFactory: MediaNotification.ActionFactory?,
        allowLargeIcon: Boolean = true
    ): MediaNotification {
        val playerManager = ObsidianApplication.getPlayerManagerOrNull()
        val currentTrack = playerManager?.getCurrentTrack()

        if (currentTrack != null) {
            lastKnownTitle = currentTrack.title
            lastKnownArtist = currentTrack.artist
            lastKnownAlbum = currentTrack.album
        }

        val title = currentTrack?.title ?: lastKnownTitle ?: "Auvelis"
        val rawArtist = currentTrack?.artist ?: lastKnownArtist ?: "Ready"
        val rawAlbum = currentTrack?.album ?: lastKnownAlbum ?: ""

        val player = mediaSession.player
        val isOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val sessionIsPlaying = if (isOnMain) runCatching { player.isPlaying }.getOrDefault(false) else false
        val sessionPlaybackState = if (isOnMain) {
            runCatching { player.playbackState }.getOrDefault(playerManager?.getExoPlayerPlaybackState() ?: Player.STATE_IDLE)
        } else {
            playerManager?.getExoPlayerPlaybackState() ?: Player.STATE_IDLE
        }
        val isPlaying = ((playerManager?.isPlaying() == true) ||
            sessionIsPlaying ||
            (playerManager?.playWhenReady() == true && sessionPlaybackState != Player.STATE_ENDED)) &&
            currentTrack != null
        val isShuffle = runCatching { playerManager?.isShuffleEnabled() == true }.getOrDefault(false)
        val posMs = runCatching { playerManager?.getCurrentPositionMs()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
        val durMs = runCatching {
            val sec = playerManager?.getDurationSeconds() ?: 0
            if (sec > 0) sec * 1000L else (currentTrack?.durationSeconds ?: 0) * 1000L
        }.getOrDefault(0L)
        val liveLyricsEnabled = runCatching {
            ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
        }.getOrDefault(true)
        val offsetMs = if (currentTrack != null) {
            com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, currentTrack.id)
        } else 0L
        val shiftedPosMs = (posMs + offsetMs).coerceAtLeast(0L)
        val parsedLyrics = if (liveLyricsEnabled && currentTrack != null && currentTrack.lyrics.isNotBlank()) {
            getParsedLyricsForTrack(currentTrack)
        } else null
        val baseSubtitle = if (currentTrack != null) {
            updateActiveLyricWindow(currentTrack, shiftedPosMs, liveLyricsEnabled, offsetMs, parsedLyrics)
            resolveNotificationSubtitle(currentTrack, shiftedPosMs, liveLyricsEnabled, parsedLyrics)
        } else if (rawAlbum.isNotBlank() && rawAlbum != "Unknown Album" && rawAlbum != rawArtist) {
            "$rawArtist • $rawAlbum"
        } else {
            rawArtist
        }
        // MediaSession renders the live elapsed/duration progress bar natively; avoid per-second
        // timing string churn in notification text so play/pause and position ticks stay lean.
        val resolvedSubtitle = baseSubtitle
        lastRenderedBaseSubtitle = baseSubtitle
        lastRenderedSubtitle = resolvedSubtitle
        if (currentTrack != null) {
            lastRenderedTrackId = currentTrack.id
        }

        val (queueIndex, queueTotal) = playerManager?.getQueuePositionInfo() ?: (0 to 0)
        val subText = if (queueTotal > 1) "$queueIndex / $queueTotal" else "Auvelis"

        val closeBroadcastPendingIntent = cachedCloseBroadcastPendingIntent
        val pendingActivityIntent = cachedActivityPendingIntent

        val expectedTrackKey = computeTrackKey(currentTrack)
        var (bmp, isBmpFallback) = synchronized(artworkLock) {
            if (currentTrack != null && expectedTrackKey == currentTrackKey) {
                Pair(currentBitmap?.takeIf { !it.isRecycled }, currentBitmapIsFallback)
            } else {
                Pair(null, false)
            }
        }
        if ((bmp == null || isBmpFallback) && currentTrack != null) {
            val svc = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
            val svcPinned = svc?.getPinnedArtworkBitmap(currentTrack)?.takeIf { !it.isRecycled }
            val svcPinnedIsFallback = svc?.isTrackPinnedFallback(currentTrack) == true
            if (svcPinned != null && (bmp == null || !svcPinnedIsFallback)) {
                bmp = svcPinned
                synchronized(artworkLock) {
                    if (currentTrackKey == expectedTrackKey) {
                        currentBitmap = svcPinned
                        currentBitmapIsFallback = svcPinnedIsFallback
                    }
                }
            }
        }
        if (bmp == null && currentTrack != null) {
            bmp = FastAlbumArtHelper.findWarmBitmapForNotification(context, currentTrack, 384)?.takeIf { !it.isRecycled }
            if (bmp != null) {
                synchronized(artworkLock) {
                    if (currentTrackKey == expectedTrackKey) {
                        currentBitmap = bmp
                        currentBitmapIsFallback = false
                    }
                }
            } else if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                bmp = FastAlbumArtHelper.getArtworkBitmap(context, currentTrack, targetSize = 384)?.takeIf { !it.isRecycled }
                val latestTrack = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                if (bmp != null) {
                    synchronized(artworkLock) {
                        if (computeTrackKey(latestTrack) == currentTrackKey && expectedTrackKey == currentTrackKey) {
                            currentBitmap = bmp
                            currentBitmapIsFallback = false
                        }
                    }
                }
            }
        }

        val playPauseIcon = if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
        val playPauseLabel = if (isPlaying) "Pause" else "Play"
        val shuffleIcon = if (isShuffle) R.drawable.ic_notif_shuffle_on else R.drawable.ic_notif_shuffle_off

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_obsidian)
            .setContentTitle(title)
            .setContentText(resolvedSubtitle)
            .setSubText(subText)
            .setContentIntent(pendingActivityIntent)
            .setDeleteIntent(closeBroadcastPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .setUsesChronometer(false)
            .setSilent(true)
            .setColorized(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (actionFactory != null) {
            // Core transport slots wired cleanly through Media3 ActionFactory so Android 13-16 / OriginOS / OneUI SystemUI bind directly to MediaSession
            val prevAction = actionFactory.createMediaAction(
                mediaSession,
                IconCompat.createWithResource(context, R.drawable.ic_notif_prev),
                "Previous",
                Player.COMMAND_SEEK_TO_PREVIOUS
            )
            val playPauseAction = actionFactory.createMediaAction(
                mediaSession,
                IconCompat.createWithResource(context, playPauseIcon),
                playPauseLabel,
                Player.COMMAND_PLAY_PAUSE
            )
            val nextAction = actionFactory.createMediaAction(
                mediaSession,
                IconCompat.createWithResource(context, R.drawable.ic_notif_next),
                "Next",
                Player.COMMAND_SEEK_TO_NEXT
            )

            builder.addAction(prevAction)
            builder.addAction(playPauseAction)
            builder.addAction(nextAction)

            val resolvedButtons = if (!customLayout.isNullOrEmpty()) {
                customLayout
            } else {
                ((context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance)
                    ?.getCustomLayoutButtons()
                    .orEmpty()
            }
            for (button in resolvedButtons) {
                if (button.isEnabled) {
                    runCatching {
                        val customAction = actionFactory.createCustomActionFromCustomCommandButton(mediaSession, button)
                        builder.addAction(customAction)
                    }.onFailure { err ->
                        ObsidianCrashLogger.logWarning("MediaNotificationManager", "Custom action fallback for ${button.displayName}: ${err.message}")
                    }
                }
            }
        } else {
            // Pre-callback startup notification fallback using cached PendingIntents
            builder
                .addAction(R.drawable.ic_notif_prev, "Previous", cachedPrevPI)
                .addAction(playPauseIcon, playPauseLabel, cachedPlayPausePI)
                .addAction(R.drawable.ic_notif_next, "Next", cachedNextPI)
                .addAction(shuffleIcon, if (isShuffle) "Shuffle On" else "Shuffle Off", cachedShufflePI)
                .addAction(R.drawable.ic_notif_close, "Close", closeBroadcastPendingIntent)
        }

        val mediaStyle = MediaStyleNotificationHelper.MediaStyle(mediaSession)
            .setShowActionsInCompactView(0, 1, 2)

        builder.setStyle(mediaStyle)

        if (allowLargeIcon) {
            val rawLargeIcon = bmp?.takeIf { !it.isRecycled }
                ?: FastAlbumArtHelper.getOrCreateFallbackNotificationBitmap(context)
            val largeIconBmp = if (rawLargeIcon != null && !rawLargeIcon.isRecycled) {
                val iconKey = "${currentTrackKey ?: "none"}_${rawLargeIcon.generationId}"
                val existing = cachedBoundedLargeIconBitmap?.takeIf { !it.isRecycled }
                if (existing != null && cachedBoundedLargeIconKey == iconKey) {
                    existing
                } else {
                    SafeArtworkBitmapHelper.ensureBoundedArgb8888(
                        source = rawLargeIcon,
                        maxDimPx = SafeArtworkBitmapHelper.MAX_NOTIFICATION_ART_PX
                    )?.also { bounded ->
                        cachedBoundedLargeIconKey = iconKey
                        cachedBoundedLargeIconBitmap = bounded
                    }
                }
            } else null
            if (largeIconBmp != null && !largeIconBmp.isRecycled) {
                builder.setLargeIcon(largeIconBmp)
            }
        }

        val badgeText = currentTrack?.let { tr ->
            val fmt = tr.format.uppercase().ifBlank { "AUDIO" }
            val sr = tr.sampleRate.uppercase().takeIf { it.isNotBlank() }
            if (sr != null) "$fmt • $sr" else fmt
        } ?: "HI-RES AUDIO"

        // Offload home-screen widget Binder IPC off the synchronous notification-build path
        // so play/pause/skip transport updates complete immediately without AppWidgetManager stalls.
        val validArt = bmp?.takeIf { !it.isRecycled }
        val structuralKey = "${currentTrack?.id ?: -1L}|$title|$rawArtist|$isPlaying|$isShuffle|${currentTrack?.isFavorite ?: false}|$badgeText|${validArt?.generationId ?: 0}"
        if (structuralKey != lastWidgetStructuralKey || currentTrack == null) {
            lastWidgetStructuralKey = structuralKey
            scheduleAsyncWidgetUpdate(
                title = title,
                artist = rawArtist,
                isPlaying = isPlaying,
                art = validArt,
                subtitleOverride = baseSubtitle,
                positionMs = posMs,
                durationMs = durMs,
                isShuffle = isShuffle,
                isFavorite = currentTrack?.isFavorite ?: false,
                formatBadge = badgeText
            )
        }

        return MediaNotification(NOTIFICATION_ID, builder.build())
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean {
        return when (action) {
            ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION, ObsidianPlaybackService.ACTION_STOP -> {
                val service = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
                if (service != null) {
                    service.dismissNotificationAndPause()
                } else {
                    ObsidianApplication.getPlayerManagerOrNull()?.pause()
                    val intent = Intent(context, ObsidianPlaybackService::class.java).apply {
                        this.action = ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION
                    }
                    runCatching { context.startService(intent) }
                }
                true
            }
            ObsidianPlaybackService.ACTION_SHUFFLE -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull() ?: return false
                playerManager.toggleShuffle()
                val service = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
                service?.refreshCustomButtonPreferences()
                true
            }
            ObsidianPlaybackService.ACTION_REPEAT -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull() ?: return false
                playerManager.cycleAutoplayMode()
                val service = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
                service?.refreshCustomButtonPreferences()
                true
            }
            ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE -> {
                val service = (context as? ObsidianPlaybackService) ?: ObsidianPlaybackService.instance
                service?.toggleCurrentTrackFavorite()
                true
            }
            ObsidianPlaybackService.ACTION_FAST_FORWARD -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull() ?: return false
                playerManager.withPlayer {
                    val newPos = (currentPosition + 10000L).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE)
                    seekTo(newPos)
                }
                true
            }
            ObsidianPlaybackService.ACTION_REWIND -> {
                val playerManager = ObsidianApplication.getPlayerManagerOrNull() ?: return false
                playerManager.withPlayer {
                    val newPos = (currentPosition - 10000L).coerceAtLeast(0L)
                    seekTo(newPos)
                }
                true
            }
            else -> false
        }
    }

    companion object {
        const val CHANNEL_ID = "obsidian_playback_channel"
        const val NOTIFICATION_ID = ObsidianPlaybackService.DEFAULT_NOTIFICATION_ID
        const val INSTRUMENTAL_GAP_GRACE_MS = 2500L

        fun formatTagSubtitle(track: DownloadedTrack?): String {
            if (track == null) return "Ready"
            val rawArtist = track.artist.ifBlank { "Auvelis" }
            val rawAlbum = track.album
            return when {
                rawAlbum.isNotBlank() && rawAlbum != "Unknown Album" && !rawAlbum.equals(rawArtist, ignoreCase = true) ->
                    "$rawArtist • $rawAlbum"
                track.format.isNotBlank() && !track.format.equals("AUDIO", ignoreCase = true) ->
                    "$rawArtist • ${track.format.uppercase()}"
                else -> rawArtist
            }
        }

        private fun formatMmSs(totalSeconds: Int): String {
            val mins = totalSeconds / 60
            val secs = totalSeconds % 60
            val mPrefix = if (mins < 10) "0" else ""
            val sPrefix = if (secs < 10) "0" else ""
            return "$mPrefix$mins:$sPrefix$secs"
        }

        fun formatPlaybackTiming(positionMs: Long, durationMs: Long): String {
            val posSec = (positionMs.coerceAtLeast(0L) / 1000L).toInt()
            val durSec = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
            if (durSec <= 0 && posSec <= 0) return ""
            val posFormatted = formatMmSs(posSec)
            return if (durSec > 0) {
                "$posFormatted / ${formatMmSs(durSec)}"
            } else {
                posFormatted
            }
        }

        private fun sanitizeLyricText(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val clean = if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
                raw.replace('\n', ' ').replace('\r', ' ')
            } else {
                raw
            }
            return clean.trim()
        }

        fun resolveNotificationSubtitle(
            track: DownloadedTrack?,
            positionMs: Long,
            liveLyricsEnabled: Boolean,
            preParsedLines: List<SyncedLyricLine>? = null
        ): String {
            val tagSubtitle = formatTagSubtitle(track)
            if (!liveLyricsEnabled || track == null || track.lyrics.isBlank()) {
                return tagSubtitle
            }
            val lines = preParsedLines ?: SyncedLyricsParser.parse(track.lyrics)
            if (lines.isEmpty()) return tagSubtitle
            val firstSyncedStart = lines[0].startMs
            if (firstSyncedStart >= 0L) {
                if (positionMs < firstSyncedStart) {
                    return tagSubtitle
                }
                val snapshot = SyncedLyricsParser.evaluatePlaybackSnapshot(lines, positionMs)
                val activeLine = lines.getOrNull(snapshot.currentLineIndex) ?: return tagSubtitle
                val nextLine = lines.getOrNull(snapshot.currentLineIndex + 1)
                if (activeLine.endMs > activeLine.startMs &&
                    positionMs >= activeLine.endMs + INSTRUMENTAL_GAP_GRACE_MS &&
                    (nextLine == null || positionMs < nextLine.startMs)
                ) {
                    return tagSubtitle
                }
                val activeText = sanitizeLyricText(activeLine.rawText)
                return if (activeText.isNotBlank()) "♪ $activeText" else tagSubtitle
            }
            val firstPlain = sanitizeLyricText(lines.firstOrNull { it.rawText.isNotBlank() }?.rawText)
            return if (firstPlain.isNotBlank()) "♪ $firstPlain" else tagSubtitle
        }

        fun resolveNotificationSubtitle(
            track: DownloadedTrack?,
            shiftedPositionMs: Long,
            liveLyricsEnabled: Boolean,
            preParsedLines: List<SyncedLyricLine>?,
            durationMs: Long,
            rawPositionMs: Long
        ): String {
            val base = resolveNotificationSubtitle(track, shiftedPositionMs, liveLyricsEnabled, preParsedLines)
            val timing = formatPlaybackTiming(rawPositionMs, durationMs)
            return if (timing.isNotBlank()) "$base • $timing" else base
        }
    }
}
