package com.anuj.obsidian

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.remote.FlacStreamBufferManager
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.ytdlp.AndroidJsBridge
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimeReadWriteGate
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class YtDlpStabilizationTest {

    private lateinit var context: Context
    private lateinit var testRootDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TempAudioCacheManager.resetForTesting()
        AndroidJsBridge.resetForTesting()
        testRootDir = File(context.cacheDir, "stabilization_test_${System.nanoTime()}").apply { mkdirs() }
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.deleteRecursively() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        TempAudioCacheManager.resetForTesting()
        AndroidJsBridge.resetForTesting()
        testRootDir.deleteRecursively()
        TempAudioCacheManager.getTempMusicDir(context).listFiles()?.forEach { it.deleteRecursively() }
        TempAudioCacheManager.getPlaybackStageDir(context).listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun createSyntheticRuntimePackage(dir: File, versionLabel: String) {
        val pkgDir = File(dir, "yt_dlp").apply { mkdirs() }
        File(pkgDir, "__init__.py").writeText("# yt_dlp $versionLabel\n__version__ = '$versionLabel'\n")
        File(pkgDir, "version.py").writeText("__version__ = '$versionLabel'\n")
        File(pkgDir, "YoutubeDL.py").writeText("class YoutubeDL:\n    pass\n")
    }

    private fun readSyntheticVersion(activeDir: File): String {
        val f = File(activeDir, "yt_dlp/version.py")
        return if (f.isFile) f.readText() else ""
    }

    private fun writeValidM4a(file: File, sizeBytes: Int = 36_000): File {
        file.parentFile?.mkdirs()
        val bytes = ByteArray(sizeBytes)
        // ISO BMFF ftyp header at offset 4
        bytes[0] = 0x00; bytes[1] = 0x00; bytes[2] = 0x00; bytes[3] = 0x18
        bytes[4] = 'f'.code.toByte(); bytes[5] = 't'.code.toByte(); bytes[6] = 'y'.code.toByte(); bytes[7] = 'p'.code.toByte()
        bytes[8] = 'M'.code.toByte(); bytes[9] = '4'.code.toByte(); bytes[10] = 'A'.code.toByte(); bytes[11] = ' '.code.toByte()
        file.writeBytes(bytes)
        return file
    }

    private fun writeValidAdtsAac(file: File, sizeBytes: Int = 36_000): File {
        file.parentFile?.mkdirs()
        val bytes = ByteArray(sizeBytes)
        // ADTS AAC sync word 0xFFF1, profile=LC(1), sampleRateIdx=4 (44.1kHz)
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xF1.toByte()
        bytes[2] = 0x50.toByte()
        bytes[3] = 0x80.toByte()
        file.writeBytes(bytes)
        return file
    }

    // -------------------------------------------------------------------------
    // 1. Transactional yt-dlp Runtime Updater (Commit, Rollback, Crash Recovery)
    // -------------------------------------------------------------------------

    @Test
    fun updaterTransaction_keepsBackupUntilHealthCheckPasses_thenCommitsAndDeletesBackup() = runBlocking {
        val runtimeRoot = File(testRootDir, "runtime_commit").apply { mkdirs() }
        val activeDir = File(runtimeRoot, "active")
        val backupDir = File(runtimeRoot, "backup_prev")
        val stagingDir = File(runtimeRoot, "staging_1001")

        createSyntheticRuntimePackage(activeDir, "2026.01.01")
        createSyntheticRuntimePackage(stagingDir, "2026.06.01")

        val backupExistedDuringReload = AtomicBoolean(false)
        val activeVersionDuringReload = StringBuilder()

        val outcome = YtDlpUpdater.applyStagedRuntimeTransaction(
            runtimeRoot = runtimeRoot,
            stagingDir = stagingDir,
            expectedVersion = "2026.06.01",
            requireOverrideActive = true
        ) {
            backupExistedDuringReload.set(backupDir.isDirectory && readSyntheticVersion(backupDir).contains("2026.01.01"))
            activeVersionDuringReload.append(readSyntheticVersion(activeDir))
            YtDlpEngineStatus(
                isInitialized = true,
                isAvailable = true,
                healthCheckPassed = true,
                ytDlpVersion = "2026.06.01",
                isOverrideActive = true
            )
        }

        assertTrue("Transaction must commit on healthy reload", outcome.committed)
        assertTrue("backup_prev MUST remain intact while reload/health-check is running", backupExistedDuringReload.get())
        assertTrue("active dir must contain staged version during reload", activeVersionDuringReload.toString().contains("2026.06.01"))
        assertTrue("Committed active dir must retain new version", readSyntheticVersion(activeDir).contains("2026.06.01"))
        assertFalse("backup_prev must be cleaned up ONLY AFTER commit succeeds", backupDir.exists())
        assertFalse("tx marker must be removed after commit", File(runtimeRoot, "update_tx_state.txt").exists())
    }

    @Test
    fun updaterTransaction_rollsBackToPreviousBackupWhenHealthCheckFails() = runBlocking {
        val runtimeRoot = File(testRootDir, "runtime_rollback_health").apply { mkdirs() }
        val activeDir = File(runtimeRoot, "active")
        val backupDir = File(runtimeRoot, "backup_prev")
        val stagingDir = File(runtimeRoot, "staging_1002")

        createSyntheticRuntimePackage(activeDir, "2026.01.01")
        createSyntheticRuntimePackage(stagingDir, "2026.06.99-broken")

        val reloadCalls = AtomicInteger(0)
        val outcome = YtDlpUpdater.applyStagedRuntimeTransaction(
            runtimeRoot = runtimeRoot,
            stagingDir = stagingDir,
            expectedVersion = "2026.06.99-broken",
            requireOverrideActive = true
        ) {
            val call = reloadCalls.incrementAndGet()
            if (call == 1) {
                // Simulate failed health check on new runtime
                YtDlpEngineStatus(
                    isInitialized = true,
                    isAvailable = true,
                    healthCheckPassed = false,
                    ytDlpVersion = "2026.06.99-broken",
                    isOverrideActive = true,
                    lastError = "YoutubeDL import failed"
                )
            } else {
                // Reload after rollback must see restored previous version
                assertTrue("Restored active dir must contain previous version", readSyntheticVersion(activeDir).contains("2026.01.01"))
                YtDlpEngineStatus(
                    isInitialized = true,
                    isAvailable = true,
                    healthCheckPassed = true,
                    ytDlpVersion = "2026.01.01",
                    isOverrideActive = true
                )
            }
        }

        assertFalse("Broken update must NOT commit", outcome.committed)
        assertTrue("Must roll back to backup_prev", outcome.rolledBackToBackup)
        assertEquals(2, reloadCalls.get())
        assertTrue("Previous working version must be restored in active", readSyntheticVersion(activeDir).contains("2026.01.01"))
        assertEquals("2026.01.01", outcome.finalStatus.ytDlpVersion)
        assertTrue(outcome.finalStatus.healthCheckPassed)
        assertFalse("backup_prev moved back to active", backupDir.exists())
        assertFalse("tx marker cleared after rollback", File(runtimeRoot, "update_tx_state.txt").exists())
    }

    @Test
    fun updaterTransaction_rollsBackCleanlyWhenReloadThrowsException() = runBlocking {
        val runtimeRoot = File(testRootDir, "runtime_rollback_exc").apply { mkdirs() }
        val activeDir = File(runtimeRoot, "active")
        val stagingDir = File(runtimeRoot, "staging_1003")

        createSyntheticRuntimePackage(activeDir, "2026.02.02")
        createSyntheticRuntimePackage(stagingDir, "2026.07.01-crash")

        val attempts = AtomicInteger(0)
        val outcome = YtDlpUpdater.applyStagedRuntimeTransaction(
            runtimeRoot = runtimeRoot,
            stagingDir = stagingDir,
            expectedVersion = "2026.07.01-crash"
        ) {
            if (attempts.incrementAndGet() == 1) {
                throw IllegalStateException("Simulated Python reload crash")
            }
            YtDlpEngineStatus(
                isInitialized = true,
                isAvailable = true,
                healthCheckPassed = true,
                ytDlpVersion = "2026.02.02",
                isOverrideActive = true
            )
        }

        assertFalse(outcome.committed)
        assertTrue(outcome.rolledBackToBackup)
        assertTrue(readSyntheticVersion(activeDir).contains("2026.02.02"))
        assertEquals(2, attempts.get())
    }

    @Test
    fun updaterCrashRecovery_restoresBackupWhenProcessKilledMidSwapAndCleansStaleStaging() {
        val runtimeRoot = File(testRootDir, "runtime_crash_recovery").apply { mkdirs() }
        val activeDir = File(runtimeRoot, "active")
        val backupDir = File(runtimeRoot, "backup_prev")
        val abandonedStaging = File(runtimeRoot, "staging_9999").apply { mkdirs() }
        File(abandonedStaging, "partial.py").writeText("# incomplete")

        // Simulate crash mid-swap: tx marker is SWAPPING, active is half-written, backup_prev is intact
        File(runtimeRoot, "update_tx_state.txt").writeText("SWAPPING")
        activeDir.mkdirs()
        File(activeDir, "corrupt.tmp").writeText("broken")
        createSyntheticRuntimePackage(backupDir, "2026.03.03")

        val recovered = YtDlpUpdater.recoverInterruptedUpdateInRoot(runtimeRoot)

        assertTrue("Crash recovery must restore backup_prev", recovered)
        assertTrue("active must hold restored working version", readSyntheticVersion(activeDir).contains("2026.03.03"))
        assertFalse("backup_prev moved into active", backupDir.exists())
        assertFalse("Abandoned staging dir must be removed", abandonedStaging.exists())
        assertFalse("tx marker must be cleaned up", File(runtimeRoot, "update_tx_state.txt").exists())
    }

    // -------------------------------------------------------------------------
    // 2. Runtime Read-Write Concurrency Gate (Parallel Readers + Exclusive Writer)
    // -------------------------------------------------------------------------

    @Test
    fun runtimeReadWriteGate_allowsConcurrentReaders_blocksWriterUntilDrain_andHandlesCancellation() = runBlocking {
        val gate = YtDlpRuntimeReadWriteGate()
        val bothReadersEntered = CompletableDeferred<Unit>()
        val releaseReaders = CompletableDeferred<Unit>()
        val readerEnteredCount = AtomicInteger(0)
        val writerEntered = AtomicBoolean(false)
        val lateReaderEntered = AtomicBoolean(false)

        val reader1 = launch(Dispatchers.Default) {
            gate.withSharedAccess {
                if (readerEnteredCount.incrementAndGet() == 2) bothReadersEntered.complete(Unit)
                releaseReaders.await()
            }
        }
        val reader2 = launch(Dispatchers.Default) {
            gate.withSharedAccess {
                if (readerEnteredCount.incrementAndGet() == 2) bothReadersEntered.complete(Unit)
                releaseReaders.await()
            }
        }

        // Both readers MUST hold shared access simultaneously (no unnecessary serialization)
        withTimeout(3_000L) { bothReadersEntered.await() }
        assertEquals(2, gate.activeReaderCountForTesting())

        val writerStartedWaiting = CompletableDeferred<Unit>()
        val releaseWriter = CompletableDeferred<Unit>()
        val writerJob = launch(Dispatchers.Default) {
            writerStartedWaiting.complete(Unit)
            gate.withExclusiveAccess {
                writerEntered.set(true)
                assertEquals("Zero readers allowed while writer holds exclusive lock", 0, gate.activeReaderCountForTesting())
                releaseWriter.await()
            }
        }
        writerStartedWaiting.await()
        delay(40)
        assertFalse("Writer must NOT enter while active readers are running", writerEntered.get())

        // A new reader arriving while a writer is queued must wait (writer-preferring)
        val lateReader = launch(Dispatchers.Default) {
            gate.withSharedAccess {
                lateReaderEntered.set(true)
            }
        }
        delay(40)
        assertFalse("Late reader must wait behind queued writer", lateReaderEntered.get())

        // Cancelled waiting writer must not deadlock or leak permits
        val cancelledWriter = launch(Dispatchers.Default) {
            gate.withExclusiveAccess {
                // never reached
            }
        }
        delay(20)
        cancelledWriter.cancel()
        cancelledWriter.join()

        // Release initial readers -> writer enters exclusively
        releaseReaders.complete(Unit)
        withTimeout(3_000L) {
            reader1.join()
            reader2.join()
            while (!writerEntered.get()) delay(5)
        }
        assertTrue(gate.isWriterActiveForTesting())
        assertFalse("Late reader must still wait until writer completes", lateReaderEntered.get())

        // Release writer -> late reader completes cleanly
        releaseWriter.complete(Unit)
        withTimeout(3_000L) {
            writerJob.join()
            lateReader.join()
        }
        assertTrue(lateReaderEntered.get())
        assertEquals(0, gate.activeReaderCountForTesting())
        assertFalse(gate.isWriterActiveForTesting())
    }

    // -------------------------------------------------------------------------
    // 3. API 24-25 Compatibility (AndroidJsBridge Graceful Fallback)
    // -------------------------------------------------------------------------

    @Test
    fun androidJsBridge_gracefullyFallsBackOnApi24AndApi25WithoutLoadingApi26Classes() {
        for (simulatedApi in listOf(Build.VERSION_CODES.N, Build.VERSION_CODES.N_MR1)) {
            AndroidJsBridge.resetForTesting(
                sdkIntOverride = { simulatedApi },
                unitTestOverride = { false }
            )
            AndroidJsBridge.init(context)
            assertFalse("API $simulatedApi must report JS sandbox unavailable", AndroidJsBridge.isAvailable())
            assertTrue(
                "Status message should clearly explain API $simulatedApi fallback",
                AndroidJsBridge.describeRuntimeStatus().contains("API $simulatedApi")
            )
            assertTrue(
                "Last error should explain API 26 requirement",
                AndroidJsBridge.getLastError().contains("API 26")
            )

            // Run off main thread to verify fallback path returns null safely without throwing
            val evalResult = runBlocking(Dispatchers.IO) {
                AndroidJsBridge.evalEjsScript("console.log('ok');")
            }
            assertNull("API $simulatedApi eval must return null for client fallback", evalResult)
        }
    }

    // -------------------------------------------------------------------------
    // 4. TempAudioCacheManager Age Thresholds, Active Protection & Probe Validation
    // -------------------------------------------------------------------------

    @Test
    fun tempAudioCacheCleanup_preservesFreshPartialFiles_andDeletesOnlyStaleUnprotectedArtifacts() {
        val nowMs = 1_700_000_000_000L
        val tempDir = TempAudioCacheManager.getTempMusicDir(context)
        val stageDir = TempAudioCacheManager.getPlaybackStageDir(context)

        val freshPart = File(tempDir, "trackA.m4a.part").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 60_000L) }
        val freshStaging = File(tempDir, "trackB.m4a.staging_123").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 10_000L) }
        val stalePart = File(tempDir, "oldTrack.m4a.part").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 20L * 60L * 1000L) }

        val freshStagePart = File(stageDir, "play_abc_1.part").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 30_000L) }
        val staleStagePart = File(stageDir, "play_old_1.part").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 30L * 60L * 1000L) }
        val protectedStaleStagePart = File(stageDir, "play_active_stem.part").apply { writeBytes(ByteArray(2048)); setLastModified(nowMs - 60L * 60L * 1000L) }

        TempAudioCacheManager.acquireActiveStageStem("play_active_stem")
        try {
            TempAudioCacheManager.cleanupAbandonedTempFiles(
                context = context,
                staleStageAgeMs = TempAudioCacheManager.DEFAULT_STALE_ARTIFACT_AGE_MS,
                nowMs = nowMs
            )

            assertTrue("Fresh .part in TempMusic must NOT be deleted", freshPart.exists())
            assertTrue("Fresh .staging in TempMusic must NOT be deleted", freshStaging.exists())
            assertFalse("Stale .part in TempMusic MUST be deleted", stalePart.exists())

            assertTrue("Fresh .part in playback stage must NOT be deleted", freshStagePart.exists())
            assertFalse("Stale unprotected .part in playback stage MUST be deleted", staleStagePart.exists())
            assertTrue("Protected active-stem file must NEVER be deleted even if old", protectedStaleStagePart.exists())

            // Also verify pruneIfNeeded does not delete fresh partial/in-progress staging files
            TempAudioCacheManager.pruneIfNeeded(
                context = context,
                maxBytes = 1024L,
                maxFiles = 1,
                stalePartialAgeMs = TempAudioCacheManager.DEFAULT_STALE_ARTIFACT_AGE_MS,
                nowMs = nowMs
            )
            assertTrue("pruneIfNeeded must NOT delete fresh .part file", freshPart.exists())
            assertTrue("pruneIfNeeded must NOT delete fresh .staging file", freshStaging.exists())
        } finally {
            TempAudioCacheManager.releaseActiveStageStem("play_active_stem")
        }
    }

    @Test
    fun tempAudioCacheValidation_doesNotTrustExtensionBlindly_andAcceptsValidUnknownExtension() {
        val tempDir = TempAudioCacheManager.getTempMusicDir(context)
        val cacheKey = TempAudioCacheManager.buildCacheKey(videoId = "abc12345678", qualityId = "high_320")

        // 1. Valid M4A bytes stored under an unknown extension (.dat) -> accepted via magic bytes & discoverable!
        val unknownExtValid = writeValidM4a(File(tempDir, "$cacheKey.dat"))
        assertTrue(
            "Valid audio container with unknown extension must be accepted via magic-byte probing",
            TempAudioCacheManager.validateCachedAudioFile(unknownExtValid)
        )
        val reused = TempAudioCacheManager.findReusableCachedFile(context, cacheKey)
        assertNotNull("findReusableCachedFile must discover valid cached file even with unknown extension", reused)
        assertEquals(unknownExtValid.name, reused?.name)

        // 2. Spoofed .m4a file containing HTML error page -> strictly rejected!
        val spoofedHtml = File(testRootDir, "spoofed.m4a").apply {
            writeText("<html><body>403 Forbidden</body></html>" + " ".repeat(32_000))
        }
        assertFalse("Spoofed HTML disguised as .m4a must be rejected", TempAudioCacheManager.validateCachedAudioFile(spoofedHtml))

        // 3. Unknown binary blob with unknown extension and no MMR audio track -> rejected!
        val randomBlob = File(testRootDir, "opaque.dat").apply {
            writeBytes(ByteArray(36_000) { 0x42 })
        }
        assertFalse("Unrecognized binary blob without probed audio track must be rejected", TempAudioCacheManager.validateCachedAudioFile(randomBlob))

        // 4. Unknown container magic bytes WITH verified MMR audio probe -> accepted!
        TempAudioCacheManager.mediaProbeOverrideForTesting = {
            TempAudioCacheManager.MediaProbeResult(probed = true, hasAudioTrack = true, durationSeconds = 185, mimeType = "audio/x-custom")
        }
        assertTrue(
            "Valid probed audio with unrecognized extension/header must be accepted",
            TempAudioCacheManager.validateCachedAudioFile(randomBlob, expectedDurationSec = 185)
        )
        TempAudioCacheManager.mediaProbeOverrideForTesting = null

        // 5. Valid raw ADTS AAC header recognized cleanly
        val adtsFile = writeValidAdtsAac(File(testRootDir, "stream.aac"))
        assertEquals(
            FlacStreamBufferManager.AudioContainerType.AAC,
            FlacStreamBufferManager.detectAudioContainerByMagicBytes(adtsFile)
        )
        assertTrue(TempAudioCacheManager.validateCachedAudioFile(adtsFile))
    }
}
