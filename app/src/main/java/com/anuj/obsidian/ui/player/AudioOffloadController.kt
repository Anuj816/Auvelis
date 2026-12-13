package com.anuj.obsidian.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import com.anuj.obsidian.audio.usb.DacClassification
import com.anuj.obsidian.audio.usb.UsbDacOutputManager
import com.anuj.obsidian.ui.dsp.ObsidianDspEngine
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

/**
 * Coordinates hardware Audio Offload eligibility and Media3 [TrackSelectionParameters.AudioOffloadPreferences].
 * Hardware offload is enabled only when no software PCM tap (DSP, Volume Normalization, or ProjectM/AudioAnalysis)
 * requires real-time PCM buffers, speed/pitch are unit (1.0x), and output is not routed over Bluetooth A2DP/BLE
 * (where OEM compressed offload clocks drift and cause mid-song catch-up speed bursts).
 */
@OptIn(UnstableApi::class)
object AudioOffloadController {

    fun isOffloadEligible(
        hasActiveDsp: Boolean,
        isVolumeNormalizationEnabled: Boolean,
        isProjectMActive: Boolean,
        isDacOffloadSupported: Boolean,
        isBluetoothOutput: Boolean = false,
        playbackSpeed: Float = 1.0f,
        playbackPitch: Float = 1.0f,
        isAudioAnalysisActive: Boolean = false
    ): Boolean {
        val isUnitTempo = abs(playbackSpeed - 1.0f) < 0.005f && abs(playbackPitch - 1.0f) < 0.005f
        return !hasActiveDsp &&
            !isVolumeNormalizationEnabled &&
            !isProjectMActive &&
            !isAudioAnalysisActive &&
            !isBluetoothOutput &&
            isUnitTempo &&
            isDacOffloadSupported
    }

    fun buildOffloadPreferences(shouldEnable: Boolean): TrackSelectionParameters.AudioOffloadPreferences {
        return TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(
                if (shouldEnable) {
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                } else {
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                }
            )
            .setIsGaplessSupportRequired(true)
            .build()
    }

    fun evaluateCurrentEligibility(
        isVolumeNormalizationEnabled: Boolean,
        playbackSpeed: Float = 1.0f,
        playbackPitch: Float = 1.0f
    ): Boolean {
        val info = UsbDacOutputManager.dacInfo.value
        val isBt = info.classification == DacClassification.BLUETOOTH_HD
        return isOffloadEligible(
            hasActiveDsp = ObsidianDspEngine.hasActiveProcessing(),
            isVolumeNormalizationEnabled = isVolumeNormalizationEnabled,
            isProjectMActive = ProjectMNative.isNativeInitialized,
            isDacOffloadSupported = info.isOffloadSupported,
            isBluetoothOutput = isBt,
            playbackSpeed = playbackSpeed,
            playbackPitch = playbackPitch,
            isAudioAnalysisActive = AudioAnalysisEngine.shouldProcessAudioPcm()
        )
    }

    fun observeOffloadEligibility(
        scope: CoroutineScope,
        isVolumeNormalizationEnabledProvider: () -> Boolean,
        playbackSpeedProvider: () -> Float = { 1.0f },
        playbackPitchProvider: () -> Float = { 1.0f },
        onEligibilityChanged: (Boolean) -> Unit
    ): Job {
        return scope.safeLaunch("AudioOffloadObserver", Dispatchers.Main) {
            combine(
                ObsidianDspEngine.dspState,
                UsbDacOutputManager.dacInfo
                    .map { it.isOffloadSupported to (it.classification == DacClassification.BLUETOOTH_HD) }
                    .distinctUntilChanged()
            ) { dspState, (offloadSupported, isBt) ->
                isOffloadEligible(
                    hasActiveDsp = ObsidianDspEngine.hasActiveProcessing(dspState),
                    isVolumeNormalizationEnabled = isVolumeNormalizationEnabledProvider(),
                    isProjectMActive = ProjectMNative.isNativeInitialized,
                    isDacOffloadSupported = offloadSupported,
                    isBluetoothOutput = isBt,
                    playbackSpeed = playbackSpeedProvider(),
                    playbackPitch = playbackPitchProvider(),
                    isAudioAnalysisActive = AudioAnalysisEngine.shouldProcessAudioPcm()
                )
            }
                .distinctUntilChanged()
                .collect { eligible ->
                    onEligibilityChanged(eligible)
                }
        }
    }
}

