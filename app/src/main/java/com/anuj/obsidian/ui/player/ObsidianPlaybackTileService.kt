package com.anuj.obsidian.ui.player

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.anuj.obsidian.MainActivity
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.R
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ObsidianPlaybackTileService : TileService() {

    private var tileScope: CoroutineScope? = null

    private fun ensureScope(): CoroutineScope {
        return tileScope ?: CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianPlaybackTileService")
        ).also {
            tileScope = it
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        if (pm?.getCurrentTrack() == null) {
            ensureScope().launch {
                val snap = withContext(Dispatchers.IO) {
                    runCatching {
                        ObsidianApplication.getRepositoryOrNull()?.restorePlaybackSessionSnapshot()
                    }.onFailure {
                        android.util.Log.w("ObsidianTile", "Cold snapshot lookup failed: ${it.message}")
                    }.getOrNull()
                }
                if (ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() == null &&
                    hasSavedResumeSession(this@ObsidianPlaybackTileService) &&
                    snap?.currentTrack != null
                ) {
                    applyTileVisuals(
                        track = snap.currentTrack,
                        isPlaying = false,
                        positionMs = (snap.positionSec * 1000f).toLong().coerceAtLeast(0L),
                        isColdSnapshot = true
                    )
                }
            }
        }
    }

    override fun onStopListening() {
        super.onStopListening()
        tileScope?.cancel()
        tileScope = null
    }

    override fun onDestroy() {
        tileScope?.cancel()
        tileScope = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val handleTap = Runnable {
            try {
                val pm = ObsidianApplication.getPlayerManagerOrNull()
                val currentTrack = pm?.getCurrentTrack()
                if (pm != null && currentTrack != null) {
                    pm.togglePlayPause()
                    updateTileState()
                    ObsidianPlaybackService.updateNotification()
                    return@Runnable
                }

                val hasSavedSession = hasSavedResumeSession(this)

                // Always launch MainActivity directly when cold so Android 12-15 background FGS limits
                // never block or redirect the tile tap; MainActivity resumes playback cleanly in foreground.
                openObsidianApp(resumeLastSession = hasSavedSession)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "ObsidianPlaybackTileService.onClick")
                runCatching { openObsidianApp(resumeLastSession = false) }
                    .onFailure { android.util.Log.w("ObsidianTile", "Fallback app launch failed: ${it.message}") }
            }
        }
        if (isLocked) {
            unlockAndRun(handleTap)
        } else {
            handleTap.run()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openObsidianApp(resumeLastSession: Boolean = false) {
        val reqCode = if (resumeLastSession) 405 else 404
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
                context = this,
                requestCode = reqCode,
                resumeFromTile = resumeLastSession
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            val launchIntent = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityIntent(
                context = this,
                resumeFromTile = resumeLastSession
            )
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
    }

    private fun updateTileState() {
        val pm = ObsidianApplication.getPlayerManagerOrNull()
        if (pm == null) {
            applyTileVisuals(
                track = null,
                isPlaying = false,
                positionMs = 0L,
                isColdSnapshot = false
            )
            return
        }
        val isPlaying = pm.isPlaying() || pm.playWhenReady()
        val currentTrack = pm.getCurrentTrack()
        val posMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L)
        applyTileVisuals(
            track = currentTrack,
            isPlaying = isPlaying && currentTrack != null,
            positionMs = posMs,
            isColdSnapshot = false
        )
    }

    private fun applyTileVisuals(
        track: DownloadedTrack?,
        isPlaying: Boolean,
        positionMs: Long,
        isColdSnapshot: Boolean
    ) {
        val tile = qsTile ?: return
        try {
            tile.state = when {
                isPlaying -> Tile.STATE_ACTIVE
                track != null -> Tile.STATE_INACTIVE
                else -> Tile.STATE_INACTIVE
            }

            val iconRes = when {
                isPlaying -> R.drawable.ic_notif_pause
                track != null -> R.drawable.ic_notif_play
                else -> R.drawable.ic_notification_obsidian
            }
            tile.icon = Icon.createWithResource(this, iconRes)

            tile.label = track?.title?.takeIf { it.isNotBlank() } ?: "Auvelis"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val liveLyricsEnabled = runCatching {
                    ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
                }.getOrDefault(true)

                tile.subtitle = when {
                    track == null -> "Tap to open"
                    isColdSnapshot -> "Resume • ${track.artist.ifBlank { track.album }}"
                    isPlaying -> MediaNotificationManager.resolveNotificationSubtitle(
                        track = track,
                        positionMs = positionMs,
                        liveLyricsEnabled = liveLyricsEnabled
                    )
                    else -> "Paused • ${track.artist.ifBlank { track.album }}"
                }
            }
            tile.updateTile()
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ObsidianPlaybackTileService.applyTileVisuals")
        }
    }

    companion object {
        internal fun hasSavedResumeSession(context: Context): Boolean {
            val appCtx = context.applicationContext ?: context
            val prefs = appCtx.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
            if (prefs.getLong("lastPlayedTrackId", 0L) != 0L) return true
            if (!prefs.getString("lastPlayedTrackJson", null).isNullOrBlank()) return true

            val snapshotFile = File(appCtx.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME)
            if (snapshotFile.exists() && snapshotFile.length() > 0L) return true
            val backupFile = File(appCtx.filesDir, SettingsRepository.SNAPSHOT_BACKUP_FILE_NAME)
            if (backupFile.exists() && backupFile.length() > 0L) return true

            // Legacy keys fallback
            return prefs.getLong("last_track_id", -1L) != -1L ||
                !prefs.getString("session_snapshot_v1", null).isNullOrBlank()
        }

        fun requestTileUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    val appCtx = context.applicationContext
                    requestListeningState(
                        appCtx,
                        ComponentName(appCtx, ObsidianPlaybackTileService::class.java)
                    )
                }
            }
        }
    }
}
