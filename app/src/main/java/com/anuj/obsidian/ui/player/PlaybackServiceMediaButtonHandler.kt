package com.anuj.obsidian.ui.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.audio.diagnostics.AudioLatencyDiagnosticEngine

/**
 * Isolated hardware/Bluetooth/notification media button dispatcher extracted from ObsidianPlaybackService.
 * Dispatches dedicated transport keys with 0ms delay and preserves multi-tap detection for single-button
 * wired headset hooks (1x play/pause, 2x next, 3x previous) with 40ms electrical bounce protection.
 */
internal class PlaybackServiceMediaButtonHandler(
    private val onStateChanged: () -> Unit
) {
    private var headsetHookTapCount = 0
    private var lastHeadsetHookTapTime = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val headsetHookRunnable = Runnable {
        val count = headsetHookTapCount
        headsetHookTapCount = 0
        val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return@Runnable
        when (count) {
            1 -> pm.togglePlayPause()
            2 -> pm.skipToNext()
            else -> if (count >= 3) pm.skipToPrevious()
        }
    }

    fun cleanup() {
        headsetHookTapCount = 0
        mainHandler.removeCallbacksAndMessages(null)
    }

    fun handleMediaButtonKeyEvent(keyEvent: KeyEvent): Boolean {
        if (keyEvent.action != KeyEvent.ACTION_DOWN || keyEvent.repeatCount != 0) {
            return false
        }
        val startNs = System.nanoTime()
        val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return false
        return when (keyEvent.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                pm.togglePlayPause()
                AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                    "KEYCODE_MEDIA_PLAY_PAUSE",
                    (System.nanoTime() - startNs) / 1_000_000L
                )
                onStateChanged()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                pm.play()
                AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                    "KEYCODE_MEDIA_PLAY",
                    (System.nanoTime() - startNs) / 1_000_000L
                )
                onStateChanged()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                pm.pause()
                AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                    "KEYCODE_MEDIA_PAUSE",
                    (System.nanoTime() - startNs) / 1_000_000L
                )
                onStateChanged()
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                pm.skipToNext()
                AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                    "KEYCODE_MEDIA_NEXT",
                    (System.nanoTime() - startNs) / 1_000_000L
                )
                onStateChanged()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                pm.skipToPrevious()
                AudioLatencyDiagnosticEngine.recordCommandDispatchLatency(
                    "KEYCODE_MEDIA_PREVIOUS",
                    (System.nanoTime() - startNs) / 1_000_000L
                )
                onStateChanged()
                true
            }
            KeyEvent.KEYCODE_HEADSETHOOK -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastHeadsetHookTapTime < 40L) {
                    return true
                }
                if (now - lastHeadsetHookTapTime > 380L) {
                    headsetHookTapCount = 0
                }
                headsetHookTapCount++
                lastHeadsetHookTapTime = now
                mainHandler.removeCallbacks(headsetHookRunnable)
                if (headsetHookTapCount >= 3) {
                    headsetHookRunnable.run()
                } else {
                    mainHandler.postDelayed(headsetHookRunnable, 240L)
                }
                true
            }
            else -> false
        }
    }
}
