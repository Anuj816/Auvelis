@file:Suppress("DEPRECATION")
package com.anuj.obsidian

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.local.ExtensionDao
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.ExtensionRegistryEntry
import com.anuj.obsidian.data.model.PlaybackSessionSnapshot
import com.anuj.obsidian.data.remote.ExtensionRegistryService
import com.anuj.obsidian.data.repository.ExtensionRepository
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.data.model.ObsidianDspState
import com.anuj.obsidian.ui.dsp.ObsidianPcmDspAudioProcessor
import com.anuj.obsidian.ui.player.ObsidianPlaybackTileService
import com.anuj.obsidian.ui.viewmodel.ExtensionRegistryCoordinator
import com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.ui.visualizer.VisualizationState
import com.anuj.obsidian.ui.visualizer.VisualizerSnapshot
import com.anuj.obsidian.util.BluetoothAudioCodecManager
import com.anuj.obsidian.util.runCatchingCancellable
import com.anuj.obsidian.util.safeLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FinalAuditRegressionTest {

    private class TrackingExtensionDao(
        initialItems: List<ExtensionItem> = emptyList()
    ) : ExtensionDao {
        private val itemsMap = linkedMapOf<String, ExtensionItem>().apply {
            initialItems.forEach { put(it.id, it) }
        }
        private val stateFlow = MutableStateFlow(itemsMap.values.toList())
        val insertSingleCalls = AtomicInteger(0)
        val insertBatchCalls = AtomicInteger(0)
        val updateSingleCalls = AtomicInteger(0)
        val updateBatchCalls = AtomicInteger(0)
        val emissionCount = AtomicInteger(0)
        var failWithCancellation: Boolean = false

        private fun emit() {
            emissionCount.incrementAndGet()
            stateFlow.value = itemsMap.values.toList()
        }

        override fun getAllExtensions(): Flow<List<ExtensionItem>> = stateFlow

        override suspend fun getAllExtensionsDirect(): List<ExtensionItem> {
            if (failWithCancellation) throw CancellationException("Simulated DAO cancellation")
            return itemsMap.values.toList()
        }

        override fun getEnabledExtensions(): Flow<List<ExtensionItem>> =
            stateFlow.map { list -> list.filter { it.isEnabled } }

        override suspend fun getEnabledExtensionsDirect(): List<ExtensionItem> =
            itemsMap.values.filter { it.isEnabled }

        override suspend fun getExtensionById(id: String): ExtensionItem? = itemsMap[id]

        override suspend fun insertExtension(extension: ExtensionItem) {
            insertSingleCalls.incrementAndGet()
            itemsMap[extension.id] = extension
            emit()
        }

        override suspend fun insertAll(extensions: List<ExtensionItem>) {
            insertBatchCalls.incrementAndGet()
            extensions.forEach { itemsMap[it.id] = it }
            emit()
        }

        override suspend fun insertExtensions(extensions: List<ExtensionItem>) {
            insertBatchCalls.incrementAndGet()
            extensions.forEach { itemsMap[it.id] = it }
            emit()
        }

        override suspend fun updateExtension(extension: ExtensionItem) {
            updateSingleCalls.incrementAndGet()
            itemsMap[extension.id] = extension
            emit()
        }

        override suspend fun updateExtensions(extensions: List<ExtensionItem>) {
            updateBatchCalls.incrementAndGet()
            extensions.forEach { itemsMap[it.id] = it }
            emit()
        }

        override suspend fun deleteExtension(extension: ExtensionItem) {
            itemsMap.remove(extension.id)
            emit()
        }

        override suspend fun setExtensionEnabled(id: String, enabled: Boolean) {
            itemsMap[id]?.let {
                itemsMap[id] = it.copy(isEnabled = enabled)
                emit()
            }
        }

        override suspend fun pruneExtensions(allowedIds: List<String>) {
            val allowed = allowedIds.toSet()
            val removed = itemsMap.entries.removeIf { it.value.isOfficial && it.key !in allowed }
            if (removed) emit()
        }
    }

    private fun sampleEntry(
        id: String = "jiosaavn",
        version: String = "2.1.0",
        description: String = "Lossless catalog"
    ) = ExtensionRegistryEntry(
        id = id,
        name = "JioSaavn",
        displayName = "JioSaavn",
        version = version,
        minAppVersion = "2.0.0",
        author = "Obsidian",
        description = description,
        downloadUrl = "https://example.com/$id.sflx",
        sha256 = "abc123",
        iconUrl = "https://example.com/$id.png",
        category = "Music",
        tags = listOf("Lossless", "Search")
    )

    private fun sampleTrack(id: Long = 101L, title: String = "Valid Master"): DownloadedTrack =
        DownloadedTrack(
            id = id,
            title = title,
            artist = "Test Artist",
            album = "Test Album",
            durationSeconds = 240,
            format = "FLAC",
            bitDepth = "24-bit",
            sampleRate = "96 kHz",
            bitrateKbps = 2800,
            albumArtUrl = "",
            localFilePath = "/music/$id.flac",
            fileSizeMb = 45.0f
        )

    @Test
    fun `registry sync fetches remote registry exactly once without duplicate calls`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val dao = TrackingExtensionDao()
            val repository = ObsidianRepository(
                context = context,
                trackDao = db.trackDao(),
                extensionDao = dao,
                downloadDao = db.downloadDao(),
                searchHistoryDao = db.searchHistoryDao(),
                playlistDao = db.playlistDao(),
                listeningStatsDao = db.listeningStatsDao(),
                cachedLyricDao = db.cachedLyricDao(),
                scope = testScope,
                playedSongHistoryDao = db.playedSongHistoryDao()
            )
            val extRepo = ExtensionRepository(dao)

            val fetchCount = AtomicInteger(0)
            val entries = listOf(sampleEntry("jiosaavn"), sampleEntry("deezer", version = "1.4.0"))
            val isSyncing = MutableStateFlow(false)
            val registryEntriesFlow = MutableStateFlow<List<ExtensionRegistryEntry>>(emptyList())
            val coordinator = ExtensionRegistryCoordinator(
                repository = repository,
                scope = testScope,
                settingsFlow = MutableStateFlow(AppSettings(offlineMode = false)),
                allExtensionsFlow = MutableStateFlow(emptyList()),
                isUpdatingExtensions = MutableStateFlow(false),
                registryEntries = registryEntriesFlow,
                isSyncingRegistry = isSyncing,
                registrySyncError = MutableStateFlow(null),
                customRepos = MutableStateFlow(emptySet()),
                fetchRegistry = { _, _ ->
                    fetchCount.incrementAndGet()
                    com.anuj.obsidian.data.remote.RegistryFetchResult(
                        entries = entries,
                        errorMessage = null
                    )
                },
                syncEntriesToStore = { fetched -> extRepo.syncRegistryEntries(fetched) },
                isNetworkAvailableProvider = { true }
            )

            coordinator.syncRegistry(forceRefresh = true)
            // Wait for IO sync coroutine completion
            val deadline = System.currentTimeMillis() + 3000L
            while ((isSyncing.value || registryEntriesFlow.value.isEmpty()) && System.currentTimeMillis() < deadline) {
                delay(10L)
            }

            assertEquals("syncRegistry must fetch remote registry exactly once", 1, fetchCount.get())
            assertEquals(2, registryEntriesFlow.value.size)
            assertEquals(2, dao.getAllExtensionsDirect().size)
        } finally {
            testScope.cancel()
            db.close()
        }
    }

    @Test
    fun `unchanged extension metadata performs zero Room writes and preserves disabled state`() = runBlocking {
        val dao = TrackingExtensionDao()
        val repo = ExtensionRepository(dao)

        val entries = listOf(
            sampleEntry(id = "jiosaavn", version = "2.1.0", description = "Initial"),
            sampleEntry(id = "tidal-web", version = "3.0.0", description = "Tidal Hi-Res")
        )

        // First sync inserts both
        val firstCount = repo.syncRegistryEntries(entries)
        assertEquals(2, firstCount)
        assertEquals(1, dao.insertBatchCalls.get())
        assertEquals(0, dao.updateBatchCalls.get())
        val emissionsAfterInsert = dao.emissionCount.get()

        // Second sync with identical metadata must perform ZERO writes and ZERO Flow emissions
        val secondCount = repo.syncRegistryEntries(entries)
        assertEquals(0, secondCount)
        assertEquals(1, dao.insertBatchCalls.get())
        assertEquals(0, dao.updateSingleCalls.get())
        assertEquals(0, dao.updateBatchCalls.get())
        assertEquals(
            "Unchanged metadata must not trigger unnecessary Room Flow emissions",
            emissionsAfterInsert,
            dao.emissionCount.get()
        )

        // Disable an extension and sync an updated version -> must preserve isEnabled = false
        dao.setExtensionEnabled("tidal-web", false)
        val updatedEntries = listOf(
            entries[0],
            sampleEntry(id = "tidal-web", version = "3.1.0", description = "Updated metadata")
        )
        val thirdCount = repo.syncRegistryEntries(updatedEntries)
        assertEquals(1, thirdCount)
        assertEquals(1, dao.updateBatchCalls.get())
        val tidal = dao.getExtensionById("tidal-web")
        assertNotNull(tidal)
        assertEquals("3.1.0", tidal!!.version)
        assertFalse("Registry metadata sync must not silently re-enable disabled extensions", tidal.isEnabled)
    }

    @Test
    fun `playback snapshot persistence conflates rapid updates off main thread and preserves final position`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            File(context.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME).delete()
            File(context.filesDir, SettingsRepository.SNAPSHOT_BACKUP_FILE_NAME).delete()
            File(context.filesDir, SettingsRepository.SNAPSHOT_TMP_FILE_NAME).delete()

            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)
            val diskWrites = AtomicInteger(0)
            val originalHook: (File, File, ByteArray) -> Boolean = { tmp, target, bytes ->
                diskWrites.incrementAndGet()
                // Add slight I/O latency so intermediate rapid snapshots coalesce in the single-flight slot
                Thread.sleep(15L)
                tmp.writeBytes(bytes)
                tmp.renameTo(target)
            }
            settingsRepo.snapshotWriteHookForTesting = originalHook

            val track = sampleTrack(id = 77L, title = "Conflation Track")
            for (i in 1..20) {
                val snap = PlaybackSessionSnapshot(
                    currentTrack = track,
                    positionSec = i.toFloat(),
                    contextTracks = listOf(track),
                    contextPosition = 0,
                    isShuffle = false,
                    repeatMode = 0,
                    speed = 1.0f
                )
                settingsRepo.savePlaybackSessionSnapshot(snap, urgent = (i == 20))
            }

            settingsRepo.awaitPendingSnapshotWrites()

            val restored = settingsRepo.restorePlaybackSessionSnapshot()
            assertNotNull("Final snapshot must be recoverable", restored)
            assertEquals("Latest playback position must be preserved", 20.0f, restored!!.positionSec, 0.001f)
            assertTrue(
                "Rapid burst of 20 updates should coalesce (writes=${diskWrites.get()})",
                diskWrites.get() < 20
            )
            assertFalse(
                "Temporary staging file should not remain after commit",
                File(context.filesDir, SettingsRepository.SNAPSHOT_TMP_FILE_NAME).exists()
            )
        } finally {
            repoScope.cancel()
            db.close()
        }
    }

    @Test
    fun `snapshot recovery preserves previous valid snapshot after failed write and primary corruption`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val primaryFile = File(context.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME)
            val backupFile = File(context.filesDir, SettingsRepository.SNAPSHOT_BACKUP_FILE_NAME)
            val tmpFile = File(context.filesDir, SettingsRepository.SNAPSHOT_TMP_FILE_NAME)
            primaryFile.delete()
            backupFile.delete()
            tmpFile.delete()

            val settingsRepo = SettingsRepository(context, db.trackDao(), repoScope)

            // 1. Persist initial valid snapshot A
            val trackA = sampleTrack(id = 501L, title = "Snapshot A")
            val snapA = PlaybackSessionSnapshot(
                currentTrack = trackA,
                positionSec = 42.5f,
                contextTracks = listOf(trackA),
                contextPosition = 0
            )
            settingsRepo.savePlaybackSessionSnapshotSync(snapA)
            assertTrue(primaryFile.exists())
            assertTrue(backupFile.exists())

            // 2. Simulate mid-write IOException while attempting to write snapshot B
            val trackB = sampleTrack(id = 502L, title = "Snapshot B Corrupt Write")
            val snapB = PlaybackSessionSnapshot(
                currentTrack = trackB,
                positionSec = 99.0f,
                contextTracks = listOf(trackB),
                contextPosition = 0
            )
            settingsRepo.snapshotWriteHookForTesting = { tmp, _, _ ->
                tmp.writeText("{truncated_partial_json")
                throw IOException("Simulated ENOSPC failure before rename")
            }
            settingsRepo.savePlaybackSessionSnapshotSync(snapB)
            settingsRepo.snapshotWriteHookForTesting = null

            // Primary snapshot A must NEVER have been deleted or corrupted; tmp must be cleaned up
            assertFalse("Failed tmp file should be cleaned up", tmpFile.exists())
            val afterFailedWrite = settingsRepo.restorePlaybackSessionSnapshot()
            assertNotNull(afterFailedWrite)
            assertEquals("Snapshot A", afterFailedWrite!!.currentTrack?.title)
            assertEquals(42.5f, afterFailedWrite.positionSec, 0.001f)

            // 3. Simulate external primary file corruption -> must recover cleanly from backup mirror
            primaryFile.writeText("{corrupted_json_bytes", Charsets.UTF_8)
            val recoveredFromBackup = settingsRepo.restorePlaybackSessionSnapshot()
            assertNotNull("Backup mirror must recover when primary is corrupted", recoveredFromBackup)
            assertEquals("Snapshot A", recoveredFromBackup!!.currentTrack?.title)
            assertEquals(42.5f, recoveredFromBackup.positionSec, 0.001f)
        } finally {
            repoScope.cancel()
            db.close()
        }
    }

    @Test
    fun `concurrent visualizer snapshot reads never observe torn arrays or mismatched scalars`() {
        val stopFlag = AtomicBoolean(false)
        val tearFailure = AtomicReference<String?>(null)
        val engineReads = AtomicInteger(0)
        val bufferReads = AtomicInteger(0)
        val startLatch = CountDownLatch(1)
        val readersDone = CountDownLatch(2)

        // Seed initial coherent frame
        AudioAnalysisEngine.publishSyntheticStateForTesting(fillValue = 0.25f, timestamp = 1L)

        val readersStarted = CountDownLatch(2)

        val engineReader = Thread {
            val scratch = VisualizationState.createScratch()
            readersStarted.countDown()
            startLatch.await(2, TimeUnit.SECONDS)
            while (!stopFlag.get() && tearFailure.get() == null) {
                if (AudioAnalysisEngine.readVisualizationStateInto(scratch)) {
                    engineReads.incrementAndGet()
                    val expected = scratch.normalizedBins[0]
                    val expectedWave = expected * 2f - 1f
                    // Verify first/last bins, peakBins, waveform, and frequencyBands belong to the SAME frame
                    for (i in scratch.normalizedBins.indices) {
                        if (abs(scratch.normalizedBins[i] - expected) > 1e-4f ||
                            abs(scratch.peakBins[i] - expected) > 1e-4f
                        ) {
                            tearFailure.compareAndSet(
                                null,
                                "Torn AudioAnalysisEngine bins at idx=$i: expected=$expected bin=${scratch.normalizedBins[i]} peak=${scratch.peakBins[i]}"
                            )
                            break
                        }
                    }
                    if (tearFailure.get() == null) {
                        for (i in scratch.waveform.indices) {
                            if (abs(scratch.waveform[i] - expectedWave) > 1e-4f) {
                                tearFailure.compareAndSet(
                                    null,
                                    "Torn AudioAnalysisEngine waveform at idx=$i: expected=$expectedWave got=${scratch.waveform[i]}"
                                )
                                break
                            }
                        }
                    }
                    if (tearFailure.get() == null &&
                        (abs(scratch.bass - expected) > 1e-4f ||
                            abs(scratch.mid - expected) > 1e-4f ||
                            abs(scratch.treble - expected) > 1e-4f ||
                            abs(scratch.beatPulse - expected) > 1e-4f)
                    ) {
                        tearFailure.compareAndSet(
                            null,
                            "Torn AudioAnalysisEngine scalars: expected=$expected bass=${scratch.bass} mid=${scratch.mid} treble=${scratch.treble} beat=${scratch.beatPulse}"
                        )
                    }
                }
            }
            readersDone.countDown()
        }

        val bufferReader = Thread {
            val scratch = VisualizerSnapshot.createScratch()
            readersStarted.countDown()
            startLatch.await(2, TimeUnit.SECONDS)
            while (!stopFlag.get() && tearFailure.get() == null) {
                if (HardwareVisualizerBuffer.readSnapshotInto(scratch)) {
                    bufferReads.incrementAndGet()
                    val expected = scratch.fftMagnitudes[0]
                    val expectedWave = expected * 2f - 1f
                    for (i in scratch.fftMagnitudes.indices) {
                        if (abs(scratch.fftMagnitudes[i] - expected) > 1e-4f) {
                            tearFailure.compareAndSet(
                                null,
                                "Torn HardwareVisualizerBuffer fft at idx=$i: expected=$expected got=${scratch.fftMagnitudes[i]}"
                            )
                            break
                        }
                    }
                    if (tearFailure.get() == null) {
                        for (i in scratch.waveform.indices) {
                            if (abs(scratch.waveform[i] - expectedWave) > 1e-4f) {
                                tearFailure.compareAndSet(
                                    null,
                                    "Torn HardwareVisualizerBuffer waveform at idx=$i: expected=$expectedWave got=${scratch.waveform[i]}"
                                )
                                break
                            }
                        }
                    }
                    if (tearFailure.get() == null &&
                        (abs(scratch.bassEnergy - expected) > 1e-4f ||
                            abs(scratch.midEnergy - expected) > 1e-4f ||
                            abs(scratch.trebleEnergy - expected) > 1e-4f ||
                            abs(scratch.beatPulse - expected) > 1e-4f)
                    ) {
                        tearFailure.compareAndSet(
                            null,
                            "Torn HardwareVisualizerBuffer scalars: expected=$expected bass=${scratch.bassEnergy} mid=${scratch.midEnergy} treble=${scratch.trebleEnergy}"
                        )
                    }
                }
            }
            readersDone.countDown()
        }

        engineReader.start()
        bufferReader.start()
        assertTrue("Reader threads should enter wait state", readersStarted.await(2, TimeUnit.SECONDS))
        startLatch.countDown()

        try {
            val levels = floatArrayOf(0.1f, 0.25f, 0.4f, 0.55f, 0.7f, 0.85f, 0.95f)
            for (frame in 1..4000) {
                if (tearFailure.get() != null) break
                AudioAnalysisEngine.publishSyntheticStateForTesting(
                    fillValue = levels[frame % levels.size],
                    timestamp = frame.toLong(),
                    state = AudioPlaybackState.PLAYING
                )
                if (frame % 64 == 0) Thread.yield()
            }
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (tearFailure.get() == null &&
                (engineReads.get() == 0 || bufferReads.get() == 0) &&
                System.nanoTime() < deadlineNs
            ) {
                Thread.yield()
            }

            stopFlag.set(true)
            assertTrue("Reader threads should finish promptly", readersDone.await(5, TimeUnit.SECONDS))
            val failure = tearFailure.get()
            assertTrue(failure ?: "ok", failure == null)
            assertTrue("Expected concurrent AudioAnalysisEngine reads > 0", engineReads.get() > 0)
            assertTrue("Expected concurrent HardwareVisualizerBuffer reads > 0", bufferReads.get() > 0)
        } finally {
            stopFlag.set(true)
            HardwareVisualizerBuffer.resetSnapshotForTesting()
        }
    }

    @Test
    fun `PCM processor skips visualizer ingestion when visualizers are inactive and preserves bit-exact bypass`() {
        // Ensure visualizer consumers are completely inactive
        assertFalse("Test requires no active visualizer consumers", AudioAnalysisEngine.shouldProcessAudioPcm())
        assertFalse("Test requires no active raw PCM consumers", HardwareVisualizerBuffer.hasActiveRawPcmConsumer)

        val processor = ObsidianPcmDspAudioProcessor()
        val format = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush()

        val frameCount = 512
        val inputBytes = ByteArray(frameCount * 4)
        val inputBuf = ByteBuffer.wrap(inputBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frameCount) {
            val l = ((f * 97) % 20000 - 10000).toShort()
            val r = (((f * 131) + 500) % 20000 - 10000).toShort()
            inputBuf.putShort(l)
            inputBuf.putShort(r)
        }
        inputBuf.flip()

        // 1. Neutral bypass with inactive visualizers: bit-exact output AND zero visualizer PCM ingestion
        processor.updateState(ObsidianDspState(isMasterEnabled = false))
        val seqBeforeBypass = AudioAnalysisEngine.getPcmWriteSequenceForTesting()
        val rawBeforeBypass = HardwareVisualizerBuffer.getPcmFrameSequenceForTesting()

        processor.queueInput(inputBuf)
        val outBypass = processor.output
        val actualBypassBytes = ByteArray(outBypass.remaining())
        outBypass.get(actualBypassBytes)

        assertArrayEquals("Neutral bypass must be bit-exact", inputBytes, actualBypassBytes)
        assertEquals(
            "Inactive visualizer must receive zero PCM in neutral bypass",
            seqBeforeBypass,
            AudioAnalysisEngine.getPcmWriteSequenceForTesting()
        )
        assertEquals(
            "Inactive raw PCM consumer must receive zero frames in neutral bypass",
            rawBeforeBypass,
            HardwareVisualizerBuffer.getPcmFrameSequenceForTesting()
        )

        // 2. Active DSP with inactive visualizers: DSP modifies audio, still zero visualizer PCM ingestion
        processor.updateState(ObsidianDspState(isMasterEnabled = true, preampGainDb = 6.0f))
        inputBuf.rewind()
        val seqBeforeActiveDsp = AudioAnalysisEngine.getPcmWriteSequenceForTesting()
        processor.queueInput(inputBuf)
        val outDsp = processor.output
        val actualDspBytes = ByteArray(outDsp.remaining())
        outDsp.get(actualDspBytes)

        assertFalse("Active DSP preamp should modify PCM samples", inputBytes.contentEquals(actualDspBytes))
        assertEquals(
            "Inactive visualizer must receive zero PCM even during active DSP",
            seqBeforeActiveDsp,
            AudioAnalysisEngine.getPcmWriteSequenceForTesting()
        )

        // 3. Demand-driven activation: acquiring visualizer consumer enables direct zero-copy PCM tap
        AudioAnalysisEngine.acquireVisualizerConsumer()
        try {
            inputBuf.rewind()
            val seqBeforeActiveVis = AudioAnalysisEngine.getPcmWriteSequenceForTesting()
            processor.queueInput(inputBuf)
            val drained = processor.output
            drained.position(drained.limit())
            assertTrue(
                "Active visualizer consumer must receive PCM samples",
                AudioAnalysisEngine.getPcmWriteSequenceForTesting() > seqBeforeActiveVis
            )
        } finally {
            AudioAnalysisEngine.releaseVisualizerConsumer()
            processor.reset()
        }
    }

    @Test
    fun `coroutine cancellation propagates through runCatchingCancellable, safeLaunch, and repositories`() = runBlocking {
        // 1. runCatchingCancellable rethrows CancellationException
        var rethrown = false
        try {
            runCatchingCancellable {
                throw CancellationException("Must propagate")
            }
            fail("runCatchingCancellable must not swallow CancellationException")
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue(rethrown)

        // Non-cancellation exceptions still return Result.failure
        val nonCancel = runCatchingCancellable {
            throw IllegalStateException("Expected failure")
        }
        assertTrue(nonCancel.isFailure)
        assertTrue(nonCancel.exceptionOrNull() is IllegalStateException)

        // 2. safeLaunch propagates cancellation cleanly
        val started = CountDownLatch(1)
        val parentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val childJob = parentScope.safeLaunch("CancellationTest") {
            started.countDown()
            delay(10_000L)
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        childJob.cancel()
        childJob.join()
        assertTrue("Cancelled safeLaunch job must report isCancelled", childJob.isCancelled)
        parentScope.cancel()

        // 3. ExtensionRepository.syncRegistryEntries propagates CancellationException
        val cancellingDao = TrackingExtensionDao().apply { failWithCancellation = true }
        val extRepo = ExtensionRepository(cancellingDao)
        var repoCancelled = false
        try {
            extRepo.syncRegistryEntries(listOf(sampleEntry()))
            fail("ExtensionRepository.syncRegistryEntries must propagate CancellationException")
        } catch (_: CancellationException) {
            repoCancelled = true
        }
        assertTrue(repoCancelled)
    }

    @Test
    fun `ObsidianPlaybackTileService detects saved resume session across prefs and snapshot files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("obsidian_audio_prefs", Context.MODE_PRIVATE)
        val snapFile = File(context.filesDir, SettingsRepository.SNAPSHOT_FILE_NAME)
        val bakFile = File(context.filesDir, SettingsRepository.SNAPSHOT_BACKUP_FILE_NAME)

        prefs.edit().clear().commit()
        snapFile.delete()
        bakFile.delete()

        assertFalse("Clean state must report no saved resume session", ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Positive library track ID
        prefs.edit().putLong("lastPlayedTrackId", 42L).commit()
        assertTrue(ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Negative pseudo-ID (streamed track)
        prefs.edit().putLong("lastPlayedTrackId", -1042L).commit()
        assertTrue(ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Track JSON only
        prefs.edit().clear().putString("lastPlayedTrackJson", """{"title":"Test"}""").commit()
        assertTrue(ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Snapshot file only
        prefs.edit().clear().commit()
        snapFile.writeText("""{"positionSec":12.0}""")
        assertTrue(ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Backup snapshot mirror only
        snapFile.delete()
        bakFile.writeText("""{"positionSec":15.0}""")
        assertTrue(ObsidianPlaybackTileService.hasSavedResumeSession(context))

        // Clean up
        bakFile.delete()
        prefs.edit().clear().commit()
        assertFalse(ObsidianPlaybackTileService.hasSavedResumeSession(context))
    }

    @Test
    fun `BluetoothAudioCodecManager initializes idempotently and cleans up safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BluetoothAudioCodecManager.cleanup()
        BluetoothAudioCodecManager.initialize(context)
        BluetoothAudioCodecManager.initialize(context)
        BluetoothAudioCodecManager.refreshStatus()
        BluetoothAudioCodecManager.cleanup()
        BluetoothAudioCodecManager.refreshStatus()
        assertFalse(BluetoothAudioCodecManager.bluetoothAudioInfo.value.isConnected)
    }
}
