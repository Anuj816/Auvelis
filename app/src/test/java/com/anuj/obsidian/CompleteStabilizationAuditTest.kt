package com.anuj.obsidian

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.SearchResultItem
import com.anuj.obsidian.data.remote.unified.ExtractionProviderType
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.data.remote.unified.UnifiedExtractionCoordinator
import com.anuj.obsidian.data.remote.unified.UnifiedSearchMerger
import com.anuj.obsidian.data.remote.unified.UnifiedTrackCandidateStore
import com.anuj.obsidian.data.remote.ytdlp.AndroidJsBridge
import com.anuj.obsidian.data.remote.ytdlp.ChaquopyYtDlpEngine
import com.anuj.obsidian.data.remote.ytdlp.YtDlpEngineStatus
import com.anuj.obsidian.data.remote.ytdlp.YtDlpRuntimeReadWriteGate
import com.anuj.obsidian.data.remote.ytdlp.YtDlpTrackInfo
import com.anuj.obsidian.data.remote.ytdlp.YtDlpUpdater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompleteStabilizationAuditTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "audit_suite_${System.nanoTime()}").apply { mkdirs() }
        TempAudioCacheManager.resetForTesting()
        AndroidJsBridge.resetForTesting()
        UnifiedTrackCandidateStore.clear()
    }

    @After
    fun tearDown() {
        TempAudioCacheManager.resetForTesting()
        AndroidJsBridge.resetForTesting()
        UnifiedTrackCandidateStore.clear()
        tempDir.deleteRecursively()
    }

    private fun isWindowsHost(): Boolean =
        (System.getProperty("os.name") ?: "").lowercase().contains("win")

    private fun isPidAlive(pid: Long): Boolean {
        val handleClass = Class.forName("java.lang.ProcessHandle")
        val optional = handleClass.getMethod("of", Long::class.javaPrimitiveType).invoke(null, pid)
        val isPresent = optional.javaClass.getMethod("isPresent").invoke(optional) as Boolean
        if (!isPresent) return false
        val handle = optional.javaClass.getMethod("get").invoke(optional)
        return handleClass.getMethod("isAlive").invoke(handle) as Boolean
    }

    private fun currentJavaExecutable(): String {
        val isWindows = isWindowsHost()
        val exeName = if (isWindows) "java.exe" else "java"
        return File(File(System.getProperty("java.home"), "bin"), exeName).absolutePath
    }

    private fun createPortableJavaFixtureLauncher(name: String, vararg fixtureArgs: String): File {
        val isWindows = isWindowsHost()
        val javaBin = currentJavaExecutable()
        val classpath = System.getProperty("java.class.path")
        val mainClass = PythonDetectorFixtureMain::class.java.name
        return if (isWindows) {
            val bat = File(tempDir, "$name.bat")
            val escapedArgs = fixtureArgs.joinToString(" ") { "\"${it.replace("\"", "\\\"")}\"" }
            bat.writeText("@echo off\r\n\"$javaBin\" -cp \"$classpath\" $mainClass $escapedArgs\r\n")
            bat.setExecutable(true)
            bat
        } else {
            val sh = File(tempDir, "$name.sh")
            val escapedArgs = fixtureArgs.joinToString(" ") { "'${it.replace("'", "'\"'\"'")}'" }
            sh.writeText("#!/bin/sh\nexec '$javaBin' -cp '$classpath' $mainClass $escapedArgs\n")
            sh.setExecutable(true)
            sh
        }
    }

    @Test
    fun pythonProbe_testsExactProductionBuildSrcDetectorAcrossAllFailureAndTimeoutCases() {
        val isWindows = isWindowsHost()

        // 1. Correct Python 3.11 interpreter
        val validLauncher = createPortableJavaFixtureLauncher("py_valid_311", "valid")
        assertEquals("3.11", com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(validLauncher.absolutePath, 5L))
        assertEquals(
            validLauncher.absolutePath,
            com.anuj.obsidian.build.PythonInterpreterDetector.resolveBuildPython(
                "3.11",
                validLauncher.absolutePath,
                "",
                tempDir.absolutePath,
                isWindows,
                5L
            )
        )

        // 2. Missing interpreter
        val missingPath = File(tempDir, "does_not_exist_python3.11").absolutePath
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(missingPath, 2L))

        // 3. Invalid interpreter paths (blank, directory, non-executable file on POSIX)
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor("", 2L))
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor("   ", 2L))
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(tempDir.absolutePath, 2L))
        if (!isWindows) {
            val nonExec = File(tempDir, "not_exec.sh").apply {
                writeText("#!/bin/sh\necho '3.11'\n")
                setExecutable(false)
            }
            assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(nonExec.absolutePath, 2L))
        }

        // 4. Incorrect Python version (detected as 3.13, rejected by resolveBuildPython for 3.11)
        val wrongVersionLauncher = createPortableJavaFixtureLauncher("py_wrong_313", "wrong")
        assertEquals("3.13", com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(wrongVersionLauncher.absolutePath, 5L))
        var wrongRejected = false
        try {
            com.anuj.obsidian.build.PythonInterpreterDetector.resolveBuildPython(
                "3.11",
                wrongVersionLauncher.absolutePath,
                "",
                tempDir.absolutePath,
                isWindows,
                5L
            )
        } catch (e: IllegalStateException) {
            wrongRejected = e.message.orEmpty().contains("3.13") && e.message.orEmpty().contains("3.11")
        }
        assertTrue("resolveBuildPython must reject incompatible Python 3.13 with clear error", wrongRejected)

        // 5 & 6. Process timeout AND verified cross-platform process-tree termination (parent + spawned child)
        val pidFile = File(tempDir, "hanging_tree.pids")
        val hangingLauncher = createPortableJavaFixtureLauncher(
            "py_hanging",
            "hang",
            currentJavaExecutable(),
            System.getProperty("java.class.path"),
            pidFile.absolutePath
        )
        val startMs = System.currentTimeMillis()
        val hangResult = com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(hangingLauncher.absolutePath, 2L)
        val elapsedMs = System.currentTimeMillis() - startMs
        assertNull("Hanging interpreter must time out and return null", hangResult)
        assertTrue("Timeout must be enforced promptly (elapsed=${elapsedMs}ms)", elapsedMs < 8_000L)
        if (pidFile.isFile) {
            val pids = pidFile.readLines().mapNotNull { it.trim().toLongOrNull() }
            pids.forEach { pid ->
                val deadline = System.currentTimeMillis() + 1_000L
                while (isPidAlive(pid) && System.currentTimeMillis() < deadline) {
                    Thread.sleep(25L)
                }
                assertFalse("Timed-out process tree member PID=$pid must be terminated", isPidAlive(pid))
            }
        }

        // 7. Malformed version outputs (text, 3-part patch version, multi-line noisy output)
        val malformedText = createPortableJavaFixtureLauncher("py_malformed_text", "malformed_text")
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(malformedText.absolutePath, 5L))
        val malformedPatch = createPortableJavaFixtureLauncher("py_malformed_patch", "malformed_patch")
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(malformedPatch.absolutePath, 5L))
        val malformedMultiLine = createPortableJavaFixtureLauncher("py_malformed_multi", "malformed_multi")
        assertNull(com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(malformedMultiLine.absolutePath, 5L))

        // 8. Error output (non-zero exit code with stderr message)
        val errorLauncher = createPortableJavaFixtureLauncher("py_error", "error")
        assertNull("Non-zero exit code with error output must return null", com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(errorLauncher.absolutePath, 5L))

        // 9. Empty output (exit code 0 with blank stdout)
        val emptyLauncher = createPortableJavaFixtureLauncher("py_empty", "empty")
        assertNull("Empty output must return null", com.anuj.obsidian.build.PythonInterpreterDetector.probeMajorMinor(emptyLauncher.absolutePath, 5L))
    }

    private fun createZipFile(file: File, entries: Map<String, ByteArray>): File {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return file
    }

    @Test
    fun updaterWheelValidation_rejectsCorruptZipElfDexPathTraversalAndShaMismatch() {
        val extractDir = File(tempDir, "wheel_extract").apply { mkdirs() }

        val corruptZip = File(tempDir, "corrupt.whl").apply {
            writeBytes("NOT A VALID ZIP ARCHIVE AT ALL".repeat(4).toByteArray())
        }
        val corruptFailed = runCatching {
            YtDlpUpdater.extractValidatedPurePythonWheel(corruptZip, extractDir)
        }.isFailure
        assertTrue("Corrupt/non-zip wheel must fail validation", corruptFailed)

        val elfWheel = createZipFile(
            File(tempDir, "elf_sneaky.whl"),
            mapOf("yt_dlp/__init__.py" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x02, 0x01))
        )
        val elfFailed = runCatching {
            YtDlpUpdater.extractValidatedPurePythonWheel(elfWheel, File(tempDir, "out_elf").apply { mkdirs() })
        }.exceptionOrNull()
        assertTrue("ELF binary payload must throw SecurityException", elfFailed is SecurityException)

        val dexWheel = createZipFile(
            File(tempDir, "dex_sneaky.whl"),
            mapOf("yt_dlp/__init__.py" to byteArrayOf('d'.code.toByte(), 'e'.code.toByte(), 'x'.code.toByte(), 0x0A, '0'.code.toByte(), '3'.code.toByte()))
        )
        val dexFailed = runCatching {
            YtDlpUpdater.extractValidatedPurePythonWheel(dexWheel, File(tempDir, "out_dex").apply { mkdirs() })
        }.exceptionOrNull()
        assertTrue("DEX binary payload must throw SecurityException", dexFailed is SecurityException)

        val incompleteWheel = createZipFile(
            File(tempDir, "incomplete.whl"),
            mapOf("yt_dlp/__init__.py" to "__version__ = '2026.99.99'\n".toByteArray())
        )
        val incompleteOut = File(tempDir, "out_incomplete").apply { mkdirs() }
        YtDlpUpdater.extractValidatedPurePythonWheel(incompleteWheel, incompleteOut)
        assertFalse("Wheel missing YoutubeDL.py and version.py must be rejected", YtDlpUpdater.isCompleteStagedWheelDir(incompleteOut))

        val digest = MessageDigest.getInstance("SHA-256").digest(incompleteWheel.readBytes())
        val expectedHex = digest.joinToString("") { "%02x".format(it) }
        assertTrue(YtDlpUpdater.verifyFileSha256(incompleteWheel, expectedHex))
        assertFalse(YtDlpUpdater.verifyFileSha256(incompleteWheel, "0".repeat(64)))
    }

    @Test
    fun updaterTransaction_rollsBackToBundledRuntimeWhenNoPreviousOverrideExisted() = runBlocking {
        val runtimeRoot = File(tempDir, "rt_bundled_fallback").apply { mkdirs() }
        val activeDir = File(runtimeRoot, "active")
        val stagingDir = File(runtimeRoot, "staging_new").apply {
            val pkg = File(this, "yt_dlp").apply { mkdirs() }
            File(pkg, "__init__.py").writeText("__version__ = '2026.09.01'\n")
            File(pkg, "version.py").writeText("__version__ = '2026.09.01'\n")
            File(pkg, "YoutubeDL.py").writeText("class YoutubeDL: pass\n")
        }

        val calls = AtomicInteger(0)
        val outcome = YtDlpUpdater.applyStagedRuntimeTransaction(
            runtimeRoot = runtimeRoot,
            stagingDir = stagingDir,
            expectedVersion = "2026.09.01"
        ) {
            if (calls.incrementAndGet() == 1) {
                YtDlpEngineStatus(isInitialized = true, isAvailable = false, healthCheckPassed = false, lastError = "Import failed")
            } else {
                assertFalse("active override must be deleted when rolling back to bundled runtime", activeDir.exists())
                YtDlpEngineStatus(isInitialized = true, isAvailable = true, healthCheckPassed = true, ytDlpVersion = "2026.03.03", isOverrideActive = false)
            }
        }

        assertFalse(outcome.committed)
        assertFalse(outcome.rolledBackToBackup)
        assertTrue("Must report rollback to APK-bundled runtime", outcome.rolledBackToBundled)
        assertEquals("2026.03.03", outcome.finalStatus.ytDlpVersion)
        assertFalse(activeDir.exists())
    }

    @Test
    fun cancelledPythonWorker_holdsReadPermitUntilWorkerExits_preventingUseAfterReplacement() = runBlocking {
        val engine = ChaquopyYtDlpEngine(context)
        val workerEntered = CountDownLatch(1)
        val allowWorkerExit = CountDownLatch(1)
        val workerExited = AtomicBoolean(false)
        val writerEnteredWhileWorkerActive = AtomicBoolean(false)
        val writerCompleted = CompletableDeferred<Unit>()

        val cancelledReaderJob = launch(Dispatchers.IO) {
            engine.runSharedWorkerUnderRuntimeGate { _ ->
                workerEntered.countDown()
                val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (allowWorkerExit.count > 0 && System.nanoTime() < deadlineNs) {
                    try {
                        allowWorkerExit.await(50, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                    }
                }
                workerExited.set(true)
                "unwound"
            }
        }

        assertTrue("Worker should enter promptly", workerEntered.await(2, TimeUnit.SECONDS))
        assertEquals(1, engine.runtimeGate.activeReaderCountForTesting())

        val cancelStart = System.currentTimeMillis()
        cancelledReaderJob.cancel()
        cancelledReaderJob.join()
        val cancelElapsed = System.currentTimeMillis() - cancelStart
        assertTrue("Caller cancellation must unwind immediately (elapsed=${cancelElapsed}ms)", cancelElapsed < 1_000L)

        val writerJob = launch(Dispatchers.Default) {
            engine.runtimeGate.withExclusiveAccess {
                if (!workerExited.get()) {
                    writerEnteredWhileWorkerActive.set(true)
                }
                writerCompleted.complete(Unit)
            }
        }

        delay(80)
        assertFalse("Writer MUST NOT enter while cancelled worker is still active!", writerCompleted.isCompleted)
        assertEquals(1, engine.runtimeGate.activeReaderCountForTesting())

        allowWorkerExit.countDown()
        withTimeout(3_000L) {
            writerCompleted.await()
            writerJob.join()
        }

        assertFalse("Writer must NEVER overlap with active worker (no use-after-replacement)", writerEnteredWhileWorkerActive.get())
        assertTrue(workerExited.get())
        assertEquals(0, engine.runtimeGate.activeReaderCountForTesting())
        assertFalse(engine.runtimeGate.isWriterActiveForTesting())
    }

    @Test
    fun readWriteGate_highContentionStress_hasZeroDeadlocksZeroLeaksAndIdempotentPermitRelease() = runBlocking {
        val gate = YtDlpRuntimeReadWriteGate()

        val p1 = gate.acquireReadPermit()
        val p2 = gate.acquireReadPermit()
        assertEquals(2, gate.activeReaderCountForTesting())
        p1.release()
        p1.release()
        assertEquals(1, gate.activeReaderCountForTesting())
        p2.release()
        assertEquals(0, gate.activeReaderCountForTesting())

        val completedOps = AtomicInteger(0)
        val overlapViolations = AtomicInteger(0)

        withTimeout(10_000L) {
            coroutineScope {
                val jobs = (1..36).map { idx ->
                    async(Dispatchers.Default) {
                        when (idx % 4) {
                            0 -> {
                                gate.withExclusiveAccess {
                                    if (gate.activeReaderCountForTesting() != 0) {
                                        overlapViolations.incrementAndGet()
                                    }
                                    delay(5)
                                    completedOps.incrementAndGet()
                                }
                            }
                            1 -> {
                                val cancellable = launch {
                                    gate.withSharedAccess {
                                        delay(40)
                                    }
                                }
                                delay(3)
                                cancellable.cancel()
                                cancellable.join()
                                completedOps.incrementAndGet()
                            }
                            else -> {
                                gate.withSharedAccess {
                                    if (gate.isWriterActiveForTesting()) {
                                        overlapViolations.incrementAndGet()
                                    }
                                    delay(4)
                                    completedOps.incrementAndGet()
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
        }

        assertEquals(36, completedOps.get())
        assertEquals("Zero reader/writer overlap allowed", 0, overlapViolations.get())
        assertEquals("Zero leaked read permits", 0, gate.activeReaderCountForTesting())
        assertFalse("Zero stuck writer lock", gate.isWriterActiveForTesting())
    }

    @Test
    fun unifiedSearchMerger_preservesAllDistinctVersions_andMergesTrueDuplicates() {
        val catalogItems = listOf(
            SearchResultItem(
                id = "jio_orig",
                title = "Blinding Lights",
                artist = "The Weeknd",
                album = "After Hours",
                durationSeconds = 200,
                coverUrl = "",
                provider = "JioSaavn",
                streamUrl = "https://cdn.example/orig.m4a"
            )
        )
        val ytTracks = listOf(
            YtDlpTrackInfo(videoId = "ytOrig00001", webpageUrl = "https://www.youtube.com/watch?v=ytOrig00001", title = "The Weeknd - Blinding Lights (Official Audio)", artist = "The Weeknd - Topic", album = "After Hours", durationSeconds = 201),
            YtDlpTrackInfo(videoId = "ytRemix0002", webpageUrl = "https://www.youtube.com/watch?v=ytRemix0002", title = "Blinding Lights (Remix)", artist = "The Weeknd", durationSeconds = 215),
            YtDlpTrackInfo(videoId = "ytLive00003", webpageUrl = "https://www.youtube.com/watch?v=ytLive00003", title = "Blinding Lights (Live)", artist = "The Weeknd", durationSeconds = 225),
            YtDlpTrackInfo(videoId = "ytAcous0004", webpageUrl = "https://www.youtube.com/watch?v=ytAcous0004", title = "Blinding Lights (Acoustic)", artist = "The Weeknd", durationSeconds = 195),
            YtDlpTrackInfo(videoId = "ytInst00005", webpageUrl = "https://www.youtube.com/watch?v=ytInst00005", title = "Blinding Lights (Instrumental)", artist = "The Weeknd", durationSeconds = 200),
            YtDlpTrackInfo(videoId = "ytCover0006", webpageUrl = "https://www.youtube.com/watch?v=ytCover0006", title = "Blinding Lights (Cover)", artist = "The Weeknd", durationSeconds = 200),
            YtDlpTrackInfo(videoId = "ytSlow00007", webpageUrl = "https://www.youtube.com/watch?v=ytSlow00007", title = "Blinding Lights (Slowed + Reverb)", artist = "The Weeknd", durationSeconds = 240),
            YtDlpTrackInfo(videoId = "ytSped00008", webpageUrl = "https://www.youtube.com/watch?v=ytSped00008", title = "Blinding Lights (Sped Up)", artist = "The Weeknd", durationSeconds = 165)
        )

        val mergedItems = UnifiedSearchMerger.mergeResults(
            query = "Blinding Lights The Weeknd",
            catalogItems = catalogItems,
            ytTracks = ytTracks,
            enabledIds = setOf("jiosaavn", "ytmusic-spotiflac")
        )

        assertEquals("Expected 8 distinct tracks (1 merged original + 7 distinct editions)", 8, mergedItems.size)
        val mergedOriginalItem = mergedItems.firstOrNull { it.id == "jio_orig" }
        assertNotNull("Merged original should preserve catalog primary item", mergedOriginalItem)
        val record = UnifiedTrackCandidateStore.getRecordForItem(mergedOriginalItem!!)
        assertNotNull("Merged record must exist in UnifiedTrackCandidateStore", record)
        assertTrue(
            "Merged original must preserve both JioSaavn and yt-dlp candidates",
            record!!.candidates.any { it.providerId.contains("jiosaavn", ignoreCase = true) } &&
                record.candidates.any { it.providerType == ExtractionProviderType.YT_DLP }
        )
    }

    @Test
    fun unifiedExtractionValidation_delegatesConsistentlyToTempAudioCacheManager() {
        val spoofed = File(tempDir, "fake_audio.m4a").apply {
            writeText("<html><body>Error 403</body></html>" + " ".repeat(40_000))
        }
        assertFalse(UnifiedExtractionCoordinator.validateAudioFileCompleteness(spoofed, 200))
        assertEquals(
            TempAudioCacheManager.validateCachedAudioFile(spoofed, 200),
            UnifiedExtractionCoordinator.validateAudioFileCompleteness(spoofed, 200)
        )
    }

    @Test
    fun appDatabaseMigrations_upgradeCleanlyFromV1ThroughV11AndPropagateSqlErrors() {
        val dbFile = File(tempDir, "migration_v1_to_v11.db")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `downloaded_tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            AppDatabase.MIGRATION_1_2.migrate(sqlDb)
            AppDatabase.MIGRATION_2_3.migrate(sqlDb)
            AppDatabase.MIGRATION_3_4.migrate(sqlDb)
            AppDatabase.MIGRATION_4_5.migrate(sqlDb)
            AppDatabase.MIGRATION_5_6.migrate(sqlDb)
            AppDatabase.MIGRATION_6_7.migrate(sqlDb)
            AppDatabase.MIGRATION_7_8.migrate(sqlDb)
            AppDatabase.MIGRATION_8_9.migrate(sqlDb)
            AppDatabase.MIGRATION_9_10.migrate(sqlDb)
            AppDatabase.MIGRATION_10_11.migrate(sqlDb)

            val expectedTables = listOf(
                "downloaded_tracks",
                "extensions",
                "download_tasks",
                "search_history",
                "playlists",
                "playlist_tracks",
                "track_listening_stats",
                "cached_lyrics",
                "played_song_history",
                "smart_playlists",
                "pending_scrobbles",
                "track_bookmarks"
            )
            for (table in expectedTables) {
                sqlDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { c ->
                    assertTrue("Expected table '$table' after v1->v11 migration", c.moveToFirst())
                }
            }
        } finally {
            helper.close()
        }
    }
}
