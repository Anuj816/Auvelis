package com.anuj.obsidian.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.audio.dj.ObsidianDjDeckEngine
import com.anuj.obsidian.audio.dualdeck.ObsidianDualDeckEngine

/**
 * Coordinates Android audio focus transitions, headset disconnect/reconnect policies
 * (`headsetFadeOutOnDisconnect`, `headsetAutoresume`), USB DAC / Bluetooth route changes,
 * dual-deck AutoMix secondary deck coexistence (`handleAudioFocus = false`), and DSP/EQ
 * session re-attachment.
 */
@OptIn(UnstableApi::class)
class AudioFocusCoordinator(
    private val context: Context,
    private val dualDeckEngine: ObsidianDualDeckEngine,
    private val onPrimaryFocusLost: () -> Unit,
    private val onTransientFocusRegained: () -> Unit,
    private val onHeadsetAutoResumeRequested: () -> Unit,
    private val onAudioRouteChangedReattachDsp: () -> Unit,
    private val onHeadsetDisconnectFadeOutRequested: (durationMs: Long) -> Unit = { _ -> onPrimaryFocusLost() },
    private val isPrimaryPlayingProvider: () -> Boolean = { false }
) {
    companion object {
        private const val TAG = "AudioFocusCoordinator"
    }

    @Volatile
    private var wasTransientlySuppressed: Boolean = false
    @Volatile
    private var pausedByHeadsetDisconnect: Boolean = false
    @Volatile
    private var isFadingOutForDisconnect: Boolean = false
    @Volatile
    var headsetAutoresumeEnabled: Boolean = false
    @Volatile
    var headsetFadeOutOnDisconnect: Boolean = false
    @Volatile
    var headsetFadeOutDurationSec: Float = 1.5f

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var isDeviceCallbackRegistered = false
    private var isNoisyReceiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            if (!headsetFadeOutOnDisconnect || !isPrimaryPlayingProvider()) return
            triggerDisconnectFadeOut("ACTION_AUDIO_BECOMING_NOISY")
        }
    }

    private fun triggerDisconnectFadeOut(source: String) {
        if (isFadingOutForDisconnect) return
        isFadingOutForDisconnect = true
        wasTransientlySuppressed = false
        pausedByHeadsetDisconnect = true
        val fadeMs = (headsetFadeOutDurationSec.coerceIn(0.2f, 5.0f) * 1000f).toLong()
        Log.i(TAG, "$source: smooth fade-out (${fadeMs}ms) on headset/BT disconnect")
        silenceAuxiliaryDecks(cancelAutoMix = true)
        onHeadsetDisconnectFadeOutRequested(fadeMs)
    }

    private val routeCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (addedDevices.isNullOrEmpty()) return
            val addedHeadset = addedDevices.any { isHeadsetOrExternalAudioSink(it) }
            if (addedHeadset) {
                isFadingOutForDisconnect = false
                Log.i(TAG, "External/headset audio sink connected; re-syncing DSP route")
                onAudioRouteChangedReattachDsp()
                if (pausedByHeadsetDisconnect && headsetAutoresumeEnabled) {
                    pausedByHeadsetDisconnect = false
                    Log.i(TAG, "headsetAutoresume enabled: resuming primary playback after headset reconnect")
                    onHeadsetAutoResumeRequested()
                }
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (removedDevices.isNullOrEmpty()) return
            val removedExternal = removedDevices.any { isHeadsetOrExternalAudioSink(it) }
            if (removedExternal) {
                Log.i(TAG, "External/headset audio sink removed; refreshing DSP session")
                onAudioRouteChangedReattachDsp()
                val anyExternalRemaining = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    ?.any { isHeadsetOrExternalAudioSink(it) } == true
                if (!anyExternalRemaining && headsetFadeOutOnDisconnect && isPrimaryPlayingProvider()) {
                    triggerDisconnectFadeOut("onAudioDevicesRemoved")
                }
            }
        }
    }

    init {
        registerRouteCallback()
        registerNoisyReceiver()
    }

    private fun registerRouteCallback() {
        if (isDeviceCallbackRegistered) return
        val am = audioManager ?: return
        runCatching {
            am.registerAudioDeviceCallback(routeCallback, Handler(Looper.getMainLooper()))
            isDeviceCallbackRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed registering AudioDeviceCallback: ${it.message}")
        }
    }

    private fun registerNoisyReceiver() {
        if (isNoisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_EXPORTED
            )
            isNoisyReceiverRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed registering AUDIO_BECOMING_NOISY receiver: ${it.message}")
        }
    }

    fun updateHeadsetPolicy(autoresume: Boolean, fadeOut: Boolean, fadeOutDurSec: Float) {
        headsetAutoresumeEnabled = autoresume
        headsetFadeOutOnDisconnect = fadeOut
        headsetFadeOutDurationSec = fadeOutDurSec.coerceIn(0.2f, 5.0f)
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) {
            when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> {
                    Log.i(TAG, "Permanent audio focus loss: pausing secondary AutoMix & DJ decks")
                    wasTransientlySuppressed = false
                    isFadingOutForDisconnect = false
                    pausedByHeadsetDisconnect = false
                    silenceAuxiliaryDecks(cancelAutoMix = true)
                    onPrimaryFocusLost()
                }
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> {
                    Log.i(TAG, "ACTION_AUDIO_BECOMING_NOISY (headset/BT unplug): pausing secondary AutoMix & DJ decks (fadeOut=$headsetFadeOutOnDisconnect)")
                    wasTransientlySuppressed = false
                    pausedByHeadsetDisconnect = true
                    silenceAuxiliaryDecks(cancelAutoMix = true)
                    if (headsetFadeOutOnDisconnect) {
                        val fadeMs = (headsetFadeOutDurationSec.coerceIn(0.2f, 5.0f) * 1000f).toLong()
                        onHeadsetDisconnectFadeOutRequested(fadeMs)
                    } else {
                        onPrimaryFocusLost()
                    }
                }
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> {
                    // Preserve pausedByHeadsetDisconnect if pause originated from disconnect fade-out completion
                    if (isFadingOutForDisconnect) {
                        isFadingOutForDisconnect = false
                    } else {
                        pausedByHeadsetDisconnect = false
                    }
                }
            }
        } else {
            isFadingOutForDisconnect = false
            pausedByHeadsetDisconnect = false
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST ||
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
            ) {
                runCatching { ObsidianDjDeckEngine.pauseAllDecks() }
                    .onFailure { Log.w(TAG, "Failed pausing DJ decks on primary start: ${it.message}") }
            }
        }
    }

    fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int, primaryPlayWhenReady: Boolean) {
        when (playbackSuppressionReason) {
            Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> {
                Log.i(TAG, "Transient audio focus loss: suspending secondary AutoMix & DJ decks")
                wasTransientlySuppressed = true
                silenceAuxiliaryDecks(cancelAutoMix = false)
            }
            Player.PLAYBACK_SUPPRESSION_REASON_NONE -> {
                if (wasTransientlySuppressed) {
                    wasTransientlySuppressed = false
                    Log.i(TAG, "Audio focus regained (primaryPlayWhenReady=$primaryPlayWhenReady)")
                    if (dualDeckEngine.isAutoMixInProgress) {
                        dualDeckEngine.cancelAndResetAutoMix()
                    }
                    if (primaryPlayWhenReady) {
                        onTransientFocusRegained()
                    }
                }
            }
        }
    }

    fun release() {
        if (isDeviceCallbackRegistered) {
            runCatching { audioManager?.unregisterAudioDeviceCallback(routeCallback) }
                .onFailure { Log.w(TAG, "Failed unregistering AudioDeviceCallback: ${it.message}") }
            isDeviceCallbackRegistered = false
        }
        if (isNoisyReceiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(noisyReceiver) }
                .onFailure { Log.w(TAG, "Failed unregistering AUDIO_BECOMING_NOISY receiver: ${it.message}") }
            isNoisyReceiverRegistered = false
        }
    }

    private fun silenceAuxiliaryDecks(cancelAutoMix: Boolean) {
        if (cancelAutoMix || dualDeckEngine.isAutoMixInProgress) {
            runCatching { dualDeckEngine.cancelAndResetAutoMix() }
                .onFailure { Log.w(TAG, "Failed cancelling AutoMix deck on focus loss: ${it.message}") }
        } else {
            runCatching {
                dualDeckEngine.secondaryDeckPlayer?.let { sec ->
                    if (sec.isPlaying || sec.playWhenReady) {
                        sec.pause()
                    }
                }
            }.onFailure { Log.w(TAG, "Failed pausing secondary deck on focus loss: ${it.message}") }
        }
        runCatching { ObsidianDjDeckEngine.pauseAllDecks() }
            .onFailure { Log.w(TAG, "Failed pausing DJ decks on focus loss: ${it.message}") }
        if (cancelAutoMix) {
            runCatching { com.anuj.obsidian.audio.mastering.NeuralFocusSynthController.stop() }
                .onFailure { Log.w(TAG, "Failed stopping NeuralFocusSynthController on focus loss: ${it.message}") }
        }
    }

    private fun isHeadsetOrExternalAudioSink(device: AudioDeviceInfo): Boolean {
        if (!device.isSink) return false
        return device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && device.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                ))
    }
}
