package com.anuj.obsidian.ui.player

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaStyleNotificationHelper
import com.anuj.obsidian.MainActivity
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.R
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
internal fun buildFallbackInitialMediaNotification(
    context: Context,
    mediaSession: MediaLibrarySession?,
    serviceScope: CoroutineScope,
    onArtworkDecodedForCurrentTrack: () -> Unit
): Notification {
    val pm = ObsidianApplication.getPlayerManagerOrNull()
    val currentTrack = pm?.getCurrentTrack()
    val title = currentTrack?.title ?: "Auvelis Audio"
    val posMs = runCatching { pm?.getCurrentPositionMs()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
    val liveLyricsEnabled = runCatching {
        ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
    }.getOrDefault(true)
    val artistSubtitle = if (currentTrack != null) {
        MediaNotificationManager.resolveNotificationSubtitle(currentTrack, posMs, liveLyricsEnabled)
    } else {
        "Preparing playback..."
    }

    fun getServicePendingIntent(intent: Intent, reqCode: Int): PendingIntent {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(context, reqCode, intent, flags)
        } else {
            PendingIntent.getService(context, reqCode, intent, flags)
        }
    }

    val prevIntent = Intent(context, ObsidianPlaybackService::class.java).apply { action = ObsidianPlaybackService.ACTION_PREVIOUS }
    val prevPendingIntent = getServicePendingIntent(prevIntent, 101)

    val playPauseIntent = Intent(context, ObsidianPlaybackService::class.java).apply { action = ObsidianPlaybackService.ACTION_PLAY_PAUSE }
    val playPausePendingIntent = getServicePendingIntent(playPauseIntent, 102)

    val nextIntent = Intent(context, ObsidianPlaybackService::class.java).apply { action = ObsidianPlaybackService.ACTION_NEXT }
    val nextPendingIntent = getServicePendingIntent(nextIntent, 103)

    val shuffleIntent = Intent(context, ObsidianPlaybackService::class.java).apply { action = ObsidianPlaybackService.ACTION_SHUFFLE }
    val shufflePendingIntent = getServicePendingIntent(shuffleIntent, 105)

    val closeIntent = Intent(context, ObsidianNotificationDismissReceiver::class.java).apply { action = ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION }
    val closePendingIntent = PendingIntent.getBroadcast(
        context,
        104,
        closeIntent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    val activityIntent = Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_MAIN
        addCategory(Intent.CATEGORY_LAUNCHER)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pendingActivityIntent = PendingIntent.getActivity(
        context, 0, activityIntent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    val isPlaying = (pm?.isPlaying() == true) || (pm?.playWhenReady() == true)
    val isShuffle = runCatching { pm?.isShuffleEnabled() ?: false }.getOrDefault(false)
    val playPauseIcon = if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
    val shuffleIcon = if (isShuffle) R.drawable.ic_notif_shuffle_on else R.drawable.ic_notif_shuffle_off

    val builder = NotificationCompat.Builder(context, ObsidianPlaybackService.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification_obsidian)
        .setContentTitle(title)
        .setContentText(artistSubtitle)
        .setContentIntent(pendingActivityIntent)
        .setDeleteIntent(closePendingIntent)
        .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        .setOnlyAlertOnce(true)
        .setOngoing(isPlaying)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .addAction(R.drawable.ic_notif_prev, "Previous", prevPendingIntent)
        .addAction(playPauseIcon, if (isPlaying) "Pause" else "Play", playPausePendingIntent)
        .addAction(R.drawable.ic_notif_next, "Next", nextPendingIntent)
        .addAction(shuffleIcon, "Shuffle", shufflePendingIntent)
        .addAction(R.drawable.ic_notif_close, "Close", closePendingIntent)

    if (mediaSession != null) {
        builder.setStyle(
            MediaStyleNotificationHelper.MediaStyle(mediaSession)
                .setShowActionsInCompactView(0, 1, 2)
        )
    } else {
        builder.setStyle(
            NotificationCompat.BigTextStyle().bigText(artistSubtitle)
        )
    }

    if (currentTrack != null) {
        val cacheKey = FastAlbumArtHelper.buildTrackCacheKey(currentTrack, "384")
        val cachedBmp = FastAlbumArtHelper.getMemoryCachedBitmap(cacheKey)
        if (cachedBmp != null && !cachedBmp.isRecycled) {
            builder.setLargeIcon(cachedBmp)
        } else {
            serviceScope.launch(Dispatchers.IO) {
                val decoded = FastAlbumArtHelper.getArtworkBitmap(context, currentTrack, targetSize = 384)
                if (decoded != null && !decoded.isRecycled &&
                    ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()?.id == currentTrack.id
                ) {
                    onArtworkDecodedForCurrentTrack()
                }
            }
        }
    }

    return builder.build()
}
