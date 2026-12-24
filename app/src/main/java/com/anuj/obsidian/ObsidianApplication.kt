package com.anuj.obsidian

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.size.Precision
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.local.TrackArtworkInterceptor
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.di.DefaultObsidianAppContainer
import com.anuj.obsidian.di.ObsidianAppContainer
import com.anuj.obsidian.ui.player.AudioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class ObsidianApplication : Application(), ImageLoaderFactory {

    val container: ObsidianAppContainer by lazy {
        DefaultObsidianAppContainer(this, applicationScope)
    }

    companion object {
        lateinit var instance: ObsidianApplication
            private set

        val applicationScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + ObsidianCrashLogger.coroutineExceptionHandler("ObsidianApplication.applicationScope")
        )

        val isInitialized: Boolean
            get() = ::instance.isInitialized

        val appContainer: ObsidianAppContainer
            get() = instance.container

        val database: AppDatabase
            get() = appContainer.database

        val repository: ObsidianRepository
            get() = appContainer.repository

        val playerManager: AudioPlayerManager
            get() = appContainer.playerManager

        fun getPlayerManagerOrNull(): AudioPlayerManager? {
            if (!::instance.isInitialized) return null
            return runCatching { instance.container.playerManager }
                .onFailure { android.util.Log.w("ObsidianApplication", "playerManager unavailable during early boot: ${it.message}") }
                .getOrNull()
        }

        fun getRepositoryOrNull(): ObsidianRepository? {
            if (!::instance.isInitialized) return null
            return runCatching { instance.container.repository }
                .onFailure { android.util.Log.w("ObsidianApplication", "repository unavailable during early boot: ${it.message}") }
                .getOrNull()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        ObsidianCrashLogger.telemetryProvider = {
            runCatching {
                val pm = this.container.initializedPlayerManagerOrNull
                val tr = pm?.getCurrentTrack()
                val engineMode = this@ObsidianApplication.container.initializedRepositoryOrNull
                    ?.settings?.value?.playbackEngineMode
                val dac = com.anuj.obsidian.audio.usb.UsbDacOutputManager.hardwareStatus.value
                buildString {
                    appendLine("ActiveTrack: ${tr?.title ?: "None"} (${tr?.format ?: "-"} ${tr?.sampleRate ?: "-"})")
                    appendLine("Playback: isPlaying=${pm?.isPlaying() ?: false}, state=${pm?.getPlaybackState() ?: "UNINITIALIZED"}, engine=${engineMode ?: "UNINITIALIZED"}")
                    appendLine("AudioRoute: usb=${dac.isUsbDacConnected}, class=${dac.classification.label}, device=${dac.dacName}, rate=${dac.hardwareSampleRate}Hz, bitPerfect=${dac.isBitPerfect}")
                }.trimEnd()
            }.getOrDefault("Telemetry unavailable")
        }
        ObsidianCrashLogger.init(this)
        com.anuj.obsidian.util.NetworkReachabilityObserver.init(this)
        com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.initialize(this)
        com.anuj.obsidian.ui.dsp.ObsidianDspEngine.initGlobalPersistence(this)
        com.anuj.obsidian.data.remote.ObsidianHttpClient.applyDeviceTierLimits(
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(this)
        )

        // Immediately pre-warm SharedPreferences XML and SQLite Room handle off the Main thread
        // in parallel with Activity launch so first-frame ViewModel reads hit warm in-memory caches.
        applicationScope.launch {
            runCatching {
                getSharedPreferences("obsidian_prefs", MODE_PRIVATE)
                com.anuj.obsidian.data.remote.nas.NetworkMusicServerManager.init(this@ObsidianApplication)
                container.database
            }
        }

        applicationScope.launch {
            try {
                com.anuj.obsidian.util.runCatchingCancellable {
                // Initialize shared OkHttp disk cache BEFORE building Coil / API clients so baseClient
                // always attaches the disk cache on first use.
                com.anuj.obsidian.data.remote.ObsidianHttpClient.configureHttpCache(cacheDir)
                // Pre-warm Coil ImageLoader (OkHttpClient + MemoryCache + DiskCache) off the Main thread
                // before the first Compose frame queries memoryCache synchronously.
                coil.Coil.imageLoader(this@ObsidianApplication)
                com.anuj.obsidian.audio.usb.UsbDacOutputManager.init(this@ObsidianApplication)
                com.anuj.obsidian.util.BluetoothAudioCodecManager.initialize(this@ObsidianApplication)
                com.anuj.obsidian.ui.visualizer.CustomMilkdropManager.initializeSync(this@ObsidianApplication)
                val hardwareTier = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(this@ObsidianApplication)
                val isPotato = hardwareTier == com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO
                // Allow first frames & Compose shader warmup to complete before touching disk/monitors;
                // stagger further on POTATO eMMC devices so cold launch stays instant.
                kotlinx.coroutines.delay(if (isPotato) 1_100L else 550L)
                com.anuj.obsidian.data.remote.ytdlp.AndroidJsBridge.init(this@ObsidianApplication)
                com.anuj.obsidian.data.remote.unified.TempAudioCacheManager.cleanupAbandonedTempFiles(this@ObsidianApplication)
                com.anuj.obsidian.ui.visualizer.BuiltinTextureInstaller.ensureInstalled(this@ObsidianApplication)
                com.anuj.obsidian.ui.visualizer.CustomMilkdropManager.initialize(this@ObsidianApplication)
                val currentSettings = container.repository.settings.value
                // Startup sweep: clear download orphans (`.part` staging, zero-byte reservations,
                // stuck MediaStore IS_PENDING rows) left behind when the process died mid-download.
                com.anuj.obsidian.util.ObsidianStorageCleanupManager.sweepDownloadOrphansAtStartup(
                    this@ObsidianApplication, currentSettings
                )
                com.anuj.obsidian.ui.dsp.DspDeviceProfileManager.startMonitoring(
                    context = this@ObsidianApplication,
                    initialAutoSwitch = currentSettings.autoSwitchDspByDevice
                )
                // Stagger heavy WorkManager & Room seeding so cold launch stays completely fluid
                kotlinx.coroutines.delay(if (isPotato) 4_200L else 2_200L)
                // Use shared device-capability policy so low-RAM, battery-saver, and background-restricted
                // devices never eagerly initialize Chaquopy (~25-35 MB) during startup or background checks.
                val runtimeProfile = com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimePolicy
                    .evaluateDeviceProfile(this@ObsidianApplication)
                if (com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimePolicy.shouldEagerlyWarmPythonOnStartup(runtimeProfile) &&
                    !currentSettings.offlineMode &&
                    com.anuj.obsidian.util.NetworkReachabilityObserver.isNetworkAvailable
                ) {
                    com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine.getInstance(this@ObsidianApplication).ensureInitialized()
                }
                com.anuj.obsidian.audio.analysis.AudioLibraryAnalysisWorker.enqueue(this@ObsidianApplication)
                com.anuj.obsidian.data.remote.scrobble.ScrobbleFlushWorker.enqueue(this@ObsidianApplication)
                com.anuj.obsidian.data.remote.ytdlp.YtDlpAutoUpdateWorker.scheduleForCurrentPolicy(this@ObsidianApplication)
                com.anuj.obsidian.data.repository.AutoBackupWorker.scheduleIfEnabled(
                    context = this@ObsidianApplication,
                    enabled = currentSettings.scheduledAutoBackupEnabled
                )
                val startupAutoUpdateGate = com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimePolicy
                    .evaluateAutomaticUpdateGate(this@ObsidianApplication)
                if (startupAutoUpdateGate is com.anuj.obsidian.data.remote.ytdlp.AutoUpdateGateDecision.Allowed) {
                    applicationScope.launch {
                        kotlinx.coroutines.delay(6_000L)
                        com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater.checkAndInstallSilentlyIfAvailable(
                            this@ObsidianApplication
                        )
                    }
                }
                // Seed starter smart playlists in a single Room transaction if table is empty
                val smartDao = container.database.smartPlaylistDao()
                if (smartDao.countSmartPlaylists() == 0) {
                    smartDao.insertSmartPlaylists(
                        com.anuj.obsidian.data.repository.SmartPlaylistEngine.starterPresets()
                    )
                }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "ObsidianApplication.onCreate.backgroundInit")
            }
            } finally {
                // Optional startup work (yt-dlp, workers, Chaquopy warm-up) must never keep the
                // crash counter from resetting on otherwise healthy launches.
                CrashLoopManager.markCriticalStartupCompleted()
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        val activityManager = getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager
        val maxHeapBytes = Runtime.getRuntime().maxMemory().coerceAtLeast(64L * 1024L * 1024L)
        val totalRamMb = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getTotalRamMb(this)
        val hardwareTier = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.getDeviceTier(this)
        val isPotato = hardwareTier == com.anuj.obsidian.ui.visualizer.DevicePerformanceTier.POTATO ||
            totalRamMb in 1L..3072L
        val isLowRam = isPotato ||
            activityManager?.isLowRamDevice == true ||
            (maxHeapBytes / (1024L * 1024L)) <= 192L

        // Cap strong-reference bitmap memory cache tightly on potato/low-RAM devices so heap
        // headroom stays reserved for ExoPlayer audio buffers, DSP state, and Compose frames.
        val targetPercent = when {
            isPotato -> 0.10
            isLowRam -> 0.14
            else -> 0.18
        }
        val minCacheBytes = if (isPotato) 6L * 1024L * 1024L else 8L * 1024L * 1024L
        val memoryCacheCapBytes = when {
            isPotato -> 12L * 1024L * 1024L
            isLowRam -> 16L * 1024L * 1024L
            else -> 48L * 1024L * 1024L
        }
        val computedMemoryCacheBytes = ((maxHeapBytes * targetPercent).toLong())
            .coerceIn(minCacheBytes, memoryCacheCapBytes)
            .toInt()

        // Let Coil create its disk cache directory lazily on its IO dispatcher instead of calling
        // exists()/mkdirs() synchronously on the Main thread during first-frame composition.
        val dedicatedDiskCacheDir = File(cacheDir, "image_cache")

        val artworkHttpClient = com.anuj.obsidian.data.remote.ObsidianHttpClient.newBuilder()
            .cache(null) // Coil manages its dedicated 48-128 MB image_cache; keep obsidian_http_cache free for API JSON
            .dns(com.anuj.obsidian.data.remote.ProviderNetworkDiagnostics.DiagnosticFallbackDns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", MusicApiService.BROWSER_USER_AGENT)
                    .header("Accept", "image/webp,image/jpeg,image/png,image/*,*/*;q=0.8")
                    .build()
                chain.proceed(req)
            }
            .build()

        val fetcherThreads = when {
            isPotato -> 2
            isLowRam -> 3
            else -> 4
        }
        val decoderThreads = com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.currentBudget
            .maxConcurrentCoilDecodes
            .coerceIn(1, 3)

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return ImageLoader.Builder(this)
            .okHttpClient(artworkHttpClient)
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(fetcherThreads))
            .decoderDispatcher(Dispatchers.Default.limitedParallelism(decoderThreads))
            .components {
                add(TrackArtworkInterceptor(this@ObsidianApplication))
            }
            .bitmapConfig(if (isLowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888)
            .allowRgb565(true)
            .allowHardware(!isLowRam && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
            .precision(Precision.INEXACT)
            .crossfade(false)
            .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
            .diskCachePolicy(coil.request.CachePolicy.ENABLED)
            .networkCachePolicy(coil.request.CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(computedMemoryCacheBytes)
                    .strongReferencesEnabled(true)
                    .weakReferencesEnabled(!isPotato)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(dedicatedDiskCacheDir)
                    .maxSizeBytes(
                        when {
                            isPotato -> 48L * 1024L * 1024L
                            isLowRam -> 64L * 1024L * 1024L
                            else -> 128L * 1024L * 1024L
                        }
                    )
                    .build()
            }
            .respectCacheHeaders(false)
            .build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onMemoryPressure(level)
            when {
                // Critical foreground pressure or background memory reclamation -> full eviction
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                    com.anuj.obsidian.ui.visualizer.ProjectMGLSurfaceView.onCriticalMemoryPressure()
                    com.anuj.obsidian.data.local.FastAlbumArtHelper.trimMemoryCache(evictAll = true)
                    com.anuj.obsidian.ui.util.ArtworkPaletteCache.clear()
                    com.anuj.obsidian.util.AudioWaveformExtractor.trimMemoryCache(evictAll = true)
                    com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.trimMemoryCache(evictAll = true)
                    com.anuj.obsidian.data.remote.MusicApiChartsModule.trimMemoryCache()
                    com.anuj.obsidian.data.remote.SpotiFlacModule.trimMemoryCache()
                    com.anuj.obsidian.data.remote.MusicApiLyricsModule.trimMemoryCache(evictAll = true)
                    com.anuj.obsidian.data.repository.RecommendationEngine.trimMemoryCache()
                    com.anuj.obsidian.data.remote.MusicApiService.trimUnifiedSearchCache()
                    com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.clear()
                    com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()
                    coil.Coil.imageLoader(this).memoryCache?.clear()
                }
                // App merely backgrounded (UI_HIDDEN = 20) or moderate pressure -> gentle trim only,
                // keeping active notification album art & recent thumbnails hot for instant resume.
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                    com.anuj.obsidian.data.local.FastAlbumArtHelper.trimMemoryCache(evictAll = false)
                    com.anuj.obsidian.ui.util.ArtworkPaletteCache.trimMemory(evictAll = false)
                    com.anuj.obsidian.util.AudioWaveformExtractor.trimMemoryCache(evictAll = false)
                    com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.trimMemoryCache(evictAll = false)
                    com.anuj.obsidian.data.remote.SpotiFlacModule.trimMemoryCache()
                    com.anuj.obsidian.data.remote.MusicApiLyricsModule.trimMemoryCache(evictAll = false)
                    com.anuj.obsidian.data.remote.MusicApiService.trimUnifiedSearchCache()
                    coil.Coil.imageLoader(this).memoryCache?.trimMemory(level)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        runCatching {
            com.anuj.obsidian.ui.visualizer.DevicePerformanceManager.onMemoryPressure(
                android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            )
            com.anuj.obsidian.ui.visualizer.ProjectMGLSurfaceView.onCriticalMemoryPressure()
            com.anuj.obsidian.data.local.FastAlbumArtHelper.trimMemoryCache(evictAll = true)
            com.anuj.obsidian.ui.util.ArtworkPaletteCache.clear()
            com.anuj.obsidian.util.AudioWaveformExtractor.trimMemoryCache(evictAll = true)
            com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.trimMemoryCache(evictAll = true)
            com.anuj.obsidian.data.remote.MusicApiChartsModule.trimMemoryCache()
            com.anuj.obsidian.data.remote.SpotiFlacModule.trimMemoryCache()
            com.anuj.obsidian.data.remote.MusicApiLyricsModule.trimMemoryCache(evictAll = true)
            com.anuj.obsidian.data.repository.RecommendationEngine.trimMemoryCache()
            com.anuj.obsidian.data.remote.MusicApiService.trimUnifiedSearchCache()
            com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore.clear()
            com.anuj.obsidian.data.repository.LibraryIntegrityDoctorEngine.invalidateCache()
            coil.Coil.imageLoader(this).memoryCache?.clear()
        }
    }
}
