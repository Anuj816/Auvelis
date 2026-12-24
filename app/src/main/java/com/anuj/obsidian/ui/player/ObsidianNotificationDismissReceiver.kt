package com.anuj.obsidian.ui.player

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger

/**
 * Receives notification swipe-dismiss and Close action broadcasts without triggering
 * background service start restrictions on Android 12+ (API 31+).
 */
class ObsidianNotificationDismissReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext

        when (action) {
            ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION,
            "ACTION_DISMISS_NOTIFICATION",
            ObsidianPlaybackService.ACTION_STOP,
            ObsidianPlaybackService.ACTION_CLOSE_APP -> {
                val pm = ObsidianApplication.getPlayerManagerOrNull()
                if (pm != null) {
                    runCatching { pm.pause() }
                        .onFailure { Log.w(TAG, "Pause on notification dismiss warning: ${it.message}") }
                } else {
                    Log.d(TAG, "Notification dismiss received with uninitialized playerManager; cancelling notification only")
                }

                val service = ObsidianPlaybackService.instance
                if (service != null) {
                    if (action != ObsidianPlaybackService.ACTION_CLOSE_APP || ObsidianPlaybackService.isServiceNotificationActive()) {
                        runCatching {
                            service.dismissNotificationAndPause()
                        }.onFailure {
                            ObsidianCrashLogger.logException(it, "ObsidianNotificationDismissReceiver.dismissService")
                        }
                    }
                } else {
                    val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching { nm?.cancel(ObsidianPlaybackService.DEFAULT_NOTIFICATION_ID) }
                        .onFailure { Log.w(TAG, "Failed cancelling stale notification: ${it.message}") }
                }

                // ACTION_STOP with a live service is already handled by
                // dismissNotificationAndPause above; running stopPlayback + the CLOSE_APP
                // rebroadcast here would stop twice.
                if ((action == ObsidianPlaybackService.ACTION_CLOSE_APP ||
                    action == ObsidianPlaybackService.ACTION_STOP) &&
                    !(action == ObsidianPlaybackService.ACTION_STOP && service != null)
                ) {
                    if (pm != null) {
                        runCatching { pm.stopPlayback() }
                            .onFailure { Log.w(TAG, "stopPlayback on dismiss warning: ${it.message}") }
                    }
                    if (action == ObsidianPlaybackService.ACTION_STOP) {
                        runCatching {
                            val closeAppIntent = Intent(ObsidianPlaybackService.ACTION_CLOSE_APP).apply {
                                setPackage(appContext.packageName)
                            }
                            appContext.sendBroadcast(closeAppIntent)
                        }.onFailure { Log.w(TAG, "Failed sending internal close-app broadcast: ${it.message}") }
                    }
                }
            }
            else -> {
                Log.w(TAG, "Ignoring unexpected dismiss action: $action")
            }
        }
    }

    companion object {
        private const val TAG = "ObsidianNotifDismiss"
    }
}
