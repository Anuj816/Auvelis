package com.anuj.obsidian.data.repository

import android.content.Context
import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.TrackDao
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.PlayerControlPrefs
import com.anuj.obsidian.data.model.DspState
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.FullPlaybackState
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * SettingsRepository: Manages application-wide settings, user preferences persistence (SharedPreferences),
 * and playback state persistence across app restarts.
 */
class SettingsRepository(
    private val context: Context,
    private val trackDao: TrackDao,
    private val scope: CoroutineScope,
    private val secretCrypto: SecretPrefsCrypto = SecretPrefsCrypto()
) {
    private val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
    private val prefsWriteLock = Any()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        loadSettingsFromPreferences()
    }

    internal fun appContextForBackup(): Context = context.applicationContext

    private fun loadSettingsFromPreferences() = synchronized(prefsWriteLock) {
        try {
            var migrationEditor: android.content.SharedPreferences.Editor? = null
            fun editor(): android.content.SharedPreferences.Editor =
                migrationEditor ?: prefs.edit().also { migrationEditor = it }

            // Lightweight preferences schema version anchor for clean future default migrations
            val currentPrefsSchema = prefs.getInt(KEY_PREFS_SCHEMA_VERSION, 0)
            if (currentPrefsSchema < CURRENT_PREFS_SCHEMA_VERSION) {
                editor().putInt(KEY_PREFS_SCHEMA_VERSION, CURRENT_PREFS_SCHEMA_VERSION)
            }
            val savedThemeMode = prefs.getString("themeMode", "tinted") ?: "tinted"
            var resolvedPresetOverride: String? = null
            if (!prefs.getBoolean("velvet_theme_default_v2", false)) {
                val existingPreset = prefs.getString("themePreset", null)
                val ed = editor().putBoolean("velvet_theme_default_v2", true)
                if (existingPreset == null || existingPreset == "auvelis") {
                    ed.putString("themePreset", "velvet")
                    resolvedPresetOverride = "velvet"
                }
            }
            val savedPreset = resolvedPresetOverride ?: (prefs.getString("themePreset", "velvet") ?: "velvet")
            val savedPrim = prefs.getLong("customPrimaryColor", 0xFFFA243CL)
            val savedSec = prefs.getLong("customSecondaryColor", 0xFF64D2FFL)
            val savedBg = prefs.getLong("customBackgroundColor", 0xFF000000L)
            val savedPerf = prefs.getString("visualizerPerformanceMode", "smooth_60") ?: "smooth_60"
            val savedAudioQuality = prefs.getString("audioQualityId", "hi_res_96") ?: "hi_res_96"
            val savedDownloadFormat = prefs.getString("downloadFormat", "FLAC") ?: "FLAC"
            val savedFilenameFormat = prefs.getString("filenameFormat", "{artist} - {title}") ?: "{artist} - {title}"
            val savedEmbedLyrics = prefs.getBoolean("embedLyrics", true)
            val savedGenerateLrc = prefs.getBoolean("generateLrcFile", false)
            val savedEmbedMaxArt = prefs.getBoolean("embedMaxCoverArt", true)
            val savedDownloadDestMode = prefs.getString("downloadDestinationMode", "APP_MUSIC") ?: "APP_MUSIC"
            val savedCustomDownloadUri = prefs.getString("customDownloadFolderUri", "") ?: ""
            val savedCustomDownloadName = prefs.getString("customDownloadFolderName", "") ?: ""
            val savedDownloadConcurrentThreads = prefs.getInt("downloadConcurrentThreads", 3).coerceIn(1, 5)
            val savedDownloadOverWifiOnly = prefs.getBoolean("downloadOverWifiOnly", false)
            val savedAutoRetryFailed = prefs.getBoolean("autoRetryFailed", true)
            val savedGapless = prefs.getBoolean("gaplessPlayback", true)
            val savedCrossfade = prefs.getFloat("crossfadeDurationSec", 0f)
            val savedVolNorm = prefs.getBoolean("volumeNormalizationEnabled", false)
            val savedOfflineMode = prefs.getBoolean("offlineMode", false)
            val savedAutoplayOnLaunch = prefs.getBoolean("autoplayOnLaunch", false)
            val savedTrackId = prefs.getLong("lastPlayedTrackId", 0L)
            val savedPos = prefs.getFloat("lastPlayedPositionSec", 0f)
            val savedTrackJson = prefs.getString("lastPlayedTrackJson", "") ?: ""
            val savedVisualizerPresetId = prefs.getInt("lastVisualizerPresetId", 2001)
            val savedVisualizerPresetName = prefs.getString("lastVisualizerPresetName", "") ?: ""
            val savedVisualizerPresetPath = prefs.getString("lastVisualizerPresetPath", "") ?: ""
            val savedVisualizerMaster = prefs.getBoolean("visualizerMasterEnabled", true)
            val savedVisualizerAboveChrome = prefs.getBoolean("visualizerAboveChrome", false)
            val savedVisualizerBgMode = prefs.getString("visualizerBackgroundMode", "dynamic") ?: "dynamic"
            val savedVisualizerFpsLimit = prefs.getInt("visualizerFpsLimit", 60)
            val savedVisualizerStyleCategory = prefs.getString("visualizerStyleCategory", "MILKDROP") ?: "MILKDROP"
            val savedVisualizerCycleMode = prefs.getString("visualizerCycleMode", "off") ?: "off"
            val migratedVisualizerDefaults = !prefs.getBoolean("visualizer_default_off_v1", false)
            if (migratedVisualizerDefaults) {
                editor()
                    .putBoolean("backgroundVisualizerEnabled", false)
                    .putBoolean("visualizerShowEverywhere", false)
                    .putBoolean("visualizer_default_off_v1", true)
            }
            val savedBgVisualizer = if (migratedVisualizerDefaults) {
                false
            } else if (!prefs.contains("backgroundVisualizerEnabled")) {
                editor().putBoolean("backgroundVisualizerEnabled", false)
                false
            } else {
                prefs.getBoolean("backgroundVisualizerEnabled", false)
            }
            val savedVisualizerShowEverywhere = if (migratedVisualizerDefaults) {
                false
            } else {
                prefs.getBoolean("visualizerShowEverywhere", false)
            }
            val savedVisualizerAlpha = prefs.getFloat("visualizerAlpha", 0.85f)
            val savedVisualizerColorMode = prefs.getString("visualizerColorMode", "ORIGINAL") ?: "ORIGINAL"
            val savedInactivityTimeout = prefs.getInt("inactivityTimeoutMinutes", 60)
            val savedAutoplayMode = prefs.getString("autoplayMode", "AUTOPLAY_LIBRARY") ?: "AUTOPLAY_LIBRARY"
            val savedAdvancedShuffleMode = prefs.getString("advancedShuffleMode", "SHUFFLE_OFF") ?: "SHUFFLE_OFF"
            val savedQueueReturnMode = prefs.getString("queueReturnMode", "RETURN_TO_PREVIOUS") ?: "RETURN_TO_PREVIOUS"
            val savedHeadsetAutoresume = prefs.getBoolean("headsetAutoresume", false)
            val savedHeadsetFadeOut = prefs.getBoolean("headsetFadeOutOnDisconnect", false)
            val savedHeadsetFadeOutDur = prefs.getFloat("headsetFadeOutDurationSec", 1.5f)
            val savedDynamicCanvasEnabled = prefs.getBoolean("dynamicCanvasEnabled", false)
            val savedDynamicCanvasPreset = prefs.getString("dynamicCanvasPreset", "cosmic_nebula") ?: "cosmic_nebula"
            val savedDynamicCanvasAlpha = prefs.getFloat("dynamicCanvasAlpha", 0.85f).coerceIn(0.15f, 1.0f)
            val savedDynamicMaterialYouEnabled = prefs.getBoolean("dynamicMaterialYouEnabled", false)
            val savedHasCompletedOnboarding = prefs.getBoolean("hasCompletedOnboarding", false)
            val savedDefaultLibraryTab = prefs.getString("defaultLibraryTab", "SONGS") ?: "SONGS"
            val savedHasSeenCoachMarkMiniPlayerSwipe = prefs.getBoolean("hasSeenCoachMarkMiniPlayerSwipe", false)
            val savedHasSeenCoachMarkShuffleLongPress = prefs.getBoolean("hasSeenCoachMarkShuffleLongPress", false)
            val savedHasSeenCoachMarkSettingsSwipe = prefs.getBoolean("hasSeenCoachMarkSettingsSwipe", false)
            val migratedLayoutBounds = !prefs.getBoolean("showLayoutBounds_v2_initialized", false)
            if (migratedLayoutBounds) {
                editor()
                    .putBoolean("showLayoutBounds", false)
                    .putBoolean("showLayoutBounds_v2_initialized", true)
            }
            val savedShowLayoutBounds = if (migratedLayoutBounds) false else prefs.getBoolean("showLayoutBounds", false)
            // Token-based presence was replaced by the tokenless Discord app RPC bridge.
            if (prefs.contains("discordUserToken")) {
                editor().remove("discordUserToken")
            }
            migrationEditor?.apply()
            val savedCustomRepoUrl = prefs.getString(
                "customRepoUrl",
                "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/registry.json"
            ) ?: "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/registry.json"
            // Plain-persisted (not readSecret): YtDlpEngine reads these keys
            // directly from prefs; encrypted values would need Keystore there.
            val savedYtRelayBaseUrl = prefs.getString("ytRelayBaseUrl", "") ?: ""
            val savedYtRelayToken = prefs.getString("ytRelayToken", "") ?: ""
            val savedOdesliApiKey = prefs.getString("odesliApiKey", "") ?: ""
            val savedSingleProviderMode = prefs.getBoolean("singleProviderMode", false)
            val savedPreferredProviderId = prefs.getString("preferredProviderId", "jiosaavn") ?: "jiosaavn"
            val savedPlaybackEngineMode = "OBSIDIAN_ENGINE"
            val savedDualDeckAutoMixEnabled = prefs.getBoolean("dualDeckAutoMixEnabled", true)
            val savedDualDeckAutoMixDurationSec = prefs.getFloat("dualDeckAutoMixDurationSec", 6.0f)
            val savedDualDeckAAudioLowLatency = prefs.getBoolean("dualDeckAAudioLowLatency", true)
            val savedDualDeckReplayGainMode = prefs.getString("dualDeckReplayGainMode", "SMART_AUTO") ?: "SMART_AUTO"
            val savedSmartShuffleMode = prefs.getString("smartShuffleMode", "OFF") ?: "OFF"
            val savedPlayerControlsFadeEnabled = prefs.getBoolean("playerControlsFadeEnabled", false)
            val savedPlayerControlsFadeOpacity = prefs.getFloat("playerControlsFadeOpacity", 0.25f)
            val savedLiquidGlassEnabled = prefs.getBoolean("liquidGlassEnabled", true)
            val savedLiquidGlassIntensity = prefs.getFloat("liquidGlassIntensity", 0.8f)
            // One-time migration: builds before the glass-on default persisted
            // enabled=false + intensity=0.25 on every settings save, so existing
            // installs would never see liquid glass. Flip those legacy defaults
            // once (explicit later toggles persist normally via the marker).
            val migrateLiquidGlass = !savedLiquidGlassEnabled &&
                savedLiquidGlassIntensity <= 0.25f &&
                !prefs.contains("liquidGlassMigratedV2")
            if (migrateLiquidGlass) {
                prefs.edit()
                    .putBoolean("liquidGlassEnabled", true)
                    .putFloat("liquidGlassIntensity", 0.8f)
                    .putBoolean("liquidGlassMigratedV2", true)
                    .apply()
            }
            val effectiveLiquidGlassEnabled = if (migrateLiquidGlass) true else savedLiquidGlassEnabled
            val effectiveLiquidGlassIntensity = if (migrateLiquidGlass) 0.8f else savedLiquidGlassIntensity
            val savedLastFmEnabled = prefs.getBoolean("lastFmEnabled", false)
            val savedLastFmUsername = prefs.getString("lastFmUsername", "") ?: ""
            fun readSecret(name: String): String = secretCrypto.readMigrating(
                stored = prefs.getString(name, "") ?: "",
                persistEncrypted = { encrypted -> prefs.edit().putString(name, encrypted).apply() }
            )
            val savedLastFmSessionKey = readSecret("lastFmSessionKey")
            val savedLastFmApiKey = readSecret("lastFmApiKey")
            val savedLastFmApiSecret = readSecret("lastFmApiSecret")
            val savedListenBrainzEnabled = prefs.getBoolean("listenBrainzEnabled", false)
            val savedListenBrainzToken = readSecret("listenBrainzToken")
            val savedLiveLyricsInNotificationEnabled = prefs.getBoolean("liveLyricsInNotificationEnabled", true)
            val savedProgressiveBlurEnabled = prefs.getBoolean("progressiveBlurEnabled", false)
            val savedStoragePath = prefs.getString("storagePath", "") ?: ""
            val savedAutoSwitchDspByDevice = prefs.getBoolean("autoSwitchDspByDevice", true)
            val savedScheduledAutoBackupEnabled = prefs.getBoolean("scheduledAutoBackupEnabled", false)
            val savedLastAutoBackupTimestamp = prefs.getLong("lastAutoBackupTimestamp", 0L)
            val savedDiscordRichPresenceEnabled = prefs.getBoolean("discordRichPresenceEnabled", false)
            val savedSkipSilenceEnabled = prefs.getBoolean("skipSilenceEnabled", false)
            val savedFoldersSet = prefs.getStringSet("linkedMusicFolders", emptySet()) ?: emptySet()
            val savedHiddenFoldersSet = prefs.getStringSet("hiddenLibraryFolders", emptySet()) ?: emptySet()
            val savedPresetFoldersSet = prefs.getStringSet("linkedCustomPresetFolders", emptySet()) ?: emptySet()

            val parsedFolders = if (savedFoldersSet.isEmpty()) emptyList() else savedFoldersSet.mapNotNull { entry ->
                val sep = entry.indexOf('|')
                if (sep > 0) Pair(entry.substring(0, sep), entry.substring(sep + 1)) else null
            }
            val parsedHiddenFolders = if (savedHiddenFoldersSet.isEmpty()) {
                emptySet()
            } else {
                savedHiddenFoldersSet
                    .mapNotNull { raw ->
                        LibraryScannerRepository.normalizeFolderIdentifier(raw).takeIf { it.isNotBlank() }
                    }
                    .toSet()
            }
            val parsedPresetFolders = if (savedPresetFoldersSet.isEmpty()) emptyList() else savedPresetFoldersSet.mapNotNull { entry ->
                val sep = entry.indexOf('|')
                if (sep > 0) Pair(entry.substring(0, sep), entry.substring(sep + 1)) else null
            }

            _settings.value = _settings.value.copy(
                audioQualityId = savedAudioQuality,
                playerControlPrefs = loadPlayerControlPrefs(),
                filenameFormat = savedFilenameFormat,
                downloadFormat = savedDownloadFormat,
                downloadDestinationMode = savedDownloadDestMode,
                customDownloadFolderUri = savedCustomDownloadUri,
                customDownloadFolderName = savedCustomDownloadName,
                storagePath = savedStoragePath,
                embedLyrics = savedEmbedLyrics,
                generateLrcFile = savedGenerateLrc,
                embedMaxCoverArt = savedEmbedMaxArt,
                downloadConcurrentThreads = savedDownloadConcurrentThreads,
                downloadOverWifiOnly = savedDownloadOverWifiOnly,
                autoRetryFailed = savedAutoRetryFailed,
                linkedMusicFolders = parsedFolders,
                hiddenLibraryFolders = parsedHiddenFolders,
                linkedCustomPresetFolders = parsedPresetFolders,
                themeMode = savedThemeMode,
                themePreset = savedPreset,
                customPrimaryColor = savedPrim,
                customSecondaryColor = savedSec,
                customBackgroundColor = savedBg,
                visualizerPerformanceMode = savedPerf,
                gaplessPlayback = savedGapless,
                crossfadeDurationSec = savedCrossfade,
                volumeNormalizationEnabled = savedVolNorm,
                skipSilenceEnabled = savedSkipSilenceEnabled,
                offlineMode = savedOfflineMode,
                autoplayOnLaunch = savedAutoplayOnLaunch,
                lastPlayedTrackId = savedTrackId,
                lastPlayedPositionSec = savedPos,
                lastPlayedTrackJson = savedTrackJson,
                lastVisualizerPresetId = savedVisualizerPresetId,
                lastVisualizerPresetName = savedVisualizerPresetName,
                lastVisualizerPresetPath = savedVisualizerPresetPath,
                visualizerMasterEnabled = savedVisualizerMaster,
                visualizerAboveChrome = savedVisualizerAboveChrome,
                visualizerBackgroundMode = savedVisualizerBgMode,
                visualizerFpsLimit = savedVisualizerFpsLimit,
                visualizerStyleCategory = savedVisualizerStyleCategory,
                visualizerCycleMode = savedVisualizerCycleMode,
                backgroundVisualizerEnabled = savedBgVisualizer,
                visualizerShowEverywhere = savedVisualizerShowEverywhere,
                visualizerAlpha = savedVisualizerAlpha,
                visualizerColorMode = savedVisualizerColorMode,
                inactivityTimeoutMinutes = savedInactivityTimeout,
                autoplayMode = savedAutoplayMode,
                advancedShuffleMode = savedAdvancedShuffleMode,
                queueReturnMode = savedQueueReturnMode,
                headsetAutoresume = savedHeadsetAutoresume,
                headsetFadeOutOnDisconnect = savedHeadsetFadeOut,
                headsetFadeOutDurationSec = savedHeadsetFadeOutDur,
                dynamicCanvasEnabled = savedDynamicCanvasEnabled,
                dynamicCanvasPreset = savedDynamicCanvasPreset,
                dynamicCanvasAlpha = savedDynamicCanvasAlpha,
                dynamicMaterialYouEnabled = savedDynamicMaterialYouEnabled,
                hasCompletedOnboarding = savedHasCompletedOnboarding,
                defaultLibraryTab = savedDefaultLibraryTab,
                hasSeenCoachMarkMiniPlayerSwipe = savedHasSeenCoachMarkMiniPlayerSwipe,
                hasSeenCoachMarkShuffleLongPress = savedHasSeenCoachMarkShuffleLongPress,
                hasSeenCoachMarkSettingsSwipe = savedHasSeenCoachMarkSettingsSwipe,
                showLayoutBounds = savedShowLayoutBounds,
                customRepoUrl = savedCustomRepoUrl,
                ytRelayBaseUrl = savedYtRelayBaseUrl,
                ytRelayToken = savedYtRelayToken,
                odesliApiKey = savedOdesliApiKey,
                singleProviderMode = savedSingleProviderMode,
                preferredProviderId = savedPreferredProviderId,
                playbackEngineMode = savedPlaybackEngineMode,
                dualDeckAutoMixEnabled = savedDualDeckAutoMixEnabled,
                dualDeckAutoMixDurationSec = savedDualDeckAutoMixDurationSec.coerceIn(1f, 12f),
                dualDeckAAudioLowLatency = savedDualDeckAAudioLowLatency,
                dualDeckReplayGainMode = savedDualDeckReplayGainMode,
                smartShuffleMode = savedSmartShuffleMode,
                playerControlsFadeEnabled = savedPlayerControlsFadeEnabled,
                playerControlsFadeOpacity = savedPlayerControlsFadeOpacity.coerceIn(0.10f, 0.70f),
                liquidGlassEnabled = effectiveLiquidGlassEnabled,
                liquidGlassIntensity = effectiveLiquidGlassIntensity.coerceIn(0.25f, 1.0f),
                lastFmEnabled = savedLastFmEnabled,
                lastFmUsername = savedLastFmUsername,
                discordRichPresenceEnabled = savedDiscordRichPresenceEnabled,
                lastFmSessionKey = savedLastFmSessionKey,
                lastFmApiKey = savedLastFmApiKey,
                lastFmApiSecret = savedLastFmApiSecret,
                listenBrainzEnabled = savedListenBrainzEnabled,
                listenBrainzToken = savedListenBrainzToken,
                liveLyricsInNotificationEnabled = savedLiveLyricsInNotificationEnabled,
                progressiveBlurEnabled = savedProgressiveBlurEnabled,
                autoSwitchDspByDevice = savedAutoSwitchDspByDevice,
                scheduledAutoBackupEnabled = savedScheduledAutoBackupEnabled,
                lastAutoBackupTimestamp = savedLastAutoBackupTimestamp
            )
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.loadSettings")
            Log.e("SettingsRepository", "Failed to load preferences cleanly. Falling back to default settings.", e)
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = synchronized(prefsWriteLock) {
        val updated = transform(_settings.value)
        _settings.value = updated

        prefs.edit()
            .putString("audioQualityId", updated.audioQualityId)
            .putString("player_control_prefs_v1", encodePlayerControlPrefs(updated.playerControlPrefs))
            .putString("filenameFormat", updated.filenameFormat)
            .putString("downloadFormat", updated.downloadFormat)
            .putString("downloadDestinationMode", updated.downloadDestinationMode)
            .putString("customDownloadFolderUri", updated.customDownloadFolderUri)
            .putString("customDownloadFolderName", updated.customDownloadFolderName)
            .putBoolean("embedLyrics", updated.embedLyrics)
            .putBoolean("generateLrcFile", updated.generateLrcFile)
            .putBoolean("embedMaxCoverArt", updated.embedMaxCoverArt)
            .putInt("downloadConcurrentThreads", updated.downloadConcurrentThreads.coerceIn(1, 5))
            .putBoolean("downloadOverWifiOnly", updated.downloadOverWifiOnly)
            .putBoolean("autoRetryFailed", updated.autoRetryFailed)
            .putString("themeMode", updated.themeMode)
            .putString("themePreset", updated.themePreset)
            .putLong("customPrimaryColor", updated.customPrimaryColor)
            .putLong("customSecondaryColor", updated.customSecondaryColor)
            .putLong("customBackgroundColor", updated.customBackgroundColor)
            .putString("visualizerPerformanceMode", updated.visualizerPerformanceMode)
            .putBoolean("hasCompletedOnboarding", updated.hasCompletedOnboarding)
            .putString("defaultLibraryTab", updated.defaultLibraryTab)
            .putBoolean("hasSeenCoachMarkMiniPlayerSwipe", updated.hasSeenCoachMarkMiniPlayerSwipe)
            .putBoolean("hasSeenCoachMarkShuffleLongPress", updated.hasSeenCoachMarkShuffleLongPress)
            .putBoolean("hasSeenCoachMarkSettingsSwipe", updated.hasSeenCoachMarkSettingsSwipe)
            .putString("storagePath", updated.storagePath)
            .putString("customRepoUrl", updated.customRepoUrl)
            .putString("ytRelayBaseUrl", updated.ytRelayBaseUrl)
            .putString("ytRelayToken", updated.ytRelayToken)
            .putString("odesliApiKey", updated.odesliApiKey)
            .putBoolean("singleProviderMode", updated.singleProviderMode)
            .putString("preferredProviderId", updated.preferredProviderId)
            .putString("playbackEngineMode", "OBSIDIAN_ENGINE")
            .putBoolean("dualDeckAutoMixEnabled", updated.dualDeckAutoMixEnabled)
            .putFloat("dualDeckAutoMixDurationSec", updated.dualDeckAutoMixDurationSec)
            .putBoolean("dualDeckAAudioLowLatency", updated.dualDeckAAudioLowLatency)
            .putString("dualDeckReplayGainMode", updated.dualDeckReplayGainMode)
            .putString("smartShuffleMode", updated.smartShuffleMode)
            .putBoolean("playerControlsFadeEnabled", updated.playerControlsFadeEnabled)
            .putFloat("playerControlsFadeOpacity", updated.playerControlsFadeOpacity)
            .putBoolean("liquidGlassEnabled", updated.liquidGlassEnabled)
            .putFloat("liquidGlassIntensity", updated.liquidGlassIntensity)
            .putFloat("dynamicCanvasAlpha", updated.dynamicCanvasAlpha)
            .putBoolean("dynamicMaterialYouEnabled", updated.dynamicMaterialYouEnabled)
            .putBoolean("liveLyricsInNotificationEnabled", updated.liveLyricsInNotificationEnabled)
            .putBoolean("progressiveBlurEnabled", updated.progressiveBlurEnabled)
            .putBoolean("autoSwitchDspByDevice", updated.autoSwitchDspByDevice)
            .putBoolean("scheduledAutoBackupEnabled", updated.scheduledAutoBackupEnabled)
            .putLong("lastAutoBackupTimestamp", updated.lastAutoBackupTimestamp)
            .putBoolean("skipSilenceEnabled", updated.skipSilenceEnabled)
            .apply()
    }

    fun persistDownloadEngineSettings(
        concurrentThreads: Int = _settings.value.downloadConcurrentThreads,
        wifiOnly: Boolean = _settings.value.downloadOverWifiOnly,
        autoRetryFailed: Boolean = _settings.value.autoRetryFailed,
        destinationMode: String = _settings.value.downloadDestinationMode
    ) = synchronized(prefsWriteLock) {
        val clampedThreads = concurrentThreads.coerceIn(1, 5)
        val normalizedDest = when (destinationMode) {
            "APP_MUSIC", "CUSTOM_FOLDER", "SYSTEM_MUSIC" -> destinationMode
            else -> _settings.value.downloadDestinationMode
        }
        prefs.edit()
            .putInt("downloadConcurrentThreads", clampedThreads)
            .putBoolean("downloadOverWifiOnly", wifiOnly)
            .putBoolean("autoRetryFailed", autoRetryFailed)
            .putString("downloadDestinationMode", normalizedDest)
            .apply()
        _settings.value = _settings.value.copy(
            downloadConcurrentThreads = clampedThreads,
            downloadOverWifiOnly = wifiOnly,
            autoRetryFailed = autoRetryFailed,
            downloadDestinationMode = normalizedDest
        )
    }

    fun persistThemeMode(themeMode: String) = synchronized(prefsWriteLock) {
        prefs.edit().putString("themeMode", themeMode).apply()
        _settings.value = _settings.value.copy(themeMode = themeMode)
    }

    fun persistDynamicMaterialYou(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("dynamicMaterialYouEnabled", enabled).apply()
        _settings.value = _settings.value.copy(dynamicMaterialYouEnabled = enabled)
    }

    fun persistLiveLyricsInNotification(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("liveLyricsInNotificationEnabled", enabled).apply()
        _settings.value = _settings.value.copy(liveLyricsInNotificationEnabled = enabled)
    }

    fun persistProgressiveBlurEnabled(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("progressiveBlurEnabled", enabled).apply()
        _settings.value = _settings.value.copy(progressiveBlurEnabled = enabled)
    }

    fun persistDeviceDspAutoSwitch(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("autoSwitchDspByDevice", enabled).apply()
        _settings.value = _settings.value.copy(autoSwitchDspByDevice = enabled)
    }

    fun persistDiscordRichPresence(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("discordRichPresenceEnabled", enabled).apply()
        _settings.value = _settings.value.copy(discordRichPresenceEnabled = enabled)
    }

    fun persistAutoBackupConfig(enabled: Boolean, lastTimestamp: Long = _settings.value.lastAutoBackupTimestamp) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("scheduledAutoBackupEnabled", enabled)
            .putLong("lastAutoBackupTimestamp", lastTimestamp)
            .apply()
        _settings.value = _settings.value.copy(
            scheduledAutoBackupEnabled = enabled,
            lastAutoBackupTimestamp = lastTimestamp
        )
    }

    fun persistScrobbleSettings(
        lastFmEnabled: Boolean = _settings.value.lastFmEnabled,
        lastFmUsername: String = _settings.value.lastFmUsername,
        lastFmSessionKey: String = _settings.value.lastFmSessionKey,
        lastFmApiKey: String = _settings.value.lastFmApiKey,
        lastFmApiSecret: String = _settings.value.lastFmApiSecret,
        listenBrainzEnabled: Boolean = _settings.value.listenBrainzEnabled,
        listenBrainzToken: String = _settings.value.listenBrainzToken
    ) = synchronized(prefsWriteLock) {
        val editor = prefs.edit()
            .putBoolean("lastFmEnabled", lastFmEnabled)
            .putString("lastFmUsername", lastFmUsername)
            .putBoolean("listenBrainzEnabled", listenBrainzEnabled)
        putSecret(editor, "lastFmSessionKey", lastFmSessionKey)
        putSecret(editor, "lastFmApiKey", lastFmApiKey)
        putSecret(editor, "lastFmApiSecret", lastFmApiSecret)
        putSecret(editor, "listenBrainzToken", listenBrainzToken)
        editor.apply()
        _settings.value = _settings.value.copy(
            lastFmEnabled = lastFmEnabled,
            lastFmUsername = lastFmUsername,
            lastFmSessionKey = lastFmSessionKey,
            lastFmApiKey = lastFmApiKey,
            lastFmApiSecret = lastFmApiSecret,
            listenBrainzEnabled = listenBrainzEnabled,
            listenBrainzToken = listenBrainzToken
        )
    }

    /**
     * Encrypts credentials before they hit SharedPreferences. If the Keystore is unavailable
     * the secret is NOT stored (empty) rather than downgraded to plaintext; the feature then
     * simply has no credential until a later successful save.
     */
    private fun putSecret(editor: android.content.SharedPreferences.Editor, name: String, value: String) {
        editor.putString(name, secretCrypto.encrypt(value) ?: "")
    }

    fun saveBackgroundColor(color: Long) {
        try {
            synchronized(prefsWriteLock) {
                prefs.edit().putLong("customBackgroundColor", color).apply()
                android.util.Log.d("SettingsRepository", "Saved background color: ${color.toString(16)}")
                
                _settings.value = _settings.value.copy(
                    customBackgroundColor = color
                )
            }
        } catch (e: Throwable) {
            android.util.Log.e("SettingsRepository", "Failed to save background color: ${e.message}", e)
        }
    }

    fun persistThemeSettings(
        themePreset: String,
        customPrim: Long,
        customSec: Long,
        customBg: Long,
        perfMode: String,
        themeMode: String = _settings.value.themeMode
    ) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("themeMode", themeMode)
            .putString("themePreset", themePreset)
            .putLong("customPrimaryColor", customPrim)
            .putLong("customSecondaryColor", customSec)
            .putLong("customBackgroundColor", customBg)
            .putString("visualizerPerformanceMode", perfMode)
            .apply()

        _settings.value = _settings.value.copy(
            themeMode = themeMode,
            themePreset = themePreset,
            customPrimaryColor = customPrim,
            customSecondaryColor = customSec,
            customBackgroundColor = customBg,
            visualizerPerformanceMode = perfMode
        )
    }

    fun persistGaplessSettings(gapless: Boolean, crossfadeSec: Float) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("gaplessPlayback", gapless)
            .putFloat("crossfadeDurationSec", crossfadeSec)
            .apply()

        _settings.value = _settings.value.copy(
            gaplessPlayback = gapless,
            crossfadeDurationSec = crossfadeSec
        )
    }

    fun persistVolumeNormalization(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("volumeNormalizationEnabled", enabled)
            .apply()

        _settings.value = _settings.value.copy(
            volumeNormalizationEnabled = enabled
        )
    }

    fun persistDualDeckEngineSettings(
        engineMode: String = _settings.value.playbackEngineMode,
        autoMixEnabled: Boolean = _settings.value.dualDeckAutoMixEnabled,
        autoMixDurationSec: Float = _settings.value.dualDeckAutoMixDurationSec,
        aAudioLowLatency: Boolean = _settings.value.dualDeckAAudioLowLatency,
        replayGainMode: String = _settings.value.dualDeckReplayGainMode
    ) = synchronized(prefsWriteLock) {
        val clampedDuration = autoMixDurationSec.coerceIn(1.0f, 12.0f)
        val normalizedEngine = "OBSIDIAN_ENGINE"
        prefs.edit()
            .putString("playbackEngineMode", normalizedEngine)
            .putBoolean("dualDeckAutoMixEnabled", autoMixEnabled)
            .putFloat("dualDeckAutoMixDurationSec", clampedDuration)
            .putBoolean("dualDeckAAudioLowLatency", aAudioLowLatency)
            .putString("dualDeckReplayGainMode", replayGainMode)
            .apply()

        _settings.value = _settings.value.copy(
            playbackEngineMode = normalizedEngine,
            dualDeckAutoMixEnabled = autoMixEnabled,
            dualDeckAutoMixDurationSec = clampedDuration,
            dualDeckAAudioLowLatency = aAudioLowLatency,
            dualDeckReplayGainMode = replayGainMode
        )
    }

    fun persistDspState(state: DspState) {
        runCatching {
            val gainsArray = JSONArray()
            state.eqGains.forEach { gainsArray.put(it.toDouble()) }
            val obj = JSONObject().apply {
                put("enabled", state.isDspEnabled)
                put("activePresetId", state.activePresetId)
                put("bassBoostDb", state.bassBoostDb.toDouble())
                put("trebleBoostDb", state.trebleBoostDb.toDouble())
                put("soundstageWidth", state.soundstageWidth.toDouble())
                put("eqBandCount", state.eqBandCount)
                put("preampGainDb", state.preampGainDb.toDouble())
                put("eqGains", gainsArray)
                put("isBitPerfectDac", state.isBitPerfectDac)
                put("resamplingRate", state.resamplingRate)
                put("replayGainMode", state.replayGainMode)
                put("ditheringMode", state.ditheringMode)
                put("tubeWarmth", state.tubeWarmth)
                put("dynamicRangeCompression", state.dynamicRangeCompression)
            }
            prefs.edit().putString("dsp_settings_json_v1", obj.toString()).apply()
        }
    }

    fun hasPersistedDspState(): Boolean = prefs.contains("dsp_settings_json_v1")

    fun loadDspState(): DspState {
        val raw = prefs.getString("dsp_settings_json_v1", null) ?: return DspState()
        return runCatching {
            val obj = JSONObject(raw)
            val defaults = DspState()
            val count = obj.optInt("eqBandCount", defaults.eqBandCount)
                .takeIf { it in setOf(10, 15, 25, 31) } ?: defaults.eqBandCount
            val gainsRaw = obj.optJSONArray("eqGains")
            val gains = List(count) { idx ->
                val v = gainsRaw?.optDouble(idx, 0.0)?.toFloat() ?: 0f
                if (v.isFinite()) v.coerceIn(-15f, 15f) else 0f
            }
            DspState(
                isDspEnabled = obj.optBoolean("enabled", defaults.isDspEnabled),
                activePresetId = obj.optString("activePresetId", defaults.activePresetId),
                bassBoostDb = obj.optDouble("bassBoostDb", defaults.bassBoostDb.toDouble()).toFloat(),
                trebleBoostDb = obj.optDouble("trebleBoostDb", defaults.trebleBoostDb.toDouble()).toFloat(),
                soundstageWidth = obj.optDouble("soundstageWidth", defaults.soundstageWidth.toDouble()).toFloat().coerceIn(0.5f, 2f),
                eqGains = gains,
                isBitPerfectDac = obj.optBoolean("isBitPerfectDac", defaults.isBitPerfectDac),
                resamplingRate = obj.optString("resamplingRate", defaults.resamplingRate),
                replayGainMode = obj.optString("replayGainMode", defaults.replayGainMode),
                ditheringMode = obj.optString("ditheringMode", defaults.ditheringMode),
                tubeWarmth = obj.optBoolean("tubeWarmth", defaults.tubeWarmth),
                dynamicRangeCompression = obj.optBoolean("dynamicRangeCompression", defaults.dynamicRangeCompression),
                eqBandCount = count,
                preampGainDb = obj.optDouble("preampGainDb", defaults.preampGainDb.toDouble()).toFloat().coerceIn(-12f, 12f)
            )
        }.getOrDefault(DspState())
    }

    private fun encodePlayerControlPrefs(prefs: PlayerControlPrefs): String {
        fun arr(items: List<String>) = JSONArray().apply { items.forEach { put(it) } }
        return JSONObject().apply {
            put("showLyricTicker", prefs.showLyricTicker)
            put("showAudioSpecPill", prefs.showAudioSpecPill)
            put("showToolsStrip", prefs.showToolsStrip)
            put("showVolumeRow", prefs.showVolumeRow)
            put("showOutputFooter", prefs.showOutputFooter)
            put("showFavoriteButton", prefs.showFavoriteButton)
            put("capsuleOrder", arr(prefs.capsuleOrder))
            put("capsuleButtonSize", prefs.capsuleButtonSize)
            put("metadataOrder", arr(prefs.metadataOrder))
            put("glassMenuBlur", prefs.glassMenuBlur)
            put("artworkScale", prefs.artworkScale.toDouble())
            put("lyricsTextScale", prefs.lyricsTextScale.toDouble())
            put("transportScale", prefs.transportScale.toDouble())
            put("seekbarScale", prefs.seekbarScale.toDouble())
            put("controlScale", prefs.controlScale.toDouble())
            put("bottomChromeOrder", arr(prefs.bottomChromeOrder))
            put("metadataZone", prefs.metadataZone)
            put("tickerZone", prefs.tickerZone)
            put("seekbarOffsetX", prefs.seekbarOffsetX.toDouble())
            put("seekbarOffsetY", prefs.seekbarOffsetY.toDouble())
            put("transportOffsetX", prefs.transportOffsetX.toDouble())
            put("transportOffsetY", prefs.transportOffsetY.toDouble())
            put("capsuleOffsetX", prefs.capsuleOffsetX.toDouble())
            put("capsuleOffsetY", prefs.capsuleOffsetY.toDouble())
            put("volumeOffsetX", prefs.volumeOffsetX.toDouble())
            put("volumeOffsetY", prefs.volumeOffsetY.toDouble())
            put("footerOffsetX", prefs.footerOffsetX.toDouble())
            put("footerOffsetY", prefs.footerOffsetY.toDouble())
            put("metadataOffsetX", prefs.metadataOffsetX.toDouble())
            put("metadataOffsetY", prefs.metadataOffsetY.toDouble())
            put("tickerOffsetX", prefs.tickerOffsetX.toDouble())
            put("tickerOffsetY", prefs.tickerOffsetY.toDouble())
            put("editLayoutMode", prefs.editLayoutMode)
        }.toString()
    }

    private fun loadPlayerControlPrefs(): PlayerControlPrefs {
        val defaults = PlayerControlPrefs()
        val raw = prefs.getString("player_control_prefs_v1", null) ?: return defaults
        return runCatching {
            val obj = JSONObject(raw)
            fun readOrder(key: String, known: List<String>): List<String> {
                val arr = obj.optJSONArray(key) ?: return known
                val stored = buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }
                return stored.filter { it in known }.distinct() + known.filter { it !in stored }
            }
            PlayerControlPrefs(
                showLyricTicker = obj.optBoolean("showLyricTicker", defaults.showLyricTicker),
                showAudioSpecPill = obj.optBoolean("showAudioSpecPill", defaults.showAudioSpecPill),
                showToolsStrip = obj.optBoolean("showToolsStrip", defaults.showToolsStrip),
                showVolumeRow = obj.optBoolean("showVolumeRow", defaults.showVolumeRow),
                showOutputFooter = obj.optBoolean("showOutputFooter", defaults.showOutputFooter),
                showFavoriteButton = obj.optBoolean("showFavoriteButton", defaults.showFavoriteButton),
                capsuleOrder = readOrder("capsuleOrder", defaults.capsuleOrder),
                capsuleButtonSize = obj.optString("capsuleButtonSize", defaults.capsuleButtonSize)
                    .takeIf { it in setOf("compact", "standard", "large", "xlarge") } ?: defaults.capsuleButtonSize,
                metadataOrder = readOrder("metadataOrder", defaults.metadataOrder),
                glassMenuBlur = obj.optBoolean("glassMenuBlur", defaults.glassMenuBlur),
                artworkScale = obj.optDouble("artworkScale", defaults.artworkScale.toDouble()).toFloat().coerceIn(0.6f, 1.4f),
                lyricsTextScale = obj.optDouble("lyricsTextScale", defaults.lyricsTextScale.toDouble()).toFloat().coerceIn(0.7f, 1.6f),
                transportScale = obj.optDouble("transportScale", defaults.transportScale.toDouble()).toFloat().coerceIn(0.7f, 1.5f),
                seekbarScale = obj.optDouble("seekbarScale", defaults.seekbarScale.toDouble()).toFloat().coerceIn(0.6f, 1.8f),
                controlScale = obj.optDouble("controlScale", defaults.controlScale.toDouble()).toFloat().coerceIn(0.75f, 1.4f),
                bottomChromeOrder = readOrder("bottomChromeOrder", defaults.bottomChromeOrder),
                metadataZone = obj.optString("metadataZone", defaults.metadataZone)
                    .takeIf { it in setOf("below", "above") } ?: defaults.metadataZone,
                tickerZone = obj.optString("tickerZone", defaults.tickerZone)
                    .takeIf { it in setOf("below", "above") } ?: defaults.tickerZone,
                editLayoutMode = obj.optBoolean("editLayoutMode", defaults.editLayoutMode),
                seekbarOffsetX = obj.optDouble("seekbarOffsetX", defaults.seekbarOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                seekbarOffsetY = obj.optDouble("seekbarOffsetY", defaults.seekbarOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                transportOffsetX = obj.optDouble("transportOffsetX", defaults.transportOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                transportOffsetY = obj.optDouble("transportOffsetY", defaults.transportOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                capsuleOffsetX = obj.optDouble("capsuleOffsetX", defaults.capsuleOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                capsuleOffsetY = obj.optDouble("capsuleOffsetY", defaults.capsuleOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                volumeOffsetX = obj.optDouble("volumeOffsetX", defaults.volumeOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                volumeOffsetY = obj.optDouble("volumeOffsetY", defaults.volumeOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                footerOffsetX = obj.optDouble("footerOffsetX", defaults.footerOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                footerOffsetY = obj.optDouble("footerOffsetY", defaults.footerOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                metadataOffsetX = obj.optDouble("metadataOffsetX", defaults.metadataOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                metadataOffsetY = obj.optDouble("metadataOffsetY", defaults.metadataOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f),
                tickerOffsetX = obj.optDouble("tickerOffsetX", defaults.tickerOffsetX.toDouble()).toFloat().coerceIn(-140f, 140f),
                tickerOffsetY = obj.optDouble("tickerOffsetY", defaults.tickerOffsetY.toDouble()).toFloat().coerceIn(-100f, 100f)
            )
        }.getOrDefault(defaults)
    }

    fun persistLiquidGlassSettings(
        enabled: Boolean = _settings.value.liquidGlassEnabled,
        intensity: Float = _settings.value.liquidGlassIntensity
    ) = synchronized(prefsWriteLock) {
        val clampedIntensity = intensity.coerceIn(0.25f, 1.0f)
        prefs.edit()
            .putBoolean("liquidGlassEnabled", enabled)
            .putFloat("liquidGlassIntensity", clampedIntensity)
            .apply()

        _settings.value = _settings.value.copy(
            liquidGlassEnabled = enabled,
            liquidGlassIntensity = clampedIntensity
        )
    }

    fun persistYtRelaySettings(
        baseUrl: String = _settings.value.ytRelayBaseUrl,
        token: String = _settings.value.ytRelayToken
    ) = synchronized(prefsWriteLock) {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        prefs.edit()
            .putString("ytRelayBaseUrl", normalizedUrl)
            .putString("ytRelayToken", token.trim())
            .apply()

        _settings.value = _settings.value.copy(
            ytRelayBaseUrl = normalizedUrl,
            ytRelayToken = token.trim()
        )
    }

    fun persistOdesliApiKey(key: String) = synchronized(prefsWriteLock) {
        val trimmedKey = key.trim()
        prefs.edit().putString("odesliApiKey", trimmedKey).apply()
        _settings.value = _settings.value.copy(odesliApiKey = trimmedKey)
    }

    fun persistVisualizerSettings(presetId: Int, bgEnabled: Boolean, alpha: Float, presetName: String = "", presetPath: String = "") = synchronized(prefsWriteLock) {
        val current = _settings.value
        val nextMaster = if (bgEnabled) true else current.visualizerMasterEnabled
        val nextPerf = if (bgEnabled && current.visualizerPerformanceMode == "disabled") "smooth_60" else current.visualizerPerformanceMode
        val nextAlpha = if (bgEnabled && alpha <= 0.02f) 0.85f else alpha.coerceIn(0f, 1f)
        prefs.edit()
            .putInt("lastVisualizerPresetId", presetId)
            .putString("lastVisualizerPresetName", presetName)
            .putString("lastVisualizerPresetPath", presetPath)
            .putBoolean("backgroundVisualizerEnabled", bgEnabled)
            .putBoolean("visualizerMasterEnabled", nextMaster)
            .putString("visualizerPerformanceMode", nextPerf)
            .putFloat("visualizerAlpha", nextAlpha)
            .apply()

        _settings.value = current.copy(
            lastVisualizerPresetId = presetId,
            lastVisualizerPresetName = presetName,
            lastVisualizerPresetPath = presetPath,
            backgroundVisualizerEnabled = bgEnabled,
            visualizerMasterEnabled = nextMaster,
            visualizerPerformanceMode = nextPerf,
            visualizerAlpha = nextAlpha
        )
    }

    fun persistVisualizerMasterEnabled(enabled: Boolean) = synchronized(prefsWriteLock) {
        val current = _settings.value
        val nextPerf = if (enabled && current.visualizerPerformanceMode == "disabled") "smooth_60" else current.visualizerPerformanceMode
        val nextAlpha = if (enabled && current.visualizerAlpha <= 0.05f) 0.85f else current.visualizerAlpha
        prefs.edit()
            .putBoolean("visualizerMasterEnabled", enabled)
            .putBoolean("backgroundVisualizerEnabled", enabled)
            .putString("visualizerPerformanceMode", nextPerf)
            .putFloat("visualizerAlpha", nextAlpha)
            .apply()
        _settings.value = current.copy(
            visualizerMasterEnabled = enabled,
            backgroundVisualizerEnabled = enabled,
            visualizerPerformanceMode = nextPerf,
            visualizerAlpha = nextAlpha
        )
    }

    fun persistVisualizerAboveChrome(aboveChrome: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("visualizerAboveChrome", aboveChrome)
            .apply()
        _settings.value = _settings.value.copy(visualizerAboveChrome = aboveChrome)
    }

    fun persistVisualizerShowEverywhere(showEverywhere: Boolean) = synchronized(prefsWriteLock) {
        val current = _settings.value
        val nextMaster = if (showEverywhere) true else current.visualizerMasterEnabled
        val nextBg = if (showEverywhere) true else current.backgroundVisualizerEnabled
        val nextPerf = if (showEverywhere && current.visualizerPerformanceMode == "disabled") "smooth_60" else current.visualizerPerformanceMode
        val nextAlpha = if (showEverywhere && current.visualizerAlpha <= 0.05f) 0.85f else current.visualizerAlpha
        prefs.edit()
            .putBoolean("visualizerShowEverywhere", showEverywhere)
            .putBoolean("visualizerMasterEnabled", nextMaster)
            .putBoolean("backgroundVisualizerEnabled", nextBg)
            .putString("visualizerPerformanceMode", nextPerf)
            .putFloat("visualizerAlpha", nextAlpha)
            .apply()
        _settings.value = current.copy(
            visualizerShowEverywhere = showEverywhere,
            visualizerMasterEnabled = nextMaster,
            backgroundVisualizerEnabled = nextBg,
            visualizerPerformanceMode = nextPerf,
            visualizerAlpha = nextAlpha
        )
    }

    fun persistBackgroundVisualizerEnabled(enabled: Boolean) = synchronized(prefsWriteLock) {
        val current = _settings.value
        val nextMaster = if (enabled) true else current.visualizerMasterEnabled
        val nextPerf = if (enabled && current.visualizerPerformanceMode == "disabled") "smooth_60" else current.visualizerPerformanceMode
        val nextAlpha = if (enabled && current.visualizerAlpha <= 0.05f) 0.85f else current.visualizerAlpha
        prefs.edit()
            .putBoolean("backgroundVisualizerEnabled", enabled)
            .putBoolean("visualizerMasterEnabled", nextMaster)
            .putString("visualizerPerformanceMode", nextPerf)
            .putFloat("visualizerAlpha", nextAlpha)
            .apply()
        _settings.value = current.copy(
            backgroundVisualizerEnabled = enabled,
            visualizerMasterEnabled = nextMaster,
            visualizerPerformanceMode = nextPerf,
            visualizerAlpha = nextAlpha
        )
    }

    fun persistVisualizerBackgroundMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("visualizerBackgroundMode", mode)
            .apply()
        _settings.value = _settings.value.copy(visualizerBackgroundMode = mode)
    }

    fun persistVisualizerFpsLimit(fps: Int) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putInt("visualizerFpsLimit", fps)
            .apply()
        _settings.value = _settings.value.copy(visualizerFpsLimit = fps)
    }

    fun persistVisualizerStyleCategory(category: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("visualizerStyleCategory", category)
            .apply()
        _settings.value = _settings.value.copy(visualizerStyleCategory = category)
    }

    fun persistVisualizerCycleMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("visualizerCycleMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            visualizerCycleMode = mode
        )
    }

    fun persistVisualizerColorMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("visualizerColorMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            visualizerColorMode = mode
        )
    }

    fun persistAutoplayOnLaunch(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("autoplayOnLaunch", enabled)
            .apply()

        _settings.value = _settings.value.copy(
            autoplayOnLaunch = enabled
        )
    }

    fun persistInactivityTimeout(minutes: Int) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putInt("inactivityTimeoutMinutes", minutes)
            .apply()

        _settings.value = _settings.value.copy(
            inactivityTimeoutMinutes = minutes
        )
    }

    fun persistAutoplayMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("autoplayMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            autoplayMode = mode
        )
    }

    fun persistAdvancedShuffleMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("advancedShuffleMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            advancedShuffleMode = mode
        )
    }

    fun persistSmartShuffleMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("smartShuffleMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            smartShuffleMode = mode
        )
    }

    fun persistPlayerControlsFade(enabled: Boolean, opacity: Float = _settings.value.playerControlsFadeOpacity) = synchronized(prefsWriteLock) {
        val clamped = opacity.coerceIn(0.10f, 0.70f)
        prefs.edit()
            .putBoolean("playerControlsFadeEnabled", enabled)
            .putFloat("playerControlsFadeOpacity", clamped)
            .apply()

        _settings.value = _settings.value.copy(
            playerControlsFadeEnabled = enabled,
            playerControlsFadeOpacity = clamped
        )
    }

    fun persistQueueReturnMode(mode: String) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putString("queueReturnMode", mode)
            .apply()

        _settings.value = _settings.value.copy(
            queueReturnMode = mode
        )
    }

    fun persistHeadsetActions(autoresume: Boolean, fadeOut: Boolean, fadeOutDurSec: Float = 1.5f) = synchronized(prefsWriteLock) {
        prefs.edit()
            .putBoolean("headsetAutoresume", autoresume)
            .putBoolean("headsetFadeOutOnDisconnect", fadeOut)
            .putFloat("headsetFadeOutDurationSec", fadeOutDurSec)
            .apply()

        _settings.value = _settings.value.copy(
            headsetAutoresume = autoresume,
            headsetFadeOutOnDisconnect = fadeOut,
            headsetFadeOutDurationSec = fadeOutDurSec
        )
    }

    fun persistDynamicCanvasSettings(
        enabled: Boolean,
        preset: String,
        alpha: Float = _settings.value.dynamicCanvasAlpha
    ) = synchronized(prefsWriteLock) {
        val clampedAlpha = alpha.coerceIn(0.15f, 1.0f)
        prefs.edit()
            .putBoolean("dynamicCanvasEnabled", enabled)
            .putString("dynamicCanvasPreset", preset)
            .putFloat("dynamicCanvasAlpha", clampedAlpha)
            .apply()

        _settings.value = _settings.value.copy(
            dynamicCanvasEnabled = enabled,
            dynamicCanvasPreset = preset,
            dynamicCanvasAlpha = clampedAlpha
        )
    }

    fun persistShowLayoutBounds(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("showLayoutBounds", enabled).apply()
        _settings.value = _settings.value.copy(showLayoutBounds = enabled)
    }

    fun setOfflineMode(enabled: Boolean) = synchronized(prefsWriteLock) {
        prefs.edit().putBoolean("offlineMode", enabled).apply()
        _settings.value = _settings.value.copy(offlineMode = enabled)
    }

    fun addLinkedMusicFolder(uri: String, name: String) = synchronized(prefsWriteLock) {
        val current = _settings.value.linkedMusicFolders.toMutableList()
        if (current.none { it.first == uri }) {
            current.add(Pair(uri, name))
            saveLinkedFolders(current)
            _settings.value = _settings.value.copy(linkedMusicFolders = current)
        }
    }

    fun setLinkedMusicFolders(folders: List<Pair<String, String>>) = synchronized(prefsWriteLock) {
        saveLinkedFolders(folders)
        _settings.value = _settings.value.copy(linkedMusicFolders = folders)
    }

    fun removeLinkedMusicFolder(uri: String, externalScope: CoroutineScope = scope) {
        synchronized(prefsWriteLock) {
            val normalizedTarget = LibraryScannerRepository.normalizeFolderIdentifier(uri)
            val current = _settings.value.linkedMusicFolders.toMutableList()
            current.removeAll { LibraryScannerRepository.normalizeFolderIdentifier(it.first) == normalizedTarget }
            saveLinkedFolders(current)
            _settings.value = _settings.value.copy(linkedMusicFolders = current)
        }

        externalScope.safeLaunch("RemoveLinkedMusicFolderTracks", Dispatchers.IO) {
            deleteTracksInFolderBoundary(uri)
        }
    }

    suspend fun removeLinkedMusicFolderAndAwait(uri: String) {
        synchronized(prefsWriteLock) {
            val normalizedTarget = LibraryScannerRepository.normalizeFolderIdentifier(uri)
            val current = _settings.value.linkedMusicFolders.toMutableList()
            current.removeAll { LibraryScannerRepository.normalizeFolderIdentifier(it.first) == normalizedTarget }
            saveLinkedFolders(current)
            _settings.value = _settings.value.copy(linkedMusicFolders = current)
        }
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            deleteTracksInFolderBoundary(uri)
        }
    }

    private suspend fun deleteTracksInFolderBoundary(uri: String) {
        try {
            val idsToDelete = ArrayList<Long>()
            val orphanTracks = ArrayList<DownloadedTrack>()
            trackDao.forEachTrackPage(500) { page ->
                for (t in page) {
                    if (LibraryScannerRepository.isTrackInFolderBoundary(t.localFilePath, uri)) {
                        if (t.id > 0L) idsToDelete.add(t.id) else orphanTracks.add(t)
                    }
                }
            }
            if (idsToDelete.isNotEmpty()) {
                trackDao.deleteTracksByIdsChunked(idsToDelete)
            }
            if (orphanTracks.isNotEmpty()) {
                trackDao.deleteTracks(orphanTracks)
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianCrashLogger.logException(e, "SettingsRepository.deleteTracksInFolderBoundary")
        }
    }

    private fun saveLinkedFolders(folders: List<Pair<String, String>>) {
        val set = folders.map { "${it.first}|${it.second}" }.toSet()
        prefs.edit().putStringSet("linkedMusicFolders", set).apply()
    }

    fun setHiddenLibraryFolders(folders: Set<String>) = synchronized(prefsWriteLock) {
        val normalized = folders
            .mapNotNull { LibraryScannerRepository.normalizeFolderIdentifier(it).takeIf { id -> id.isNotBlank() } }
            .toSet()
        prefs.edit().putStringSet("hiddenLibraryFolders", normalized).apply()
        _settings.value = _settings.value.copy(hiddenLibraryFolders = normalized)
    }

    fun setFolderVisibility(folderUriOrPath: String, visible: Boolean): Boolean = synchronized(prefsWriteLock) {
        val normalized = LibraryScannerRepository.normalizeFolderIdentifier(folderUriOrPath)
        if (normalized.isBlank()) return true
        val current = _settings.value.hiddenLibraryFolders.toMutableSet()
        if (visible) {
            current.removeAll { it.equals(normalized, ignoreCase = true) }
        } else {
            current.add(normalized)
        }
        val immutable = current.toSet()
        prefs.edit().putStringSet("hiddenLibraryFolders", immutable).apply()
        _settings.value = _settings.value.copy(hiddenLibraryFolders = immutable)
        visible
    }

    fun toggleFolderVisibility(folderUriOrPath: String): Boolean = synchronized(prefsWriteLock) {
        val normalized = LibraryScannerRepository.normalizeFolderIdentifier(folderUriOrPath)
        if (normalized.isBlank()) return true
        val current = _settings.value.hiddenLibraryFolders
        val currentlyHidden = current.any { it.equals(normalized, ignoreCase = true) }
        return setFolderVisibility(normalized, visible = currentlyHidden)
    }

    fun showAllHiddenFolders() = synchronized(prefsWriteLock) {
        prefs.edit().putStringSet("hiddenLibraryFolders", emptySet()).apply()
        _settings.value = _settings.value.copy(hiddenLibraryFolders = emptySet())
    }

    @Volatile
    private var lastPersistedTrackId: Long = Long.MIN_VALUE
    @Volatile
    private var lastPersistedTrackPath: String = ""
    @Volatile
    private var lastPersistedPositionSec: Float = -1f

    fun saveLastPlaybackState(track: DownloadedTrack?, positionSec: Float) {
        val requestEpoch = playbackResetEpoch.get()
        scope.safeLaunch("SettingsRepositorySaveLastPlayback", Dispatchers.IO) {
            try {
                synchronized(snapshotWriteLock) {
                    if (requestEpoch != playbackResetEpoch.get()) return@safeLaunch
                    if (track != null) {
                        val trackChanged = track.id != lastPersistedTrackId || track.localFilePath != lastPersistedTrackPath
                        if (!trackChanged && kotlin.math.abs(positionSec - lastPersistedPositionSec) < 2.0f) {
                            return@safeLaunch
                        }
                        lastPersistedPositionSec = positionSec
                        if (trackChanged) {
                            lastPersistedTrackId = track.id
                            lastPersistedTrackPath = track.localFilePath
                            val json = JSONObject().apply {
                                put("id", track.id)
                                put("title", track.title)
                                put("artist", track.artist)
                                put("album", track.album)
                                put("durationSeconds", track.durationSeconds)
                                put("format", track.format)
                                put("bitDepth", track.bitDepth)
                                put("sampleRate", track.sampleRate)
                                put("bitrateKbps", track.bitrateKbps)
                                put("localFilePath", track.localFilePath)
                                put("albumArtUrl", track.albumArtUrl)
                                put("fileSizeMb", track.fileSizeMb.toDouble())
                                put("lyrics", track.lyrics)
                                put("isrc", track.isrc)
                                put("releaseDate", track.releaseDate)
                                put("genre", track.genre)
                                put("providerSource", track.providerSource)
                                put("isFavorite", track.isFavorite)
                                put("dateAddedTimestamp", track.dateAddedTimestamp)
                            }.toString()

                            prefs.edit()
                                .putLong("lastPlayedTrackId", track.id)
                                .putFloat("lastPlayedPositionSec", positionSec)
                                .putString("lastPlayedTrackJson", json)
                                .apply()
                        } else {
                            prefs.edit()
                                .putFloat("lastPlayedPositionSec", positionSec)
                                .apply()
                        }
                    } else {
                        if (kotlin.math.abs(positionSec - lastPersistedPositionSec) < 2.0f) return@safeLaunch
                        lastPersistedPositionSec = positionSec
                        prefs.edit()
                            .putFloat("lastPlayedPositionSec", positionSec)
                            .apply()
                    }
                }
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SettingsRepository.saveLastPlaybackState")
            }
        }
    }

    fun saveActiveQueue(trackIds: List<Long>) {
        val requestEpoch = playbackResetEpoch.get()
        scope.safeLaunch("SettingsRepositorySaveQueue", Dispatchers.IO) {
            try {
                synchronized(snapshotWriteLock) {
                    if (requestEpoch != playbackResetEpoch.get()) return@safeLaunch
                    val jsonArray = JSONArray()
                    trackIds.forEach { jsonArray.put(it) }
                    prefs.edit().putString("activeQueueIds", jsonArray.toString()).apply()
                }
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "SettingsRepository.saveActiveQueue")
            }
        }
    }

    fun saveShuffledQueue(trackIds: List<Long>, shuffledIndex: Int) {
        val requestEpoch = playbackResetEpoch.get()
        scope.safeLaunch("SettingsRepositorySaveShuffledQueue", Dispatchers.IO) {
            try {
                synchronized(snapshotWriteLock) {
                    if (requestEpoch != playbackResetEpoch.get()) return@safeLaunch
                    val jsonArray = JSONArray()
                    trackIds.forEach { jsonArray.put(it) }
                    prefs.edit()
                        .putString("shuffledTrackIds", jsonArray.toString())
                        .putInt("shuffledIndex", shuffledIndex)
                        .apply()
                }
            } catch (e: Throwable) {
                ObsidianCrashLogger.logException(e, "SettingsRepository.saveShuffledQueue")
            }
        }
    }

    suspend fun restoreShuffledQueue(): Pair<List<Long>, Int> = withContext(Dispatchers.IO) {
        val jsonString = prefs.getString("shuffledTrackIds", "[]") ?: "[]"
        val shuffledIndex = prefs.getInt("shuffledIndex", 0)
        val list = mutableListOf<Long>()
        try {
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                list.add(jsonArray.getLong(i))
            }
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.restoreShuffledQueue")
        }
        Pair(list, shuffledIndex)
    }

    fun saveFullPlaybackState(
        track: DownloadedTrack?,
        positionSec: Float,
        isPlaying: Boolean,
        isShuffle: Boolean,
        repeatMode: Int,
        speed: Float,
        autoplayMode: String,
        queueTrackIds: List<Long>,
        shuffledTrackIds: List<Long> = emptyList(),
        shuffledIndex: Int = 0
    ) {
        val requestEpoch = playbackResetEpoch.get()
        scope.safeLaunch("SettingsRepositorySaveFullState", Dispatchers.IO) {
            try {
                val json = if (track != null) {
                    JSONObject().apply {
                        put("id", track.id)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("album", track.album)
                        put("durationSeconds", track.durationSeconds)
                        put("format", track.format)
                        put("bitDepth", track.bitDepth)
                        put("sampleRate", track.sampleRate)
                        put("bitrateKbps", track.bitrateKbps)
                        put("localFilePath", track.localFilePath)
                        put("albumArtUrl", track.albumArtUrl)
                        put("fileSizeMb", track.fileSizeMb.toDouble())
                        put("lyrics", track.lyrics)
                        put("isrc", track.isrc)
                        put("releaseDate", track.releaseDate)
                        put("genre", track.genre)
                        put("providerSource", track.providerSource)
                        put("isFavorite", track.isFavorite)
                        put("dateAddedTimestamp", track.dateAddedTimestamp)
                    }.toString()
                } else ""

                val queueJsonArray = JSONArray()
                queueTrackIds.forEach { queueJsonArray.put(it) }

                val shuffledJsonArray = JSONArray()
                shuffledTrackIds.forEach { shuffledJsonArray.put(it) }

                synchronized(snapshotWriteLock) {
                    if (requestEpoch != playbackResetEpoch.get()) return@safeLaunch
                    val editor = prefs.edit()
                        .putLong("lastPlayedTrackId", track?.id ?: 0L)
                        .putFloat("lastPlayedPositionSec", positionSec)
                        .putString("lastPlayedTrackJson", json)
                        .putBoolean("isPlaying", isPlaying)
                        .putBoolean("isShuffle", isShuffle)
                        .putInt("repeatMode", repeatMode)
                        .putFloat("playbackSpeed", speed)
                        .putString("autoplayMode", autoplayMode)
                        .putString("activeQueueIds", queueJsonArray.toString())
                        .putString("shuffledTrackIds", shuffledJsonArray.toString())
                        .putInt("shuffledIndex", shuffledIndex)

                    editor.apply()
                }
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SettingsRepository.saveFullPlaybackState")
            }
        }
    }

    suspend fun restoreFullPlaybackState(): FullPlaybackState = withContext(Dispatchers.IO) {
        val savedId = prefs.getLong("lastPlayedTrackId", 0L)
        val savedPos = prefs.getFloat("lastPlayedPositionSec", 0f)
        val isPlaying = prefs.getBoolean("isPlaying", false)
        val isShuffle = prefs.getBoolean("isShuffle", false)
        val repeatMode = prefs.getInt("repeatMode", androidx.media3.common.Player.REPEAT_MODE_OFF)
        val speed = prefs.getFloat("playbackSpeed", 1.0f)
        val autoplayMode = prefs.getString("autoplayMode", "AUTOPLAY_LIBRARY") ?: "AUTOPLAY_LIBRARY"

        val jsonString = prefs.getString("activeQueueIds", "[]") ?: "[]"
        val queueTrackIds = mutableListOf<Long>()
        try {
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                queueTrackIds.add(jsonArray.getLong(i))
            }
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.restoreFullPlaybackState - queue")
        }

        val shuffledJsonString = prefs.getString("shuffledTrackIds", "[]") ?: "[]"
        val shuffledIndex = prefs.getInt("shuffledIndex", 0)
        val shuffledTrackIds = mutableListOf<Long>()
        try {
            val jsonArray = JSONArray(shuffledJsonString)
            for (i in 0 until jsonArray.length()) {
                shuffledTrackIds.add(jsonArray.getLong(i))
            }
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.restoreFullPlaybackState - shuffled")
        }

        var track: DownloadedTrack? = null
        if (savedId > 0L) {
            track = trackDao.getTrackById(savedId)
        }
        if (track == null) {
            val savedJson = prefs.getString("lastPlayedTrackJson", "") ?: ""
            if (savedJson.isNotBlank()) {
                try {
                    val obj = JSONObject(savedJson)
                    track = DownloadedTrack(
                        id = obj.optLong("id", 1L),
                        title = obj.optString("title", "Studio Master"),
                        artist = obj.optString("artist", "Lossless Artist"),
                        album = obj.optString("album", "Hi-Res Album"),
                        durationSeconds = obj.optInt("durationSeconds", 210),
                        format = obj.optString("format", "FLAC"),
                        bitDepth = obj.optString("bitDepth", "16-bit"),
                        sampleRate = obj.optString("sampleRate", "44.1 kHz"),
                        bitrateKbps = obj.optInt("bitrateKbps", 320),
                        albumArtUrl = obj.optString("albumArtUrl", ""),
                        localFilePath = obj.optString("localFilePath", ""),
                        fileSizeMb = obj.optDouble("fileSizeMb", 25.0).toFloat(),
                        lyrics = obj.optString("lyrics", ""),
                        isrc = obj.optString("isrc", ""),
                        releaseDate = obj.optString("releaseDate", "2024"),
                        genre = obj.optString("genre", "Studio Master"),
                        providerSource = obj.optString("providerSource", "Auvelis Lossless Engine"),
                        isFavorite = obj.optBoolean("isFavorite", false),
                        dateAddedTimestamp = obj.optLong("dateAddedTimestamp", System.currentTimeMillis())
                    )
                } catch (e: Exception) {
                    ObsidianCrashLogger.logException(e, "SettingsRepository.restoreFullPlaybackState - parseTrack")
                }
            }
        }

        FullPlaybackState(
            track = track,
            positionSec = savedPos,
            isPlaying = isPlaying,
            isShuffle = isShuffle,
            repeatMode = repeatMode,
            speed = speed,
            autoplayMode = autoplayMode,
            queueTrackIds = queueTrackIds,
            shuffledTrackIds = shuffledTrackIds,
            shuffledIndex = shuffledIndex
        )
    }

    suspend fun restoreActiveQueue(): List<Long> = withContext(Dispatchers.IO) {
        val jsonString = prefs.getString("activeQueueIds", "[]") ?: "[]"
        val list = mutableListOf<Long>()
        try {
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                list.add(jsonArray.getLong(i))
            }
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.restoreActiveQueue")
        }
        list
    }

    suspend fun restoreLastPlayedTrack(): Pair<DownloadedTrack?, Float> = withContext(Dispatchers.IO) {
        val savedId = prefs.getLong("lastPlayedTrackId", 0L)
        val savedPos = prefs.getFloat("lastPlayedPositionSec", 0f)
        if (savedId > 0L) {
            val fromDb = trackDao.getTrackById(savedId)
            if (fromDb != null) {
                return@withContext Pair(fromDb, savedPos)
            }
        }
        val savedJson = prefs.getString("lastPlayedTrackJson", "") ?: ""
        if (savedJson.isNotBlank()) {
            try {
                val obj = JSONObject(savedJson)
                val track = DownloadedTrack(
                    id = obj.optLong("id", 1L),
                    title = obj.optString("title", "Studio Master"),
                    artist = obj.optString("artist", "Lossless Artist"),
                    album = obj.optString("album", "Hi-Res Album"),
                    durationSeconds = obj.optInt("durationSeconds", 210),
                    format = obj.optString("format", "FLAC"),
                    bitDepth = obj.optString("bitDepth", "16-bit"),
                    sampleRate = obj.optString("sampleRate", "44.1 kHz"),
                    bitrateKbps = obj.optInt("bitrateKbps", 320),
                    albumArtUrl = obj.optString("albumArtUrl", ""),
                    localFilePath = obj.optString("localFilePath", ""),
                    fileSizeMb = obj.optDouble("fileSizeMb", 25.0).toFloat(),
                    lyrics = obj.optString("lyrics", ""),
                    isrc = obj.optString("isrc", ""),
                    releaseDate = obj.optString("releaseDate", "2024"),
                    genre = obj.optString("genre", "Studio Master"),
                    providerSource = obj.optString("providerSource", "Auvelis Lossless Engine"),
                    isFavorite = obj.optBoolean("isFavorite", false),
                    dateAddedTimestamp = obj.optLong("dateAddedTimestamp", System.currentTimeMillis())
                )
                return@withContext Pair(track, savedPos)
            } catch (e: Exception) {
                ObsidianCrashLogger.logException(e, "SettingsRepository.restoreLastPlayedTrack")
            }
        }
        return@withContext Pair(null, 0f)
    }

    fun saveVisualizerFadeOpacity(opacity: Float) {
        try {
            prefs.edit()
                .putFloat("visualizer_fade_opacity", opacity.coerceIn(0f, 1f))
                .apply()
            Log.d("SettingsRepository", "Saved visualizer fade opacity: $opacity")
        } catch (e: Throwable) {
            Log.e("SettingsRepository", "Failed to save visualizer fade opacity: ${e.message}")
        }
    }

    fun saveVisualizerFadeMode(mode: com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode) {
        try {
            prefs.edit()
                .putString("visualizer_fade_mode", mode.name)
                .apply()
            Log.d("SettingsRepository", "Saved visualizer fade mode: $mode")
        } catch (e: Throwable) {
            Log.e("SettingsRepository", "Failed to save visualizer fade mode: ${e.message}")
        }
    }

    fun getVisualizerFadeOpacity(): Float {
        return prefs.getFloat("visualizer_fade_opacity", 1f)
    }

    fun getVisualizerFadeMode(): com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode {
        return try {
            val modeName = prefs.getString("visualizer_fade_mode", "DISABLED") ?: "DISABLED"
            com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.valueOf(modeName)
        } catch (e: Exception) {
            com.anuj.obsidian.ui.visualizer.VisualizerFadeController.FadeMode.DISABLED
        }
    }

    private data class PendingSnapshotWrite(
        val snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot,
        val urgent: Boolean,
        val epoch: Long
    )

    private val snapshotWriteLock = Any()
    private val playbackResetEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val pendingSnapshotWrite = java.util.concurrent.atomic.AtomicReference<PendingSnapshotWrite?>(null)
    private val snapshotWorkerActive = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var snapshotDrainJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var lastSnapshotEncodedHash: Int = 0
    @Volatile
    private var lastSnapshotWriteAtMs: Long = 0L

    /**
     * Test-only hook to deterministically simulate I/O or rename failures during atomic writes.
     * Production leaves this null.
     */
    @androidx.annotation.VisibleForTesting
    internal var snapshotWriteHookForTesting: ((tmpFile: java.io.File, targetFile: java.io.File, payloadBytes: ByteArray) -> Boolean)? = null

    /**
     * Enqueues playback session snapshot persistence off the main thread using latest-wins
     * conflation and single-flight execution on the process-scoped [scope].
     *
     * - Rapid updates coalesce into a single pending slot (never spawns an unbounded coroutine backlog).
     * - Preserves the final snapshot even after a service's local scope is cancelled.
     * - Set [urgent] = true for lifecycle boundaries (`onTaskRemoved`, `onDestroy`) to bypass
     *   the 350ms deduplication window.
     */
    fun savePlaybackSessionSnapshot(
        snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot,
        urgent: Boolean = false
    ) {
        val requestEpoch = playbackResetEpoch.get()
        while (true) {
            val prev = pendingSnapshotWrite.get()
            val merged = PendingSnapshotWrite(
                snapshot = snapshot,
                urgent = urgent || (prev?.urgent == true),
                epoch = requestEpoch
            )
            if (pendingSnapshotWrite.compareAndSet(prev, merged)) {
                break
            }
        }
        schedulePendingSnapshotDrain()
    }

    private fun schedulePendingSnapshotDrain() {
        if (!snapshotWorkerActive.compareAndSet(false, true)) return
        snapshotDrainJob = scope.safeLaunch("SavePlaybackSessionSnapshot", Dispatchers.IO) {
            try {
                while (true) {
                    val next = pendingSnapshotWrite.getAndSet(null) ?: break
                    savePlaybackSessionSnapshotInternal(
                        snapshot = next.snapshot,
                        bypassThrottle = next.urgent,
                        expectedEpoch = next.epoch
                    )
                }
            } finally {
                snapshotWorkerActive.set(false)
                if (pendingSnapshotWrite.get() != null) {
                    schedulePendingSnapshotDrain()
                }
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun awaitPendingSnapshotWrites() {
        while (true) {
            val job = snapshotDrainJob
            if (job != null && job.isActive) {
                job.join()
            }
            if (pendingSnapshotWrite.get() == null && !snapshotWorkerActive.get()) {
                break
            }
            kotlinx.coroutines.yield()
        }
    }

    fun savePlaybackSessionSnapshotSync(snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot) {
        savePlaybackSessionSnapshotInternal(snapshot, bypassThrottle = true)
    }

    // Hash with savedAtTimestamp normalized to 0: every snapshot build stamps a fresh
    // timestamp inside the payload, which previously made the burst-dedup check miss
    // even when the rest of the payload was byte-identical.
    private fun snapshotPayloadHash(encoded: String): Int {
        val marker = "\"savedAtTimestamp\":"
        val idx = encoded.indexOf(marker)
        if (idx < 0) return encoded.hashCode()
        val digitsStart = idx + marker.length
        var digitsEnd = digitsStart
        while (digitsEnd < encoded.length && encoded[digitsEnd].isDigit()) digitsEnd++
        if (digitsEnd == digitsStart) return encoded.hashCode()
        return (encoded.substring(0, digitsStart) + "0" + encoded.substring(digitsEnd)).hashCode()
    }

    private fun savePlaybackSessionSnapshotInternal(
        snapshot: com.anuj.obsidian.data.model.PlaybackSessionSnapshot,
        bypassThrottle: Boolean,
        expectedEpoch: Long = playbackResetEpoch.get()
    ): Boolean {
        synchronized(snapshotWriteLock) {
            if (expectedEpoch != playbackResetEpoch.get()) return false
            var tmpFile: java.io.File? = null
            try {
                val encoded = snapshot.toJsonString()
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val payloadHash = snapshotPayloadHash(encoded)
                if (!bypassThrottle && payloadHash == lastSnapshotEncodedHash && (nowMs - lastSnapshotWriteAtMs) < 350L) {
                    return true
                }

                val dir = context.filesDir
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val targetFile = java.io.File(dir, SNAPSHOT_FILE_NAME)
                val backupFile = java.io.File(dir, SNAPSHOT_BACKUP_FILE_NAME)
                val stagingFile = java.io.File(dir, SNAPSHOT_TMP_FILE_NAME)
                tmpFile = stagingFile

                val payloadBytes = encoded.toByteArray(Charsets.UTF_8)
                val hook = snapshotWriteHookForTesting
                val committed = if (hook != null) {
                    hook(stagingFile, targetFile, payloadBytes)
                } else {
                    commitFileAtomically(
                        payloadBytes = payloadBytes,
                        tmpFile = stagingFile,
                        targetFile = targetFile,
                        backupFile = backupFile
                    )
                }
                if (!committed) {
                    runCatching { if (stagingFile.exists()) stagingFile.delete() }
                    return false
                }

                // Refresh the backup mirror only on urgent (bypass-throttle) saves: mirroring
                // every debounced save doubled the fsync/write cost per track/queue change.
                // The primary file is authoritative; a lagging mirror only serves as
                // corruption fallback for the previous committed state.
                if (bypassThrottle) {
                    updateBackupMirrorQuietly(payloadBytes, dir, backupFile)
                }

                lastSnapshotEncodedHash = payloadHash
                lastSnapshotWriteAtMs = nowMs

                val track = snapshot.currentTrack
                val trackJson = if (track != null) {
                    com.anuj.obsidian.data.model.PlaybackSessionSnapshot.trackToJson(track).toString()
                } else ""
                prefs.edit()
                    .putLong("lastPlayedTrackId", track?.id ?: 0L)
                    .putFloat("lastPlayedPositionSec", snapshot.positionSec)
                    .putString("lastPlayedTrackJson", trackJson)
                    .putBoolean("isShuffle", snapshot.isShuffle)
                    .putInt("repeatMode", snapshot.repeatMode)
                    .putFloat("playbackSpeed", snapshot.speed)
                    .apply()
                return true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { tmpFile?.let { if (it.exists()) it.delete() } }
                ObsidianCrashLogger.logException(e, "SettingsRepository.savePlaybackSessionSnapshotInternal")
                return false
            }
        }
    }

    /**
     * Atomically writes [payloadBytes] to [tmpFile], fsyncs the descriptor, and replaces [targetFile]
     * without ever deleting [targetFile] prior to commit.
     */
    private fun commitFileAtomically(
        payloadBytes: ByteArray,
        tmpFile: java.io.File,
        targetFile: java.io.File,
        backupFile: java.io.File
    ): Boolean {
        java.io.FileOutputStream(tmpFile, false).use { fos ->
            fos.write(payloadBytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        // POSIX rename(2) atomically replaces targetFile without deleting it first.
        if (tmpFile.renameTo(targetFile)) {
            return true
        }
        // Fallback for non-POSIX filesystems where rename over existing fails:
        // preserve existing valid snapshot in backupFile first, never lose prior data.
        if (targetFile.exists() && targetFile.length() > 0L) {
            val existingBytes = targetFile.readBytes()
            val backupTmp = java.io.File(targetFile.parentFile, "$SNAPSHOT_BACKUP_FILE_NAME.tmp")
            java.io.FileOutputStream(backupTmp, false).use { fos ->
                fos.write(existingBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!backupTmp.renameTo(backupFile)) {
                runCatching { backupTmp.delete() }
                return false
            }
            // Only replace once backupFile is durably synced on disk.
            if (!targetFile.delete() || !tmpFile.renameTo(targetFile)) {
                // Restore backup immediately so primary remains valid.
                if (!targetFile.exists() && backupFile.exists()) {
                    backupFile.renameTo(targetFile)
                }
                return false
            }
            return true
        }
        return false
    }

    private fun updateBackupMirrorQuietly(
        payloadBytes: ByteArray,
        dir: java.io.File,
        backupFile: java.io.File
    ) {
        val bakTmp = java.io.File(dir, "$SNAPSHOT_BACKUP_FILE_NAME.tmp")
        try {
            java.io.FileOutputStream(bakTmp, false).use { fos ->
                fos.write(payloadBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!bakTmp.renameTo(backupFile)) {
                runCatching { bakTmp.delete() }
            }
        } catch (e: Exception) {
            android.util.Log.w("SettingsRepository", "Playback snapshot backup mirror update failed: ${e.message}")
            runCatching { if (bakTmp.exists()) bakTmp.delete() }
        }
    }

    private fun readValidSnapshotFile(file: java.io.File): com.anuj.obsidian.data.model.PlaybackSessionSnapshot? {
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val parsed = com.anuj.obsidian.data.model.PlaybackSessionSnapshot.fromJsonString(
                file.readText(Charsets.UTF_8)
            )
            if (parsed != null && (parsed.currentTrack != null || parsed.contextTracks.isNotEmpty())) {
                parsed
            } else {
                null
            }
        } catch (e: Exception) {
            android.util.Log.w("SettingsRepository", "Playback snapshot read failed for ${file.name}: ${e.message}")
            null
        }
    }

    suspend fun restorePlaybackSessionSnapshot(): com.anuj.obsidian.data.model.PlaybackSessionSnapshot? = withContext(Dispatchers.IO) {
        try {
            val primaryFile = java.io.File(context.filesDir, SNAPSHOT_FILE_NAME)
            readValidSnapshotFile(primaryFile)?.let { return@withContext it }

            // Primary missing or corrupted: recover from last known valid backup mirror
            val backupFile = java.io.File(context.filesDir, SNAPSHOT_BACKUP_FILE_NAME)
            readValidSnapshotFile(backupFile)?.let { return@withContext it }

            val (fallbackTrack, fallbackPos) = restoreLastPlayedTrack()
            if (fallbackTrack != null) {
                return@withContext com.anuj.obsidian.data.model.PlaybackSessionSnapshot(
                    currentTrack = fallbackTrack,
                    positionSec = fallbackPos,
                    contextTracks = listOf(fallbackTrack),
                    contextPosition = 0,
                    isShuffle = prefs.getBoolean("isShuffle", false),
                    repeatMode = prefs.getInt("repeatMode", 0),
                    speed = prefs.getFloat("playbackSpeed", 1.0f)
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "SettingsRepository.restorePlaybackSessionSnapshot")
        }
        null
    }

    companion object {
        internal const val KEY_PREFS_SCHEMA_VERSION = "obsidian_prefs_schema_version"
        internal const val CURRENT_PREFS_SCHEMA_VERSION = 1
        internal const val SNAPSHOT_FILE_NAME = "playback_context_snapshot.json"
        internal const val SNAPSHOT_BACKUP_FILE_NAME = "playback_context_snapshot.json.bak"
        internal const val SNAPSHOT_TMP_FILE_NAME = "playback_context_snapshot.json.tmp"
    }

    private val snapshotPrimaryFile by lazy {
        java.io.File(context.filesDir, SNAPSHOT_FILE_NAME)
    }

    private val snapshotBackupFile by lazy {
        java.io.File(context.filesDir, SNAPSHOT_BACKUP_FILE_NAME)
    }

    private val snapshotTmpFile by lazy {
        java.io.File(context.filesDir, SNAPSHOT_TMP_FILE_NAME)
    }

    fun addLinkedCustomPresetFolder(folderUri: String, folderName: String) = synchronized(prefsWriteLock) {
        val currentSet = prefs.getStringSet("linkedCustomPresetFolders", emptySet())?.toMutableSet() ?: mutableSetOf()
        val entry = "$folderUri|$folderName"
        currentSet.removeAll { it.startsWith("$folderUri|") }
        currentSet.add(entry)
        prefs.edit().putStringSet("linkedCustomPresetFolders", currentSet).apply()

        val parsed = currentSet.mapNotNull {
            val parts = it.split("|", limit = 2)
            if (parts.size == 2) Pair(parts[0], parts[1]) else null
        }
        _settings.value = _settings.value.copy(linkedCustomPresetFolders = parsed)
    }

    /**
     * Full playback session reset for "remove queue completely".
     * - Advances the reset epoch under the snapshot lock so stale in-flight/pending
     *   snapshot, last-played, queue, shuffle, and serialized-state writes are discarded.
     * - Deletes primary snapshot, backup, temp, and backup-mirror temp files on disk.
     * - Clears persisted playback/resume prefs atomically, including legacy resume keys.
     * - Updates last-played fields in-memory and does NOT touch library/track history.
     */
    fun clearPlaybackSessionSnapshot() {
        synchronized(snapshotWriteLock) {
            playbackResetEpoch.incrementAndGet()
            pendingSnapshotWrite.set(null)
            lastSnapshotEncodedHash = 0
            lastSnapshotWriteAtMs = 0L
            lastPersistedTrackId = Long.MIN_VALUE
            lastPersistedTrackPath = ""
            lastPersistedPositionSec = -1f
            snapshotPrimaryFile.delete()
            snapshotBackupFile.delete()
            snapshotTmpFile.delete()
            java.io.File(context.filesDir, "$SNAPSHOT_BACKUP_FILE_NAME.tmp").delete()
            synchronized(prefsWriteLock) {
                prefs.edit()
                    .remove("lastPlayedTrackId")
                    .remove("lastPlayedPositionSec")
                    .remove("lastPlayedTrackJson")
                    .remove("isShuffle")
                    .remove("activeQueueIds")
                    .remove("shuffledTrackIds")
                    .remove("shuffledIndex")
                    .remove("isPlaying")
                    .remove("last_track_id")
                    .remove("session_snapshot_v1")
                    .commit()
                _settings.value = _settings.value.copy(
                    lastPlayedTrackId = 0L,
                    lastPlayedPositionSec = 0f,
                    lastPlayedTrackJson = ""
                )
            }
        }
    }

    fun removeLinkedCustomPresetFolder(folderUri: String) = synchronized(prefsWriteLock) {
        val currentSet = prefs.getStringSet("linkedCustomPresetFolders", emptySet())?.toMutableSet() ?: mutableSetOf()
        currentSet.removeAll { it.startsWith("$folderUri|") }
        prefs.edit().putStringSet("linkedCustomPresetFolders", currentSet).apply()

        val parsed = currentSet.mapNotNull {
            val parts = it.split("|", limit = 2)
            if (parts.size == 2) Pair(parts[0], parts[1]) else null
        }
        _settings.value = _settings.value.copy(linkedCustomPresetFolders = parsed)
    }
}
