# Auvelis

**Auvelis Audio** — *Sound Without Compromise.*

Studio-grade Hi-Res & Lossless Audio Player for Android built with Kotlin, Jetpack Compose, Media3 ExoPlayer, Room, and native OpenGL ES / projectM 4.1.7 visualizers.

## Download

- **Latest signed APK:** https://github.com/Anuj816/Auvelis/releases/latest
- Recommended: `Auvelis-v2.9.1-arm64-v8a-release.apk` on 64-bit ARM devices (smaller download); `Auvelis-v2.9.1-universal-release.apk` for 32-bit ARM and every other device.

- **Application ID**: `com.anuj.auvelis` (`namespace = "com.anuj.obsidian"`)
- **Platform Targets**: `minSdk = 24` · `compileSdk = 35` · `targetSdk = 35` · `versionName = "2.9.1"` (`versionCode = 26`)
- **Visual Identity**: Geometric circular aperture mark, **Studio Velvet** default AMOLED theme (`#000000` canvas, `#FA243C` crimson-rose accent), **Auvelis Signature** preset (`#080B10` obsidian canvas, `#C8CDD4` brushed silver, `#D6BE96` champagne), **Emerald Studio**, additional curated palettes, and optional **Material You** dynamic color on Android 12+

---

## Core Features

### Hi-Res & Lossless Playback Engine
- **Format & Container Support**: Local and lossless playback for FLAC, ALAC (including native ALAC decoding), WAV, OPUS, OGG, AAC/M4A, and MP3 via AndroidX Media3 (`ExoPlayer` + `MediaLibraryService`), plus `.cue` sheet virtual track splitting.
- **Bit-Perfect & Hardware Output**: USB DAC hot-plug detection and direct routing (`UsbDacOutputManager` / `UsbDacManager`), Bluetooth codec diagnostics, ReplayGain loudness normalization (sanitized and clamped to `[-24 dB, +12 dB]`), and gapless playback (`GaplessPlaybackCoordinator`).
- **Dual-Deck AutoMix**: Seamless crossfade and beat-aware transitions between tracks with single-advance track-end coordination (`TrackEndAdvanceGate`) across `STATE_ENDED`, gapless auto-transitions, and AutoMix promotions.
- **Smooth VSync Timelines**: High-precision VSync-interpolated progress bars on both the Full Player and Mini Player eliminate stepped jumping during playback and scrubbing.

### Unlimited Queues & Refactored Smart Shuffle Engine
- **Truly Unlimited Queues & Persistence**: Full-library `All Songs` contexts, playlists, folders, and explicit user queues scale without any artificial 400-song cap. Playback session snapshots (`PlaybackSessionSnapshot` v2) persist the full context, explicit queue, and exact shuffled order/cursor (`shuffledTrackIds` / `shuffledPosition`) while stripping bulky lyric strings from non-active entries to keep disk I/O fast.
- **O(1) Context & Shuffle Traversal**: `PlaybackContext`, `ShuffleTraversal`, and `ShuffleManager` use zero-allocation adjacent hot-paths and lazy/O(1) entry index maps for instant next/previous/jump lookups even across multi-thousand-song libraries, with seamless late-hydration interleaving (`interleaveNewEntriesIntoUpcoming`) when the full library finishes loading.
- **Smart Shuffle Algorithms (`SmartShuffleAlgorithms`)**:
  - **Standard & Structural Modes**: `SHUFFLE_ALL`, `SHUFFLE_TRACKS`, `SHUFFLE_CATEGORIES` (randomized album/folder order preserving track sequence), and `SHUFFLE_SONGS_AND_CATEGORIES` (randomized category order plus artist-spread shuffling inside each category).
  - **Intelligent Modes**: `SMART_SHUFFLE` (heap-safe artist-spread with O(1) sliding cooldown window), `ENERGY_FLOW` (BPM + harmonic half/double-time + duration/genre chaining), `GENRE_TRANSITIONS`, `RECENT_BIAS`, `DISCOVERY`, and `SMART_MIX`.
  - **Mode-Preserving Cycle Wrap**: `REPEAT_MODE_ALL` rebuilds the next cycle using the active shuffle algorithm without repeating the closing track back-to-back, while preserving deterministic Back navigation history.

### Edge-to-Edge GPU & MilkDrop Visualizers
- **Full-Bleed Rendering**: Full-screen and in-player edge-to-edge visualizations extend behind status/navigation chrome with hardware-accelerated MilkDrop (`.milk`) and custom GLSL shaders powered by native **projectM 4.1.7** (`libobsidian_projectm.so`, 16 KB page aligned) plus a built-in shader/preset runtime and editor.
- **Adaptive Thermal & Memory Throttling**: `DevicePerformanceManager` adapts frame pacing by device tier, thermal state, and active list scrolling; `ProjectMGLSurfaceView` immediately pauses GL loops and releases native projectM instances on `TRIM_MEMORY_RUNNING_CRITICAL`, `onLowMemory`, or immersive screen exit, and cleanly re-initializes on return.

### Audiophile DSP, Tagging & Focus Engines
- **DSP Chain**: Parametric and 10-band graphic EQ, AutoEQ profile import/export, Impulse Convolution Reverb, DDC headphone profiles, PCM DSP processing, Android `DynamicsProcessing`, and per-output-device DSP profiles.
- **NeuralFocus Synth**: Generative focus soundscapes (`NeuralFocusSynthController`) that pause the main player through mutually exclusive system audio focus.
- **Audio Tools & Metadata**: Embedded audio tag editor (JAudioTagger + `ModernAudioTagger`), CUE sheet parser, ringtone/audio cutter, waveform extraction, acoustic metadata enrichment (`LibraryMetadataEnricher` / `MetadataEnrichmentWorker`), and audio fingerprinting / song recognition.

### Lyrics, Widgets & System Integration
- **Glitch-Free Home Screen Widgets**: Compact and Expanded widgets (`ObsidianWidgetProvider`) feature minimal-diff `RemoteViews` updates, fixed single-line typography metrics to prevent vertical text jitter, 0 ms immediate pushes on synced lyric transitions, and native `Chronometer` ticking with tabular numerals (`tnum`) that never jumps or resets during playback.
- **Live Notification Lyrics & Lyric Cards**: Synced LRC/karaoke lyrics update in real time inside the Media3 playback notification with per-track timing offset support, plus shareable styled Lyric Cards (`KaraokeEnhancerAndCardExporter`).
- **System & Ecosystem**: Quick Settings playback tile, Android Auto / Wear OS paged media browse tree (`ObsidianMediaLibraryTree`), Drive Mode (`keepScreenOn`), Folder Hierarchy browser, Last.fm & ListenBrainz scrobbling (with offline retry queue), Subsonic / DLNA NAS streaming, Wi-Fi **Party Link** multi-room sync, **Auvelis Wrapped** listening analytics (All Time / 30 Days / 7 Days with 24-hour listening rhythm and shareable summaries), and built-in GitHub release **App Updates**.

---

## Architecture Overview

Auvelis follows an MVVM + Repository architecture under `app/src/main/java/com/anuj/obsidian/`:

| Package | Responsibility |
| --- | --- |
| `audio/` | Acoustic analysis, USB DAC routing, diagnostics, Dual-Deck DJ engine, fingerprinting/recognition, gapless coordination, synced LRC lyrics & card export, mastering, ReplayGain |
| `data/local/` | Room `AppDatabase` (schema v11, 12 entities, 11 DAOs), paged `TrackDao`, album art LRU/disk cache (`FastAlbumArtHelper`), JAudioTagger & modern tagger |
| `data/model/` | Immutable domain & UI models (`DownloadedTrack`, `PlaybackContext`, `QueueEntry`, `PlaybackSessionSnapshot`, `AppSettings`, playlists, stats, bookmarks) |
| `data/remote/` | GitHub App Updates checker, Subsonic/DLNA NAS clients, Party Link LAN server/discovery, Last.fm & ListenBrainz scrobblers |
| `data/repository/` | Single source of truth for library, playlists, settings, analytics, and backup/restore |
| `ui/dsp/` | Parametric/10-band EQ, AutoEQ, biquad filters, convolution reverb, dynamics, PCM DSP, per-device profiles |
| `ui/player/` | `AudioPlayerManager`, `ObsidianPlaybackService`, `MediaNotificationManager`, `ObsidianWidgetProvider`, `PlaybackProgressTracker`, `ShuffleManager`, `SmartShuffleAlgorithms`, `PlaybackQueueResolutionHelper`, `PlaybackSessionSnapshotHelper` |
| `ui/screens/` | `HomeScreen`, `LibraryScreen`, `PlayerScreen`, `QueueScreen`, `AnalyticsScreen` (Wrapped), `DriveModeScreen`, `FolderHierarchyScreen`, `ImmersiveVisualizerScreen`, `SettingsScreen` |
| `ui/theme/` | `AppThemePalette` (Studio Velvet default, Auvelis Signature, Emerald Studio, Material You dynamic color), typography, Material 3 surface tokens |
| `ui/visualizer/` | Native projectM 4.1.7 bridge, MilkDrop/GLSL runtime & presets, edge-to-edge renderers, `DevicePerformanceManager` |
| `util/` | ALAC decoder, audio buffer evaluator, audio cutter, waveform extractor, Bluetooth codec helper, OEM battery & permission utilities |

---

## Build & Setup

1. Ensure **Android SDK Platform 35**, **Android NDK (`28.2.13676358`)**, and **CMake `3.22.1`** are installed with `ANDROID_SDK_ROOT` configured.
2. Build or run tests via Gradle:
   - Debug APK: `gradle assembleDebug`
   - Unit & Robolectric Tests (JVM-only, skips native CMake automatically): `gradle :app:testDebugUnitTest`
   - Release APK (universal, arm64 + armv7): `gradle :app:assembleRelease`
   - Release APK (arm64 only, used for the smaller CI artifact): `gradle :app:assembleRelease -PabiTarget=arm64`
   - App Bundle: `gradle :app:bundleRelease`
3. Optional third-party API keys can be configured via `.env` (never committed) or the AI Studio Secrets panel; no key is required to build or play local audio libraries.

---

## Release Signing

Release builds read signing credentials from environment variables or an uncommitted, git-ignored root `keystore.properties` file:

- **Environment variables**: `OBSIDIAN_RELEASE_STORE_FILE`, `OBSIDIAN_RELEASE_STORE_PASSWORD`, `OBSIDIAN_RELEASE_KEY_ALIAS`, `OBSIDIAN_RELEASE_KEY_PASSWORD`
- **Or `keystore.properties`**: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`
- Release artifacts (`assembleRelease` / `bundleRelease`) are **only signed when all four credentials are present and the keystore file exists**; otherwise debug builds use `debug.keystore` and local release builds produce unsigned artifacts.
- CI publishes two signed release APKs: an arm64-only package (`-PabiTarget=arm64`) and a universal package (arm64 + armv7). Both use R8 minification, resource shrinking, and `SYMBOL_TABLE` native debug symbols. The in-app updater prefers the arm64 package on arm64 devices and falls back to the universal package.

---

## Release Checklist

- [ ] **Version & Schema**: Verify `versionCode` (`26`) and `versionName` (`"2.9.1"`) in `app/build.gradle.kts` and ensure `app/schemas/` contains the latest Room v11 schema JSON.
- [ ] **Unit & Robolectric Suite**: Run `gradle :app:testDebugUnitTest --max-workers=1` and verify all suites pass (`WidgetRegressionTest`, `ShuffleEngineRegressionTest`, `ShuffleManagerUnitTest`, `PlaybackArchitectureTests`, `WrappedAndGitHubUpdatesTest`, `DjEngineThemeAndSpotifyUnitTest`, `ProjectMLifecycleRegressionTest`, `MilkdropRuntimeUnitTest`, `BackupRestoreUnitTest`, `HardeningPassVerificationTest`, `FinalAuditRegressionTest`).
- [ ] **Signing & Secrets**: Confirm `keystore.properties` and `.env` are uncommitted and signing credentials are injected for signed releases.
- [ ] **R8 & Release Dry-Run**: Run `gradle :app:assembleRelease :app:bundleRelease` and verify the universal APK, the arm64 APK (`-PabiTarget=arm64`), the `.aab`, and ProGuard keep rules for JNI/projectM and JAudioTagger.
- [ ] **Device Smoke Pass**: Verify gapless playback, Dual-Deck AutoMix, unlimited queue & smart shuffle modes, smooth full/mini player timelines, edge-to-edge visualizers & projectM exit/re-open, compact & expanded home-screen widgets with live lyrics, live notification lyrics, Auvelis Wrapped, App Updates, Drive Mode `keepScreenOn`, Party Link PIN/token gate, and backup secret stripping.

---

## Audio Output Modes & Focus Exclusivity

Auvelis coordinates Android audio focus across its playback engines so only one engine drives hardware output at a time:

- **Mutually Exclusive Engines**: Main Media3 player (including Dual-Deck AutoMix) and **NeuralFocus Synth** (`NeuralFocusSynthController`) mutually pause/stop one another on start and cleanly release audio focus on pause, stop, permanent focus loss, or headset unplug (`ACTION_AUDIO_BECOMING_NOISY`).
- **USB DAC Hot-Plug**: `UsbDacOutputManager` / `UsbDacManager` clears stale `AudioDeviceInfo` handles immediately on `ACTION_USB_DEVICE_DETACHED` and routes active `AudioTrack` instances back to default system output (`setPreferredDevice(null)`).

---

## In-App Backup & Restore

Android system cloud backup (`allowBackup`) is disabled so credentials never leave the device. Use **Settings → Storage → Library Backup & Restore**:

- **Coverage**: Tracks, playlists, smart playlists, track bookmarks, search history, non-secret settings, per-device DSP profiles, and full unlimited playback resume state (`playback_context_snapshot.json` + resume preferences). User exports write to a user-selected SAF URI; internal snapshots live under `filesDir/backups/`.
- **Secret Stripping**: Last.fm / ListenBrainz tokens, NAS `tokenOrPassword` credentials, API secrets, and authenticated URL userinfo/query parameters are stripped prior to export.
- **Weekly Auto-Backup**: Writes an atomic JSON snapshot to `filesDir/backups/obsidian_auto_backup.json`.

---

## Party Link LAN Trust Model

- **Local Wi-Fi Scope**: Party Link uses UDP discovery beacons on port `49412` and an embedded local HTTP stream server on port `49413` bound strictly to the host's LAN IPv4 interface.
- **Session Token & Optional PIN**: Stream endpoints require a per-session random stream token (`token` query parameter) and support an optional 4–6 digit host PIN (`pin`). Always enable a PIN before hosting on shared or public Wi-Fi networks.

---

## Large-Library Scaling & Database Recovery

- **Paged Room Queries (>5,000 Tracks)**: Library scanning, deduplication, NAS catalog sync, folder removal, backup/restore, resumable acoustic enrichment (`MetadataEnrichmentWorker`), and Android Auto/Wear media browse trees read Room in pages (`TrackDao.forEachTrackPage` / `getTracksPaged`) while sharing a single coalesced `allTracks` flow across UI, queue hydration, and Wrapped analytics.
- **Database Naming & Crash Recovery**: Fresh installs use the Room database `obsidian_database` (schema v11) with explicit upgrade-only migrations and safe one-time migration from legacy `obsidianobsidian_database` installs. On confirmed SQLite corruption, Auvelis quarantines a copy of the database and playback snapshot under `filesDir/recovery_backups/` before rebuilding.

---

## Open Source Licenses & LGPL Notice

Auvelis incorporates open-source libraries under permissive and reciprocal licenses (full texts bundled in-app under **Settings → Diagnostics → Open Source Licenses** and in `NOTICE`):

- **projectM (v4.1.7)** — GNU Lesser General Public License v2.1 (LGPL-2.1). Statically linked into `libobsidian_projectm.so` with 16 KB page alignment; source under `app/src/main/cpp/projectm-4.1.7`.
- **JAudioTagger** — GNU Lesser General Public License v2.1 (LGPL-2.1).
- **AndroidX (Media3, Compose, Room, WorkManager, Lifecycle, Palette)** — Apache License 2.0.
- **OkHttp & Coil** — Apache License 2.0.
- **Reorderable** — Apache License 2.0.
