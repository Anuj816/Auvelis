package com.anuj.obsidian.ui.viewmodel

import android.app.Application
import com.anuj.obsidian.audio.analysis.AudioLibraryAnalysisWorker
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.QueueReturnMode
import com.anuj.obsidian.data.repository.AutoBackupWorker
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.dsp.DspDeviceProfileManager
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.flow.StateFlow

/**
 * Handles straightforward AppSettings persistence and auxiliary triggers extracted from ObsidianViewModel.
 */
internal class ViewModelSettingsPersistenceCoordinator(
    private val application: Application,
    private val repository: ObsidianRepository,
    private val playerManager: AudioPlayerManager,
    private val settingsFlow: StateFlow<AppSettings>,
    private val showToast: (String) -> Unit
) {
    fun dismissCoachMark(id: String) {
        when (id) {
            "mini_player_swipe" -> repository.updateSettings { it.copy(hasSeenCoachMarkMiniPlayerSwipe = true) }
            "shuffle_long_press" -> repository.updateSettings { it.copy(hasSeenCoachMarkShuffleLongPress = true) }
            "settings_swipe" -> repository.updateSettings { it.copy(hasSeenCoachMarkSettingsSwipe = true) }
        }
    }

    fun completeOnboarding(defaultTab: String = "SONGS") {
        repository.updateSettings {
            it.copy(hasCompletedOnboarding = true, defaultLibraryTab = defaultTab)
        }
    }

    fun selectThemePreset(presetId: String) {
        val cur = settingsFlow.value
        val nextMode = if (presetId == "monochrome") cur.themeMode else "tinted"
        repository.updateSettings {
            it.copy(themePreset = presetId, themeMode = nextMode)
        }
    }

    fun setCustomColors(primaryHex: Long, secondaryHex: Long, backgroundHex: Long) {
        val cur = settingsFlow.value
        val nextMode = if (backgroundHex == 0xFF000000L) "pitch_black" else "tinted"
        repository.persistThemeSettings(
            themePreset = "custom",
            customPrim = primaryHex,
            customSec = secondaryHex,
            customBg = backgroundHex,
            perfMode = cur.visualizerPerformanceMode,
            themeMode = nextMode
        )
    }

    fun setVisualizerShowEverywhere(enabled: Boolean) {
        repository.persistVisualizerShowEverywhere(enabled)
        if (enabled) {
            DevicePerformanceManager.resetRuntimeThrottle()
        }
    }

    fun setCustomDownloadFolder(uriStr: String, displayPath: String) {
        repository.updateSettings {
            it.copy(
                customDownloadFolderUri = uriStr,
                customDownloadFolderName = displayPath,
                downloadDestinationMode = "CUSTOM_FOLDER"
            )
        }
    }

    fun clearCustomDownloadFolder() {
        repository.updateSettings {
            it.copy(
                customDownloadFolderUri = "",
                customDownloadFolderName = "",
                downloadDestinationMode = "APP_MUSIC"
            )
        }
    }

    fun setPlaybackEngineMode(mode: String) {
        repository.persistDualDeckEngineSettings(engineMode = mode)
        playerManager.setPlaybackEngineMode(mode)
    }

    fun setLiveLyricsInNotificationEnabled(enabled: Boolean) {
        repository.persistLiveLyricsInNotification(enabled)
        ObsidianPlaybackService.onLyricsStateChanged()
    }

    fun setDiscordRichPresenceEnabled(enabled: Boolean) {
        repository.persistDiscordRichPresence(enabled)
    }

    fun setDiscordUserToken(token: String) {
        repository.persistDiscordUserToken(token)
    }

    fun setAutoSwitchDspByDevice(enabled: Boolean) {
        repository.persistDeviceDspAutoSwitch(enabled)
        DspDeviceProfileManager.setAutoSwitchEnabled(enabled)
    }

    fun setScheduledAutoBackupEnabled(enabled: Boolean) {
        repository.persistAutoBackupConfig(enabled)
        AutoBackupWorker.scheduleIfEnabled(application, enabled)
    }

    fun triggerAudioLibraryAnalysis() {
        AudioLibraryAnalysisWorker.enqueue(application, expedited = true)
        showToast("EBU R128 LUFS, BPM & Key analysis started in background")
    }

    fun setQueueReturnMode(mode: QueueReturnMode) {
        repository.persistQueueReturnMode(mode.name)
    }
}
