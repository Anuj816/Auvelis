package com.anuj.obsidian

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.anuj.obsidian.data.remote.ytdlp.AutoUpdateDenyReason
import com.anuj.obsidian.data.remote.ytdlp.AutoUpdateGateDecision
import com.anuj.obsidian.data.remote.ytdlp.DeviceRuntimeProfile
import com.anuj.obsidian.data.remote.ytdlp.PersistedRuntimeMetadata
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAutoUpdatePolicy
import com.anuj.obsidian.data.remote.ytdlp.YtDlpAutoUpdateWorker
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimePolicy
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdateState
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
import com.anuj.obsidian.ui.visualizer.DevicePerformanceTier
import com.anuj.obsidian.util.NetworkReachabilityState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class YtDlpSilentAutoUpdateTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    private val normalProfile = DeviceRuntimeProfile(
        tier = DevicePerformanceTier.BALANCED,
        isLowRamDevice = false,
        totalRamMb = 6144L,
        memoryClassMb = 256,
        isPowerSaveMode = false,
        isBackgroundRestricted = false,
        isBatteryLow = false,
        availableStorageBytes = 512L * 1024L * 1024L
    )

    private val lowRamProfile = DeviceRuntimeProfile(
        tier = DevicePerformanceTier.POTATO,
        isLowRamDevice = true,
        totalRamMb = 2048L,
        memoryClassMb = 128,
        isPowerSaveMode = false,
        isBackgroundRestricted = false,
        isBatteryLow = false,
        availableStorageBytes = 512L * 1024L * 1024L
    )

    private val validatedUnmeteredWifi = NetworkReachabilityState(
        isConnected = true,
        isValidated = true,
        isMetered = false,
        transportType = "WIFI"
    )

    private val unvalidatedWifi = NetworkReachabilityState(
        isConnected = true,
        isValidated = false,
        isMetered = false,
        transportType = "WIFI"
    )

    private val validatedMeteredCellular = NetworkReachabilityState(
        isConnected = true,
        isValidated = true,
        isMetered = true,
        transportType = "CELLULAR"
    )

    private val offlineNetwork = NetworkReachabilityState(
        isConnected = false,
        isValidated = false,
        isMetered = true,
        transportType = "NONE"
    )

    private val sampleYtAsset = YtDlpUpdater.PyPiWheelAsset(
        packageName = "yt-dlp",
        version = "2026.12.25",
        wheelUrl = "https://files.pythonhosted.org/packages/yt_dlp-2026.12.25-py3-none-any.whl",
        sha256 = "a".repeat(64),
        sizeBytes = 3_200_000L
    )

    private val sampleEjsAsset = YtDlpUpdater.PyPiWheelAsset(
        packageName = "yt-dlp-ejs",
        version = "0.9.5",
        wheelUrl = "https://files.pythonhosted.org/packages/yt_dlp_ejs-0.9.5-py3-none-any.whl",
        sha256 = "b".repeat(64),
        sizeBytes = 48_000L
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "silent_update_test_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences(YtDlpRuntimePolicy.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun createStagedRuntimeDir(dir: File, version: String): File {
        dir.mkdirs()
        val pkg = File(dir, "yt_dlp").apply { mkdirs() }
        File(pkg, "__init__.py").writeText("# yt-dlp\n")
        File(pkg, "version.py").writeText("__version__ = '$version'\n")
        File(pkg, "YoutubeDL.py").writeText("class YoutubeDL: pass\n")
        return dir
    }

    // -------------------------------------------------------------------------
    // 1. LOW-RAM DEVICE, REPRODUCIBLE BUNDLED VERSIONS & PYTHON-FREE METADATA
    // -------------------------------------------------------------------------

    @Test
    fun lowRamDevice_skipsAutomaticUpdateAndNeverInitializesPython() = runBlocking {
        val pythonInitialized = AtomicBoolean(false)
        val networkTouched = AtomicBoolean(false)

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = lowRamProfile,
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.LOW_RAM_DEVICE), gate)
        assertTrue(YtDlpRuntimePolicy.shouldSkipBackgroundPythonInit(lowRamProfile))
        assertFalse(YtDlpRuntimePolicy.shouldEagerlyWarmPythonOnStartup(lowRamProfile))

        val result = YtDlpUpdater.runSilentAutoUpdatePipeline(
            context = context,
            evaluateGate = { gate },
            readInstalledMetadataWithoutPython = {
                pythonInitialized.set(true)
                PersistedRuntimeMetadata(BuildConfig.BUNDLED_YTDLP_VERSION, BuildConfig.BUNDLED_YTDLP_EJS_VERSION, false, 0L, "test")
            },
            fetchYtDlpAsset = {
                networkTouched.set(true)
                null
            },
            fetchEjsAsset = { null },
            downloadAndStageWithoutPython = { _, _ -> error("Must not download on low-RAM") },
            installStagedRuntime = { _, _ ->
                pythonInitialized.set(true)
                error("Must not initialize Python on low-RAM")
            }
        )

        assertEquals(YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.LOW_RAM_DEVICE), result)
        assertFalse(pythonInitialized.get())
        assertFalse(networkTouched.get())
    }

    @Test
    fun bundledPackageVersions_areExactReproducibleAndAvoidUnnecessaryDownloads() = runBlocking {
        // Fresh install without override or saved prefs reads exact BuildConfig bundled versions
        val missingOverrideDir = File(tempDir, "no_override")
        val freshMeta = YtDlpRuntimePolicy.readInstalledVersionMetadataWithoutPython(
            context = context,
            activeOverrideDir = missingOverrideDir,
            inMemoryStatus = null
        )
        assertEquals(BuildConfig.BUNDLED_YTDLP_VERSION, freshMeta.ytDlpVersion)
        assertEquals(BuildConfig.BUNDLED_YTDLP_EJS_VERSION, freshMeta.ytDlpEjsVersion)
        assertEquals("bundled_build_config", freshMeta.source)
        assertFalse(freshMeta.isOverrideActive)

        // When PyPI latest matches bundled version (e.g. 2026.12.6 vs 2026.12.06), zero downloads occur
        val result = YtDlpUpdater.runSilentAutoUpdatePipeline(
            context = context,
            nowProvider = { 1_770_000_000_000L },
            evaluateGate = { AutoUpdateGateDecision.Allowed },
            readInstalledMetadataWithoutPython = { freshMeta },
            fetchYtDlpAsset = {
                YtDlpUpdater.PyPiWheelAsset(
                    "yt-dlp",
                    BuildConfig.BUNDLED_YTDLP_VERSION,
                    "https://files.pythonhosted.org/yt.whl",
                    "a".repeat(64),
                    100L
                )
            },
            fetchEjsAsset = {
                YtDlpUpdater.PyPiWheelAsset(
                    "yt-dlp-ejs",
                    BuildConfig.BUNDLED_YTDLP_EJS_VERSION,
                    "https://files.pythonhosted.org/ejs.whl",
                    "b".repeat(64),
                    100L
                )
            },
            downloadAndStageWithoutPython = { _, _ -> error("Must not download when bundled already matches latest") },
            installStagedRuntime = { _, _ -> error("Must not install when bundled already matches latest") }
        )
        assertTrue(result is YtDlpUpdater.SilentAutoUpdateResult.UpToDate)
    }

    // -------------------------------------------------------------------------
    // 2. NETWORK POLICY (UNMETERED_ONLY + LEGACY COMPAT + FAIL-CLOSED + STORAGE + BATTERY)
    // -------------------------------------------------------------------------

    @Test
    fun networkAndResourcePolicy_enforcesAllUnifiedSafeguardsAndLegacyCompatibility() {
        // Default is UNMETERED_ONLY and legacy "wifi_only" maps transparently to UNMETERED_ONLY
        assertEquals(YtDlpAutoUpdatePolicy.UNMETERED_ONLY, YtDlpAutoUpdatePolicy.fromPrefValue(null))
        assertEquals(YtDlpAutoUpdatePolicy.UNMETERED_ONLY, YtDlpAutoUpdatePolicy.fromPrefValue("wifi_only"))
        assertEquals(YtDlpAutoUpdatePolicy.UNMETERED_ONLY, YtDlpAutoUpdatePolicy.fromPrefValue("unmetered_only"))
        assertEquals("Unmetered Only", YtDlpAutoUpdatePolicy.UNMETERED_ONLY.displayLabel)

        // Validated unmetered network -> Allowed
        assertEquals(
            AutoUpdateGateDecision.Allowed,
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile, validatedUnmeteredWifi, false, false
            )
        )

        // Unvalidated Wi-Fi (e.g. captive portal / no internet) -> Denied(UNVALIDATED_NETWORK)
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.UNVALIDATED_NETWORK),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile, unvalidatedWifi, false, false
            )
        )

        // Metered cellular -> Denied(METERED_NETWORK) under default UNMETERED_ONLY, Allowed under ANY_NETWORK
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.METERED_NETWORK),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile, validatedMeteredCellular, false, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Allowed,
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.ANY_NETWORK, normalProfile, validatedMeteredCellular, false, false
            )
        )

        // No network -> Denied(NO_NETWORK) even under ANY_NETWORK
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.NO_NETWORK),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.ANY_NETWORK, normalProfile, offlineNetwork, false, false
            )
        )

        // Low battery, low storage (<128 MiB), battery saver, Data Saver / bg restricted, playback, offline, disabled
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile.copy(isBatteryLow = true), validatedUnmeteredWifi, false, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.LOW_STORAGE),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile.copy(availableStorageBytes = 64L * 1024L * 1024L), validatedUnmeteredWifi, false, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.POWER_SAVE_MODE),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile.copy(isPowerSaveMode = true), validatedUnmeteredWifi, false, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BACKGROUND_RESTRICTED),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile.copy(isBackgroundRestricted = true), validatedUnmeteredWifi, false, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.PLAYBACK_ACTIVE),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile, validatedUnmeteredWifi, false, true
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.OFFLINE_MODE),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY, normalProfile, validatedUnmeteredWifi, true, false
            )
        )
        assertEquals(
            AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.DISABLED),
            YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                YtDlpAutoUpdatePolicy.DISABLED, normalProfile, validatedUnmeteredWifi, false, false
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. CANCELLATION PROPAGATION (ALL 6 REQUIRED SCENARIOS)
    // -------------------------------------------------------------------------

    @Test
    fun cancellation_duringYtDlpWheelDownload_propagatesCleansUpAndNeverInstalls() = runBlocking {
        val runtimeRoot = File(tempDir, "cancel_yt_dl_root").apply { mkdirs() }
        val activeDir = createStagedRuntimeDir(File(runtimeRoot, "active"), "2026.12.06")
        val wheelTempDir = File(tempDir, "cancel_yt_dl_tmp")
        val installCalled = AtomicBoolean(false)

        var caughtCancel = false
        try {
            YtDlpUpdater.runSilentAutoUpdatePipeline(
                context = context,
                nowProvider = { 1_770_000_000_000L },
                evaluateGate = { AutoUpdateGateDecision.Allowed },
                readInstalledMetadataWithoutPython = {
                    PersistedRuntimeMetadata("2026.12.06", "0.9.0", true, 0L, "override_disk")
                },
                fetchYtDlpAsset = { sampleYtAsset },
                fetchEjsAsset = { sampleEjsAsset },
                downloadAndStageWithoutPython = { yt, ejs ->
                    YtDlpUpdater.stageWheelsWithCancellationSafety(
                        runtimeRoot = runtimeRoot,
                        wheelTempDir = wheelTempDir,
                        stagingPrefix = "staging_test_",
                        ytAsset = yt,
                        ejsAsset = ejs,
                        downloadYt = { dest ->
                            dest.writeText("partial")
                            throw CancellationException("Cancelled during yt-dlp wheel download")
                        },
                        extractYt = { _, _ -> error("Must not extract after cancel") },
                        downloadEjs = { error("Must not download EJS after cancel") },
                        extractEjs = { _, _ -> error("Must not extract EJS after cancel") }
                    )
                },
                installStagedRuntime = { _, _ ->
                    installCalled.set(true)
                    error("Must never enter installation after cancellation")
                }
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }

        assertTrue("CancellationException must propagate during yt-dlp download", caughtCancel)
        assertFalse(installCalled.get())
        assertFalse("Temp wheel dir must be cleaned up", wheelTempDir.exists())
        assertTrue("No staging dirs left behind", runtimeRoot.listFiles()?.none { it.name.startsWith("staging_") } == true)
        assertEquals("2026.12.06", YtDlpRuntimePolicy.parsePythonVersionFile(File(activeDir, "yt_dlp/version.py")))
    }

    @Test
    fun cancellation_duringOptionalEjsDownload_propagatesWhileOrdinaryErrorStillSucceeds() = runBlocking {
        val runtimeRoot = File(tempDir, "cancel_ejs_root").apply { mkdirs() }
        val activeDir = createStagedRuntimeDir(File(runtimeRoot, "active"), "2026.12.06")
        val wheelTempDir = File(tempDir, "cancel_ejs_tmp")
        val installCalled = AtomicBoolean(false)

        // A) CancellationException during optional EJS download MUST propagate (NOT swallowed!)
        var caughtCancel = false
        try {
            YtDlpUpdater.runSilentAutoUpdatePipeline(
                context = context,
                nowProvider = { 1_770_000_000_000L },
                evaluateGate = { AutoUpdateGateDecision.Allowed },
                readInstalledMetadataWithoutPython = {
                    PersistedRuntimeMetadata("2026.12.06", "0.9.0", true, 0L, "override_disk")
                },
                fetchYtDlpAsset = { sampleYtAsset },
                fetchEjsAsset = { sampleEjsAsset },
                downloadAndStageWithoutPython = { yt, ejs ->
                    YtDlpUpdater.stageWheelsWithCancellationSafety(
                        runtimeRoot = runtimeRoot,
                        wheelTempDir = wheelTempDir,
                        stagingPrefix = "staging_ejs_",
                        ytAsset = yt,
                        ejsAsset = ejs,
                        downloadYt = { dest -> dest.writeText("ok") },
                        extractYt = { _, stage -> createStagedRuntimeDir(stage, yt.version) },
                        downloadEjs = { dest ->
                            dest.writeText("partial_ejs")
                            throw CancellationException("Cancelled during optional EJS download")
                        },
                        extractEjs = { _, _ -> error("Must not extract EJS after cancel") }
                    )
                },
                installStagedRuntime = { _, _ ->
                    installCalled.set(true)
                    error("Must never enter installation when cancelled in optional EJS download")
                }
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }

        assertTrue("Optional EJS path MUST NOT swallow CancellationException", caughtCancel)
        assertFalse(installCalled.get())
        assertFalse("Temp wheel dir must be cleaned up", wheelTempDir.exists())
        assertTrue("Staging dir must be cleaned up", runtimeRoot.listFiles()?.none { it.name.startsWith("staging_") } == true)
        assertEquals("2026.12.06", YtDlpRuntimePolicy.parsePythonVersionFile(File(activeDir, "yt_dlp/version.py")))

        // B) Ordinary IOException during optional EJS download IS still safely skipped so core yt-dlp succeeds
        val stagedDir = YtDlpUpdater.stageWheelsWithCancellationSafety(
            runtimeRoot = runtimeRoot,
            wheelTempDir = File(tempDir, "ordinary_ejs_tmp"),
            stagingPrefix = "staging_ok_",
            ytAsset = sampleYtAsset,
            ejsAsset = sampleEjsAsset,
            downloadYt = { dest -> dest.writeText("ok") },
            extractYt = { _, stage -> createStagedRuntimeDir(stage, sampleYtAsset.version) },
            downloadEjs = { throw IOException("Transient EJS mirror 503") },
            extractEjs = { _, _ -> error("Should not extract failed EJS") }
        )
        assertTrue(YtDlpUpdater.isCompleteStagedWheelDir(stagedDir))
        stagedDir.deleteRecursively()
        Unit
    }

    @Test
    fun cancellation_duringStagingAndImmediatelyBeforeInstall_propagatesAndPreservesRuntime() = runBlocking {
        val runtimeRoot = File(tempDir, "cancel_stage_root").apply { mkdirs() }
        val activeDir = createStagedRuntimeDir(File(runtimeRoot, "active"), "2026.12.06")
        val installCalled = AtomicBoolean(false)

        // A) Cancellation during staging
        var stageCancelled = false
        try {
            YtDlpUpdater.stageWheelsWithCancellationSafety(
                runtimeRoot = runtimeRoot,
                wheelTempDir = File(tempDir, "cancel_stage_tmp"),
                stagingPrefix = "staging_stage_",
                ytAsset = sampleYtAsset,
                ejsAsset = null,
                downloadYt = { dest -> dest.writeText("ok") },
                extractYt = { _, _ -> throw CancellationException("Cancelled mid-extraction") },
                downloadEjs = {},
                extractEjs = { _, _ -> }
            )
        } catch (_: CancellationException) {
            stageCancelled = true
        }
        assertTrue(stageCancelled)
        assertTrue(runtimeRoot.listFiles()?.none { it.name.startsWith("staging_") } == true)

        // B) Cancellation immediately before installation (after staging finished)
        val preInstallDir = createStagedRuntimeDir(File(runtimeRoot, "staging_preinstall"), "2026.12.25")
        val gateReached = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            YtDlpUpdater.runSilentAutoUpdatePipeline(
                context = context,
                forceCheck = true,
                nowProvider = { 1_770_000_000_000L },
                evaluateGate = { AutoUpdateGateDecision.Allowed },
                readInstalledMetadataWithoutPython = {
                    PersistedRuntimeMetadata("2026.12.06", "0.9.0", true, 0L, "override_disk")
                },
                fetchYtDlpAsset = { sampleYtAsset },
                fetchEjsAsset = { null },
                downloadAndStageWithoutPython = { _, _ ->
                    gateReached.complete(Unit)
                    kotlinx.coroutines.delay(5_000L)
                    preInstallDir
                },
                installStagedRuntime = { _, _ ->
                    installCalled.set(true)
                    error("Must not install after cancellation")
                }
            )
        }
        withTimeout(5_000L) { gateReached.await() }
        job.cancel()
        withTimeout(5_000L) { job.join() }

        assertTrue(job.isCancelled)
        assertFalse(installCalled.get())
        assertEquals("2026.12.06", YtDlpRuntimePolicy.parsePythonVersionFile(File(activeDir, "yt_dlp/version.py")))
    }

    @Test
    fun cancellation_duringActivationAndDuringRollback_restoresPreviousWorkingRuntime() = runBlocking {
        val runtimeRoot = File(tempDir, "cancel_activation_root").apply { mkdirs() }
        val activeDir = createStagedRuntimeDir(File(runtimeRoot, "active"), "2026.12.06")
        val stagedDir = createStagedRuntimeDir(File(runtimeRoot, "staging_new"), "2026.12.25")

        val enteredReload = CompletableDeferred<Unit>()
        val rollbackReloadCount = AtomicInteger(0)

        // Cancel coroutine while activation reload is running -> NonCancellable rollback MUST complete
        // and restore previous working runtime 2026.12.06 even though parent job is cancelled!
        val job = launch(Dispatchers.Default) {
            YtDlpUpdater.applyStagedRuntimeTransaction(
                runtimeRoot = runtimeRoot,
                stagingDir = stagedDir,
                expectedVersion = "2026.12.25",
                reloadAndHealthCheck = {
                    val currentOnDisk = YtDlpRuntimePolicy.parsePythonVersionFile(File(activeDir, "yt_dlp/version.py"))
                    if (currentOnDisk == "2026.12.25") {
                        enteredReload.complete(Unit)
                        kotlinx.coroutines.delay(5_000L) // cancelled here during activation!
                        YtDlpEngineStatus(isInitialized = true, isAvailable = true, ytDlpVersion = "2026.12.25", isOverrideActive = true, healthCheckPassed = true)
                    } else {
                        // Rollback reload runs under NonCancellable even while parent job is cancelled
                        rollbackReloadCount.incrementAndGet()
                        kotlinx.coroutines.delay(25L) // verifies NonCancellable does not abort rollback
                        YtDlpEngineStatus(isInitialized = true, isAvailable = true, ytDlpVersion = currentOnDisk.orEmpty(), isOverrideActive = true, healthCheckPassed = true)
                    }
                }
            )
        }

        withTimeout(5_000L) { enteredReload.await() }
        job.cancel()
        withTimeout(5_000L) { job.join() }

        assertTrue("Activation job must complete as cancelled", job.isCancelled)
        assertEquals("Rollback reload must have executed to completion under NonCancellable", 1, rollbackReloadCount.get())
        assertTrue("Previous working active runtime must be restored", activeDir.isDirectory)
        assertEquals(
            "Previous working runtime 2026.12.06 must remain usable after activation/rollback cancellation",
            "2026.12.06",
            YtDlpRuntimePolicy.parsePythonVersionFile(File(activeDir, "yt_dlp/version.py"))
        )
    }

    @Test
    fun midDownloadNetworkTransition_abortsCleanlyAndCleansUpStaging() = runBlocking {
        val runtimeRoot = File(tempDir, "mid_dl_policy_root").apply { mkdirs() }
        val wheelTempDir = File(tempDir, "mid_dl_policy_tmp")
        val installCalled = AtomicBoolean(false)

        val result = YtDlpUpdater.runSilentAutoUpdatePipeline(
            context = context,
            nowProvider = { 1_770_000_000_000L },
            evaluateGate = { AutoUpdateGateDecision.Allowed },
            readInstalledMetadataWithoutPython = {
                PersistedRuntimeMetadata("2026.12.06", "0.9.0", false, 0L, "persisted_prefs")
            },
            fetchYtDlpAsset = { sampleYtAsset },
            fetchEjsAsset = { null },
            downloadAndStageWithoutPython = { yt, ejs ->
                YtDlpUpdater.stageWheelsWithCancellationSafety(
                    runtimeRoot = runtimeRoot,
                    wheelTempDir = wheelTempDir,
                    stagingPrefix = "staging_policy_",
                    ytAsset = yt,
                    ejsAsset = ejs,
                    downloadYt = {
                        throw YtDlpUpdater.PolicyDeniedDuringDownloadException(AutoUpdateDenyReason.METERED_NETWORK)
                    },
                    extractYt = { _, _ -> error("Should not extract") },
                    downloadEjs = {},
                    extractEjs = { _, _ -> }
                )
            },
            installStagedRuntime = { _, _ ->
                installCalled.set(true)
                error("Must not install after mid-download metered network transition")
            }
        )

        assertEquals(YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.METERED_NETWORK), result)
        assertFalse(installCalled.get())
        assertFalse(wheelTempDir.exists())
        assertTrue(runtimeRoot.listFiles()?.none { it.name.startsWith("staging_") } == true)
    }

    // -------------------------------------------------------------------------
    // 4. WORKMANAGER DEDUPLICATION, REPLACEMENT, CANCELLATION & RETRY
    // -------------------------------------------------------------------------

    @Test
    fun legacyDisabledPolicy_migratesToSilentUnmeteredUpdates() {
        context.getSharedPreferences("obsidian_ytdlp_prefs", Context.MODE_PRIVATE)
            .edit().putString("auto_update_policy", "disabled").commit()
        assertEquals(YtDlpAutoUpdatePolicy.UNMETERED_ONLY, YtDlpRuntimePolicy.getAutoUpdatePolicy(context))
    }

    @Test
    fun workManager_enforcesUnmeteredDefaultAnyNetworkDisabledNoDuplicatesAndBackoff() {
        assertEquals(YtDlpAutoUpdatePolicy.UNMETERED_ONLY, YtDlpRuntimePolicy.getAutoUpdatePolicy(context))
        val unmeteredRequest = YtDlpAutoUpdateWorker.buildPeriodicWorkRequest(YtDlpAutoUpdatePolicy.UNMETERED_ONLY)
        assertNotNull(unmeteredRequest)
        assertEquals(NetworkType.UNMETERED, unmeteredRequest!!.workSpec.constraints.requiredNetworkType)
        assertTrue(unmeteredRequest.workSpec.constraints.requiresBatteryNotLow())
        assertTrue(unmeteredRequest.workSpec.constraints.requiresStorageNotLow())
        assertEquals(BackoffPolicy.EXPONENTIAL, unmeteredRequest.workSpec.backoffPolicy)
        assertEquals(12L * 60L * 60L * 1000L, unmeteredRequest.workSpec.intervalDuration)

        val anyNetRequest = YtDlpAutoUpdateWorker.buildPeriodicWorkRequest(YtDlpAutoUpdatePolicy.ANY_NETWORK)
        assertNotNull(anyNetRequest)
        assertEquals(NetworkType.CONNECTED, anyNetRequest!!.workSpec.constraints.requiredNetworkType)

        assertNull(YtDlpAutoUpdateWorker.buildPeriodicWorkRequest(YtDlpAutoUpdatePolicy.DISABLED))

        val retryableFail = YtDlpUpdater.SilentAutoUpdateResult.Failed("timeout", isRetryable = true)
        assertEquals(
            ListenableWorker.Result.retry(),
            YtDlpAutoUpdateWorker.mapOutcomeToWorkResult(retryableFail, runAttemptCount = 0)
        )
        assertEquals(
            ListenableWorker.Result.failure(),
            YtDlpAutoUpdateWorker.mapOutcomeToWorkResult(retryableFail, runAttemptCount = YtDlpAutoUpdateWorker.MAX_RETRY_ATTEMPTS)
        )

        if (!WorkManager.isInitialized()) {
            val daemonExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "wm-test-daemon").apply { isDaemon = true }
            }
            WorkManager.initialize(
                context,
                Configuration.Builder()
                    .setExecutor(daemonExecutor)
                    .setTaskExecutor(daemonExecutor)
                    .build()
            )
        }
        val wm = WorkManager.getInstance(context)

        YtDlpAutoUpdateWorker.scheduleForPolicy(context, YtDlpAutoUpdatePolicy.UNMETERED_ONLY, replaceExisting = false)
        YtDlpAutoUpdateWorker.scheduleForPolicy(context, YtDlpAutoUpdatePolicy.UNMETERED_ONLY, replaceExisting = false)
        val afterUnmetered = wm.getWorkInfosForUniqueWork(YtDlpAutoUpdateWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
        assertEquals(1, afterUnmetered.size)
        assertEquals(WorkInfo.State.ENQUEUED, afterUnmetered.single().state)
        assertEquals(NetworkType.UNMETERED, afterUnmetered.single().constraints.requiredNetworkType)

        YtDlpRuntimePolicy.setAutoUpdatePolicy(context, YtDlpAutoUpdatePolicy.ANY_NETWORK)
        val afterAnyNet = wm.getWorkInfosForUniqueWork(YtDlpAutoUpdateWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
        assertEquals(1, afterAnyNet.size)
        assertEquals(NetworkType.CONNECTED, afterAnyNet.single().constraints.requiredNetworkType)

        YtDlpRuntimePolicy.setAutoUpdatePolicy(context, YtDlpAutoUpdatePolicy.DISABLED)
        val afterDisabled = wm.getWorkInfosForUniqueWork(YtDlpAutoUpdateWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
        assertTrue(afterDisabled.isEmpty() || afterDisabled.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun transientNetworkFailure_isClassifiedRetryableAndHidesUiError() = runBlocking {
        val result = YtDlpUpdater.runSilentAutoUpdatePipeline(
            context = context,
            nowProvider = { 1_770_000_000_000L },
            evaluateGate = { AutoUpdateGateDecision.Allowed },
            readInstalledMetadataWithoutPython = {
                PersistedRuntimeMetadata("2026.12.06", "0.9.0", false, 0L, "persisted_prefs")
            },
            fetchYtDlpAsset = { throw SocketTimeoutException("Simulated timeout") },
            fetchEjsAsset = { null },
            downloadAndStageWithoutPython = { _, _ -> error("Should not reach download") },
            installStagedRuntime = { _, _ -> error("Should not reach install") }
        )
        assertTrue(result is YtDlpUpdater.SilentAutoUpdateResult.Failed)
        assertTrue((result as YtDlpUpdater.SilentAutoUpdateResult.Failed).isRetryable)
        assertFalse(YtDlpUpdater.updateState.value is YtDlpUpdateState.Error)
    }

    // -------------------------------------------------------------------------
    // 5. BATTERY FAIL-CLOSED BEHAVIOUR (ALL 11 REQUIRED REGRESSION SCENARIOS)
    // -------------------------------------------------------------------------

    private fun batteryContext(provider: () -> Intent?): Context {
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
                if (receiver == null && filter?.hasAction(Intent.ACTION_BATTERY_CHANGED) == true) {
                    return provider()
                }
                return super.registerReceiver(receiver, filter)
            }
        }
    }

    @Test
    fun batteryPolicy_validLevelScaleAndPluggedStatus_allowsAutomaticUpdate() {
        val normalUnplugged = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 68)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        assertFalse(
            "68% unplugged with valid level, scale, and plugged extras must be treated as safe",
            YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { normalUnplugged })
        )

        val justAboveThreshold = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, YtDlpRuntimePolicy.LOW_BATTERY_THRESHOLD_PERCENT + 1)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        assertFalse(
            "Battery just above threshold with valid extras must be treated as safe",
            YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { justAboveThreshold })
        )

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { normalUnplugged })),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Allowed, gate)
    }

    @Test
    fun batteryPolicy_validBatteryWhileCharging_allowsAutomaticUpdate() {
        val chargingSources = listOf(
            BatteryManager.BATTERY_PLUGGED_AC,
            BatteryManager.BATTERY_PLUGGED_USB,
            BatteryManager.BATTERY_PLUGGED_WIRELESS
        )
        chargingSources.forEach { source ->
            val chargingAtLowLevel = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 12)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, source)
            }
            assertFalse(
                "Valid charging reading (source=$source) must be treated as safe",
                YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { chargingAtLowLevel })
            )
            val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
                profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { chargingAtLowLevel })),
                networkState = validatedUnmeteredWifi,
                isOfflineMode = false,
                isPlaybackActive = false
            )
            assertEquals(AutoUpdateGateDecision.Allowed, gate)
        }
    }

    @Test
    fun batteryPolicy_belowThreshold_blocksAutomaticUpdate() {
        val atThreshold = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, YtDlpRuntimePolicy.LOW_BATTERY_THRESHOLD_PERCENT)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        val belowThreshold = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 8)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        assertTrue(YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { atThreshold }))
        assertTrue(YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { belowThreshold }))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { belowThreshold })),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_missingBatteryLevel_failsClosed() {
        val missingLevel = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        val ctx = batteryContext { missingLevel }
        assertTrue("Missing EXTRA_LEVEL MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(ctx))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(ctx)),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_missingBatteryScale_failsClosed() {
        val missingScale = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 80)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        val ctx = batteryContext { missingScale }
        assertTrue("Missing EXTRA_SCALE MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(ctx))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(ctx)),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_missingPluggedStatusField_failsClosed() {
        // Level and scale look healthy (85%), but EXTRA_PLUGGED is absent -> MUST fail closed
        val missingPlugged = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 85)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
        }
        val ctx = batteryContext { missingPlugged }
        assertFalse(missingPlugged.hasExtra(BatteryManager.EXTRA_PLUGGED))
        assertTrue("Missing EXTRA_PLUGGED MUST fail closed instead of defaulting to unplugged", YtDlpRuntimePolicy.evaluateBatteryLow(ctx))

        val profile = YtDlpRuntimePolicy.evaluateDeviceProfile(ctx)
        assertTrue("Device profile must mark battery low when EXTRA_PLUGGED is missing", profile.isBatteryLow)
        assertFalse("Eager startup Python warm-up must skip when EXTRA_PLUGGED is missing", YtDlpRuntimePolicy.shouldEagerlyWarmPythonOnStartup(profile))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(ctx)),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_batteryInformationUnavailable_failsClosed() {
        // 1. Null sticky ACTION_BATTERY_CHANGED intent
        val nullBatteryCtx = batteryContext { null }
        assertTrue("Null battery intent MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(nullBatteryCtx))

        // 2. Sticky intent present with no extras at all
        val emptyBatteryCtx = batteryContext { Intent(Intent.ACTION_BATTERY_CHANGED) }
        assertTrue("Empty battery intent MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(emptyBatteryCtx))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(nullBatteryCtx)),
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_invalidBatteryLevel_failsClosed() {
        val invalidLevelIntents = listOf(
            // Negative level
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, -1)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Level exceeding scale (>100%)
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 125)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Non-integer level extra
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, "80")
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Plugged reported as AC, but level is invalid
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, -1)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
            }
        )
        invalidLevelIntents.forEachIndexed { idx, intent ->
            assertTrue("Invalid battery level intent #$idx MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { intent }))
        }
    }

    @Test
    fun batteryPolicy_invalidBatteryScaleAndPlugged_failsClosed() {
        val invalidScaleAndPluggedIntents = listOf(
            // Zero scale
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 50)
                putExtra(BatteryManager.EXTRA_SCALE, 0)
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Negative scale
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 50)
                putExtra(BatteryManager.EXTRA_SCALE, -100)
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Non-integer scale extra
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 50)
                putExtra(BatteryManager.EXTRA_SCALE, "100")
                putExtra(BatteryManager.EXTRA_PLUGGED, 0)
            },
            // Plugged reported as AC, but scale is invalid
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 50)
                putExtra(BatteryManager.EXTRA_SCALE, 0)
                putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
            },
            // Negative EXTRA_PLUGGED
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 80)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, -1)
            },
            // Non-integer EXTRA_PLUGGED
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 80)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_PLUGGED, "unplugged")
            }
        )
        invalidScaleAndPluggedIntents.forEachIndexed { idx, intent ->
            assertTrue(
                "Invalid battery scale/plugged intent #$idx MUST fail closed",
                YtDlpRuntimePolicy.evaluateBatteryLow(batteryContext { intent })
            )
        }
    }

    @Test
    fun batteryPolicy_androidApiFailure_failsClosed() {
        val throwingCtx = batteryContext { throw SecurityException("Simulated Android BatteryManager/Broadcast failure") }
        assertTrue("Android API exception MUST fail closed", YtDlpRuntimePolicy.evaluateBatteryLow(throwingCtx))

        val profile = YtDlpRuntimePolicy.evaluateDeviceProfile(throwingCtx)
        assertTrue("Device profile must record fail-closed battery status on API failure", profile.isBatteryLow)
        assertFalse("Eager startup Python warm-up must also be skipped when battery status fails", YtDlpRuntimePolicy.shouldEagerlyWarmPythonOnStartup(profile))

        val gate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
            policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
            profile = profile,
            networkState = validatedUnmeteredWifi,
            isOfflineMode = false,
            isPlaybackActive = false
        )
        assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), gate)
    }

    @Test
    fun batteryPolicy_manualUpdateRemainsUnblockedWhenAutomaticUpdatesBlocked() = runBlocking {
        // Both missing EXTRA_PLUGGED and Battery API failure MUST block automatic updates (fail-closed)
        val blockedContexts = listOf(
            batteryContext {
                Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                    putExtra(BatteryManager.EXTRA_LEVEL, 90)
                    putExtra(BatteryManager.EXTRA_SCALE, 100)
                    // Intentionally omit EXTRA_PLUGGED
                }
            },
            batteryContext { throw RuntimeException("Battery service unavailable") }
        )

        for (blockedCtx in blockedContexts) {
            val autoGate = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(
                policy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY,
                profile = normalProfile.copy(isBatteryLow = YtDlpRuntimePolicy.evaluateBatteryLow(blockedCtx)),
                networkState = validatedUnmeteredWifi,
                isOfflineMode = false,
                isPlaybackActive = false
            )
            assertEquals(AutoUpdateGateDecision.Denied(AutoUpdateDenyReason.BATTERY_LOW), autoGate)

            val autoResult = YtDlpUpdater.runSilentAutoUpdatePipeline(
                context = blockedCtx,
                evaluateGate = { autoGate },
                readInstalledMetadataWithoutPython = { error("Automatic pipeline must stop at gate") },
                fetchYtDlpAsset = { error("Automatic pipeline must not touch network") },
                fetchEjsAsset = { null },
                downloadAndStageWithoutPython = { _, _ -> error("Automatic pipeline must not download") },
                installStagedRuntime = { _, _ -> error("Automatic pipeline must not install") }
            )
            assertEquals(YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy(AutoUpdateDenyReason.BATTERY_LOW), autoResult)

            // Manual user-initiated check & install MUST remain unblocked on the exact same device state
            val manualCheckState = YtDlpUpdater.runManualCheckForUpdatesPipeline(
                context = blockedCtx,
                readInstalledMetadataWithoutPython = {
                    PersistedRuntimeMetadata("2026.12.06", "0.9.0", false, 0L, "bundled_build_config")
                },
                fetchLatestAsset = { sampleYtAsset }
            )
            assertTrue(
                "Manual update check must succeed even when automatic updates are blocked",
                manualCheckState is YtDlpUpdateState.UpdateAvailable && manualCheckState.latestVersion == sampleYtAsset.version
            )
        }

        val runtimeRoot = File(tempDir, "manual_unblocked_root").apply { mkdirs() }
        val stagedDir = YtDlpUpdater.stageWheelsWithCancellationSafety(
            runtimeRoot = runtimeRoot,
            wheelTempDir = File(tempDir, "manual_unblocked_tmp"),
            stagingPrefix = "staging_manual_",
            ytAsset = sampleYtAsset,
            ejsAsset = null,
            downloadYt = { dest -> dest.writeText("ok") },
            extractYt = { _, stage -> createStagedRuntimeDir(stage, sampleYtAsset.version) },
            downloadEjs = {},
            extractEjs = { _, _ -> }
        )
        val txOutcome = YtDlpUpdater.applyStagedRuntimeTransaction(
            runtimeRoot = runtimeRoot,
            stagingDir = stagedDir,
            expectedVersion = sampleYtAsset.version,
            reloadAndHealthCheck = {
                YtDlpEngineStatus(
                    isInitialized = true,
                    isAvailable = true,
                    ytDlpVersion = sampleYtAsset.version,
                    isOverrideActive = true,
                    healthCheckPassed = true
                )
            }
        )
        assertTrue("Manual transactional install must succeed even when automatic updates are blocked", txOutcome.committed)
        assertEquals(sampleYtAsset.version, txOutcome.finalStatus.ytDlpVersion)
        Unit
    }
}
