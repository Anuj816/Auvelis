package com.anuj.obsidian.data.model

@androidx.compose.runtime.Immutable
data class AudioQualityOption(
    val id: String,
    val title: String,
    val description: String,
    val bitDepth: String,
    val sampleRate: String,
    val isLossless: Boolean = true,
    val badgeColor: Long = 0xFFF5A623
)

val AvailableAudioQualities = listOf(
    AudioQualityOption("hi_res_192", "Maximum Available Quality (Lossless)", "Highest available lossless stream from source", "16-bit", "44.1 kHz", true, 0xFFF5A623),
    AudioQualityOption("hi_res_96", "Studio Lossless FLAC", "Uncompressed lossless audio stream", "16-bit", "44.1 kHz", true, 0xFF1DB954),
    AudioQualityOption("cd_44", "CD Quality FLAC", "Standard 1411 kbps Red Book lossless", "16-bit", "44.1 kHz", true, 0xFF00E5FF),
    AudioQualityOption("high_320", "320 kbps High Quality", "Compressed audio for saving internal device storage", "", "44.1 kHz", false, 0xFF94A3B8)
)

@androidx.compose.runtime.Immutable
data class PlayerControlPrefs(
    val showLyricTicker: Boolean = true,
    val showAudioSpecPill: Boolean = true,
    val showToolsStrip: Boolean = true,
    val showVolumeRow: Boolean = true,
    val showOutputFooter: Boolean = true,
    val showFavoriteButton: Boolean = true,
    val capsuleOrder: List<String> = listOf("lyrics", "dsp", "queue"),
    val capsuleButtonSize: String = "standard",
    val capsuleZone: String = "bottom",
    val metadataOrder: List<String> = listOf("favorite", "more"),
    val glassMenuBlur: Boolean = true,
    val artworkScale: Float = 1f,
    val lyricsTextScale: Float = 1f,
    val transportScale: Float = 1f,
    val seekbarScale: Float = 1f,
    val controlScale: Float = 1f,
    val bottomChromeOrder: List<String> = listOf("seekbar", "transport", "volume", "capsule", "footer"),
    val metadataZone: String = "below",
    val tickerZone: String = "below",
    val editLayoutMode: Boolean = false,
    val seekbarOffsetX: Float = 0f,
    val seekbarOffsetY: Float = 0f,
    val transportOffsetX: Float = 0f,
    val transportOffsetY: Float = 0f,
    val capsuleOffsetX: Float = 0f,
    val capsuleOffsetY: Float = 0f,
    val volumeOffsetX: Float = 0f,
    val volumeOffsetY: Float = 0f,
    val footerOffsetX: Float = 0f,
    val footerOffsetY: Float = 0f,
    val metadataOffsetX: Float = 0f,
    val metadataOffsetY: Float = 0f,
    val tickerOffsetX: Float = 0f,
    val tickerOffsetY: Float = 0f
)

@androidx.compose.runtime.Immutable
data class AppSettings(
    val audioQualityId: String = "hi_res_96",
    val playerControlPrefs: PlayerControlPrefs = PlayerControlPrefs(),
    val filenameFormat: String = "{artist} - {title}",
    val downloadFormat: String = "FLAC", // FLAC, WAV, MP3, M4A
    val downloadDestinationMode: String = "APP_MUSIC", // APP_MUSIC, CUSTOM_FOLDER, SYSTEM_MUSIC
    val storagePath: String = "",
    val customDownloadFolderUri: String = "",
    val customDownloadFolderName: String = "",
    val selectedMusicFolderUri: String = "",
    val selectedMusicFolderName: String = "",
    val linkedMusicFolders: List<Pair<String, String>> = emptyList(), // Pair of URI and Display Name
    val hiddenLibraryFolders: Set<String> = emptySet(),
    val autoSyncFolderOnLaunch: Boolean = true,
    val embedLyrics: Boolean = true,
    val generateLrcFile: Boolean = false, // Off by default
    val embedMaxCoverArt: Boolean = true,
    val downloadConcurrentThreads: Int = 3,
    val downloadOverWifiOnly: Boolean = false,
    val autoRetryFailed: Boolean = true,
    val themeMode: String = "tinted", // tinted (full-app themed surfaces), pitch_black (OLED black background)
    val themePreset: String = "velvet", // velvet, auvelis, monochrome, daylight, custom
    val customPrimaryColor: Long = 0xFFFA243CL,
    val customSecondaryColor: Long = 0xFF64D2FFL,
    val customBackgroundColor: Long = 0xFF000000L,
    val visualizerPerformanceMode: String = "smooth_60", // smooth_60, balanced, ultra_low_power, minimalist, disabled
    val gaplessPlayback: Boolean = true, // Gapless playback with seamless Media3 queue pre-buffering
    val crossfadeDurationSec: Float = 0f, // 0f = 0ms true gapless cut, >0f = smooth crossfade
    val volumeNormalizationEnabled: Boolean = false, // ReplayGain style volume normalization
    val skipSilenceEnabled: Boolean = false, // Trim silent gaps inside audio tracks natively via ExoPlayer PCM processor
    val offlineMode: Boolean = false, // When enabled, forces player and media system to only pull tracks from local Room database and local storage
    val autoplayOnLaunch: Boolean = false, // When true, resumes playback automatically on app open. When false (default), keeps player paused on launch.
    val lastPlayedTrackId: Long = 0L,
    val lastPlayedPositionSec: Float = 0f,
    val lastPlayedTrackJson: String = "",
    val lastVisualizerPresetId: Int = 2001,
    val lastVisualizerPresetName: String = "",
    val lastVisualizerPresetPath: String = "",
    val linkedCustomPresetFolders: List<Pair<String, String>> = emptyList(),
    val visualizerMasterEnabled: Boolean = true,
    val visualizerAboveChrome: Boolean = false,
    val visualizerBackgroundMode: String = "dynamic",
    val visualizerFpsLimit: Int = 60,
    val visualizerStyleCategory: String = "MILKDROP",
    val visualizerCycleMode: String = "off",
    val backgroundVisualizerEnabled: Boolean = false,
    val visualizerShowEverywhere: Boolean = false,
    val visualizerAlpha: Float = 0.85f,
    val visualizerColorMode: String = "ORIGINAL", // ORIGINAL, APP_THEME, CUSTOM
    val inactivityTimeoutMinutes: Int = 60, // 30, 60, 120, 0 (0 = disabled)
    val autoplayMode: String = "AUTOPLAY_LIBRARY",
    val advancedShuffleMode: String = "SHUFFLE_OFF", // SHUFFLE_OFF, SHUFFLE_ALL, SHUFFLE_TRACKS, SHUFFLE_CATEGORIES, SHUFFLE_SONGS_AND_CATEGORIES
    val queueReturnMode: String = "RETURN_TO_PREVIOUS", // RETURN_TO_PREVIOUS, CONTINUE_CATEGORY, STOP_PLAYBACK
    val headsetAutoresume: Boolean = false,
    val headsetFadeOutOnDisconnect: Boolean = false,
    val headsetFadeOutDurationSec: Float = 1.5f,
    val dynamicCanvasEnabled: Boolean = false,
    val dynamicCanvasPreset: String = "cosmic_nebula",
    val dynamicCanvasAlpha: Float = 0.85f,
    val dynamicMaterialYouEnabled: Boolean = false,
    val showLayoutBounds: Boolean = false,
    val customRepoUrl: String = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/registry.json",
    val backendServerUrl: String = "https://saavn.dev",
    // Optional self-hosted yt-relay (tools/yt-relay): server-side YouTube
    // search + stream extraction. Empty = fully on-device (default).
    val ytRelayBaseUrl: String = "",
    val ytRelayToken: String = "",
    val backendProvider: String = "Obsidian Universal Full-Length Cluster",
    val hasCompletedOnboarding: Boolean = false,
    val defaultLibraryTab: String = "SONGS",
    val hasSeenCoachMarkMiniPlayerSwipe: Boolean = false,
    val hasSeenCoachMarkShuffleLongPress: Boolean = false,
    val hasSeenCoachMarkSettingsSwipe: Boolean = false,
    val dailyMixLastGeneratedDate: String = "",
    val dailyMixTrackIdsJson: String = "",
    val singleProviderMode: Boolean = false,
    val preferredProviderId: String = "jiosaavn",
    val playbackEngineMode: String = "OBSIDIAN_ENGINE", // Unified dual-deck audio engine
    val dualDeckAutoMixEnabled: Boolean = true,
    val dualDeckAutoMixDurationSec: Float = 6.0f,
    val dualDeckAAudioLowLatency: Boolean = true,
    val dualDeckReplayGainMode: String = "SMART_AUTO", // OFF, TRACK_GAIN, ALBUM_GAIN, SMART_AUTO
    val smartShuffleMode: String = "OFF", // OFF, ALL, RECENT_BIAS, ENERGY_FLOW, GENRE_TRANSITIONS, DISCOVERY, SMART_MIX
    val playerControlsFadeEnabled: Boolean = false, // Auto-dim player chrome when idle or visualizations disabled
    val playerControlsFadeOpacity: Float = 0.25f,
    val liquidGlassEnabled: Boolean = true,
    val liquidGlassIntensity: Float = 0.8f,
    // Scrobbling (Last.fm & ListenBrainz)
    val lastFmEnabled: Boolean = false,
    val lastFmUsername: String = "",
    val lastFmSessionKey: String = "",
    val lastFmApiKey: String = "",
    val lastFmApiSecret: String = "",
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzToken: String = "",
    // Device DSP auto-switching, Notification Lyrics & Scheduled Backups
    val liveLyricsInNotificationEnabled: Boolean = true,
    val progressiveBlurEnabled: Boolean = false,
    val autoSwitchDspByDevice: Boolean = true,
    val scheduledAutoBackupEnabled: Boolean = false,
    val lastAutoBackupTimestamp: Long = 0L,
    // Discord Rich Presence
    val discordRichPresenceEnabled: Boolean = false,
)

@androidx.compose.runtime.Immutable
data class SearchResultItem(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSeconds: Int,
    val coverUrl: String,
    val bitDepth: String = "16-bit",
    val sampleRate: String = "44.1 kHz",
    val provider: String = "Obsidian Universal",
    val isrc: String = "",
    val releaseYear: String = "2024",
    val isExplicit: Boolean = false,
    val streamUrl: String = "",
    val trackNumber: Int = 1,
    val artistId: String = "",
    val artistIds: List<String> = emptyList(),
    val singerMatchScore: Float = 1.0f,
    val popularityScore: Long = 0L,
    val isMetadataOnly: Boolean = false
) {
    fun hasValidStreamUrl(): Boolean {
        val trimmed = streamUrl.trim()
        if (trimmed.isBlank()) return false
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.startsWith("/")
    }

    fun hasPlayableStream(): Boolean {
        if (isMetadataOnly) return false
        return hasValidStreamUrl()
    }
}

