package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.audio.fingerprint.IdentifiedTrackMetadata
import com.anuj.obsidian.audio.fingerprint.LibraryMetadataEnricher
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.ExtensionRegistryEntry
import com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry
import com.anuj.obsidian.data.model.ProgressiveSession
import com.anuj.obsidian.data.model.ProgressiveSessionState
import com.anuj.obsidian.data.remote.ExtensionRegistryService
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.repository.DynamicDownloadConcurrencyGate
import com.anuj.obsidian.data.repository.ExtensionRepository
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.LyricsRepository
import com.anuj.obsidian.data.repository.ObsidianBackupManager
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.player.MediaNotificationManager
import com.anuj.obsidian.ui.player.ObsidianPlaybackService
import com.anuj.obsidian.ui.visualizer.AudioPlaybackState
import com.anuj.obsidian.ui.visualizer.HardwareVisualizerBuffer
import com.anuj.obsidian.ui.visualizer.VisualizationState
import com.anuj.obsidian.ui.visualizer.VisualizerSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteFullException
import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.anuj.obsidian.ui.player.PlaybackServiceSessionCallback
import com.anuj.obsidian.ui.visualizer.ProjectMNative
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompleteDefectRepairRegressionTest {

    @After
    fun tearDown() {
        ExtensionRegistryService.resetForTesting()
        ObsidianBackupManager.atomicTempWriterForTesting = null
        ProjectMNative.resetSessionsForTesting()
    }

    private fun createInMemoryDb(context: Context): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    // -------------------------------------------------------------------------
    // 1. Provider enable/disable behavior & uninstall state + sync preservation
    // -------------------------------------------------------------------------
    @Test
    fun test01_extensionToggleUninstallAndSyncPreservation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            val dao = db.extensionDao()
            val repo = ExtensionRepository(dao)

            val jiosaavn = ExtensionItem(
                id = "jiosaavn",
                name = "JioSaavn",
                displayName = "JioSaavn",
                version = "2.0.0",
                author = "Obsidian",
                description = "Audio",
                repoUrl = "https://example.com/jio",
                isEnabled = true,
                isInstalled = true,
                capabilities = "Search, Stream",
                sourceProvider = "JioSaavn"
            )
            val deezer = jiosaavn.copy(
                id = "deezer",
                name = "Deezer",
                displayName = "Deezer",
                sourceProvider = "Deezer"
            )
            dao.insertExtensions(listOf(jiosaavn, deezer))

            // Toggle OFF should actually disable the provider
            assertTrue(repo.toggleExtension(jiosaavn))
            assertFalse(dao.getExtensionById("jiosaavn")!!.isEnabled)
            assertTrue(dao.getExtensionById("jiosaavn")!!.isInstalled)
            assertEquals(setOf("deezer"), dao.getEnabledExtensionsDirect().map { it.id }.toSet())

            // Uninstall should update both isInstalled=false and isEnabled=false
            assertTrue(repo.uninstallExtension(deezer))
            val uninstalledDeezer = dao.getExtensionById("deezer")!!
            assertFalse(uninstalledDeezer.isInstalled)
            assertFalse(uninstalledDeezer.isEnabled)
            assertTrue(dao.getEnabledExtensionsDirect().isEmpty())

            // Registry sync with metadata update must NEVER re-enable disabled or uninstalled providers
            val syncedCount = repo.syncRegistryEntries(
                listOf(
                    ExtensionRegistryEntry(
                        id = "jiosaavn",
                        name = "JioSaavn",
                        displayName = "JioSaavn",
                        version = "2.1.0",
                        author = "Obsidian",
                        description = "Updated description",
                        downloadUrl = "https://example.com/jio-2.1",
                        sha256 = "abc"
                    ),
                    ExtensionRegistryEntry(
                        id = "deezer",
                        name = "Deezer",
                        displayName = "Deezer",
                        version = "2.1.0",
                        author = "Obsidian",
                        description = "Updated deezer",
                        downloadUrl = "https://example.com/dz-2.1",
                        sha256 = "def"
                    )
                )
            )
            assertEquals(2, syncedCount)
            val jioAfterSync = dao.getExtensionById("jiosaavn")!!
            val dzAfterSync = dao.getExtensionById("deezer")!!
            assertEquals("2.1.0", jioAfterSync.version)
            assertFalse("Disabled provider must remain disabled after registry sync", jioAfterSync.isEnabled)
            assertFalse("Uninstalled provider must remain uninstalled after registry sync", dzAfterSync.isInstalled)
            assertFalse("Uninstalled provider must remain disabled after registry sync", dzAfterSync.isEnabled)

            // Re-syncing identical entries must perform 0 updates
            val secondSync = repo.syncRegistryEntries(
                listOf(
                    ExtensionRegistryEntry(
                        id = "jiosaavn",
                        name = "JioSaavn",
                        displayName = "JioSaavn",
                        version = "2.1.0",
                        author = "Obsidian",
                        description = "Updated description",
                        downloadUrl = "https://example.com/jio-2.1",
                        sha256 = "abc"
                    )
                )
            )
            assertEquals(0, secondSync)

            // Re-toggling JioSaavn back ON re-enables it
            assertTrue(repo.toggleExtension(jioAfterSync))
            assertTrue(dao.getExtensionById("jiosaavn")!!.isEnabled)
            assertTrue(dao.getExtensionById("jiosaavn")!!.isInstalled)
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Single-provider selection & MusicApiService effective provider rules
    // -------------------------------------------------------------------------
    @Test
    fun test02_singleProviderSelectionAndResolutionRules() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            val dao = db.extensionDao()
            val repo = ExtensionRepository(dao)

            val providers = listOf("jiosaavn", "deezer", "soundcloud", "spotify-web").map { id ->
                ExtensionItem(
                    id = id,
                    name = id,
                    displayName = id,
                    version = "1.0.0",
                    author = "Obsidian",
                    description = id,
                    repoUrl = "",
                    isEnabled = true,
                    isInstalled = true,
                    capabilities = "Search",
                    sourceProvider = id
                )
            }
            dao.insertExtensions(providers)

            // Blank providerId must be a safe no-op
            assertFalse(repo.setOnlyProviderEnabled(""))

            // Select only soundcloud
            assertTrue(repo.setOnlyProviderEnabled("soundcloud"))
            val enabledIds = dao.getEnabledExtensionsDirect().map { it.id }.toSet()
            assertEquals(setOf("soundcloud"), enabledIds)

            // Calling again with same provider is a no-op (no spurious DB writes)
            assertFalse(repo.setOnlyProviderEnabled("soundcloud"))

            // Verify MusicApiService effective provider resolution rules
            assertEquals(
                setOf("soundcloud"),
                MusicApiService.resolveEffectiveEnabledProviders(
                    totalExtensionsInDb = 4,
                    enabledInDb = enabledIds,
                    singleProviderMode = true,
                    preferredProviderId = "soundcloud"
                )
            )
            // Single-provider mode with disabled preferred provider must return empty (not silently fallback to defaults)
            assertTrue(
                MusicApiService.resolveEffectiveEnabledProviders(
                    totalExtensionsInDb = 4,
                    enabledInDb = setOf("jiosaavn"),
                    singleProviderMode = true,
                    preferredProviderId = "soundcloud"
                ).isEmpty()
            )
            // Normal mode with user explicitly disabling all providers returns empty
            assertTrue(
                MusicApiService.resolveEffectiveEnabledProviders(
                    totalExtensionsInDb = 4,
                    enabledInDb = emptySet(),
                    singleProviderMode = false,
                    preferredProviderId = ""
                ).isEmpty()
            )
            // Unseeded DB (total=0) falls back to built-in defaults
            assertTrue(
                MusicApiService.resolveEffectiveEnabledProviders(
                    totalExtensionsInDb = 0,
                    enabledInDb = emptySet(),
                    singleProviderMode = false,
                    preferredProviderId = ""
                ).contains("jiosaavn")
            )
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Registry cache separation, normalization, invalidation & failed refresh preservation
    // -------------------------------------------------------------------------
    @Test
    fun test03_registryCacheSeparationNormalizationAndFailurePreservation() = runBlocking {
        ExtensionRegistryService.resetForTesting()
        val nowMs = AtomicLong(1_000_000L)
        ExtensionRegistryService.clockForTesting = { nowMs.get() }

        val fetchCountsByUrl = HashMap<String, AtomicInteger>()
        val failNext = AtomicBoolean(false)

        ExtensionRegistryService.urlFetcherForTesting = { url ->
            fetchCountsByUrl.getOrPut(url) { AtomicInteger(0) }.incrementAndGet()
            if (failNext.get()) {
                Result.failure(IOException("Simulated offline error"))
            } else when {
                url.contains("repo-a.example.com") -> Result.success(
                    """{"extensions":[{"id":"ext-a","name":"Ext A","version":"1.0.0"}]}"""
                )
                url.contains("repo-b.example.com") -> Result.success(
                    """{"extensions":[{"id":"ext-b","name":"Ext B","version":"2.0.0"}]}"""
                )
                else -> Result.success(
                    """{"extensions":[{"id":"primary-ext","name":"Primary","version":"1.0.0"}]}"""
                )
            }
        }

        // URL normalization: different casing / default port / trailing slash map to the same cache key
        val key1 = ExtensionRegistryService.buildCacheKey(listOf("HTTPS://REPO-A.example.com:443/registry.json/"))
        val key2 = ExtensionRegistryService.buildCacheKey(listOf("https://repo-a.example.com/registry.json"))
        assertEquals(key1, key2)

        // Fetch config A and config B -> independent caches
        val resA = ExtensionRegistryService.fetchRegistryWithResult(listOf("https://repo-a.example.com/registry.json"))
        val resB = ExtensionRegistryService.fetchRegistryWithResult(listOf("https://repo-b.example.com/registry.json"))
        assertTrue(resA.entries.any { it.id == "ext-a" })
        assertFalse(resA.entries.any { it.id == "ext-b" })
        assertTrue(resB.entries.any { it.id == "ext-b" })
        assertFalse(resB.entries.any { it.id == "ext-a" })

        val primaryFetchesAfterInit = fetchCountsByUrl[ExtensionRegistryService.PRIMARY_REGISTRY_URL]?.get() ?: 0
        // Re-fetching config A with equivalent unnormalized URL hits cache (0 new network calls)
        val resACached = ExtensionRegistryService.fetchRegistryWithResult(listOf("  HTTPS://REPO-A.example.com:443/registry.json/ "))
        assertEquals(resA.entries, resACached.entries)
        assertEquals(primaryFetchesAfterInit, fetchCountsByUrl[ExtensionRegistryService.PRIMARY_REGISTRY_URL]?.get() ?: 0)

        // Force-refresh failure preserves previously valid cached entries instead of replacing with fallback
        failNext.set(true)
        val resAFailedRefresh = ExtensionRegistryService.fetchRegistryWithResult(
            customRepoUrls = listOf("https://repo-a.example.com/registry.json"),
            forceRefresh = true
        )
        assertNotNull(resAFailedRefresh.errorMessage)
        assertTrue("Previous valid cache for config A must be preserved on failed refresh", resAFailedRefresh.entries.any { it.id == "ext-a" })

        // Cache invalidation forces subsequent non-force fetch to hit network again
        failNext.set(false)
        ExtensionRegistryService.invalidateCache(listOf("https://repo-a.example.com/registry.json"))
        val beforeCount = fetchCountsByUrl["https://repo-a.example.com/registry.json"]?.get() ?: 0
        ExtensionRegistryService.fetchRegistryWithResult(listOf("https://repo-a.example.com/registry.json"), forceRefresh = false)
        assertEquals(beforeCount + 1, fetchCountsByUrl["https://repo-a.example.com/registry.json"]?.get() ?: 0)
    }

    // -------------------------------------------------------------------------
    // 4. Concurrent registry fetching single-flight deduplication + cancellation
    // -------------------------------------------------------------------------
    @Test
    fun test04_concurrentRegistrySingleFlightAndCancellation() = runBlocking {
        ExtensionRegistryService.resetForTesting()
        val networkHits = AtomicInteger(0)
        val releaseGate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()

        ExtensionRegistryService.urlFetcherForTesting = { url ->
            if (url == ExtensionRegistryService.PRIMARY_REGISTRY_URL) {
                networkHits.incrementAndGet()
                started.complete(Unit)
                releaseGate.await()
                Result.success("""{"extensions":[{"id":"shared-ext","name":"Shared","version":"3.0.0"}]}""")
            } else {
                Result.success("""{"extensions":[]}""")
            }
        }

        // Launch 5 concurrent callers + 1 waiter that cancels mid-flight
        val waiterToCancel = async(Dispatchers.Default) {
            ExtensionRegistryService.fetchRegistryWithResult(emptyList(), forceRefresh = false)
        }
        val survivors = List(4) {
            async(Dispatchers.Default) {
                ExtensionRegistryService.fetchRegistryWithResult(emptyList(), forceRefresh = false)
            }
        }

        started.await()
        delay(30)
        waiterToCancel.cancel()
        var cancelledProperly = false
        try {
            waiterToCancel.await()
        } catch (_: CancellationException) {
            cancelledProperly = true
        }
        assertTrue("Cancelled waiter must receive CancellationException", cancelledProperly)

        // Unblock network call — surviving callers must all receive the single fetched result
        releaseGate.complete(Unit)
        val results = withTimeout(5_000L) { survivors.awaitAll() }
        assertEquals(1, networkHits.get())
        results.forEach { res ->
            assertEquals(1, res.entries.size)
            assertEquals("shared-ext", res.entries.first().id)
        }
    }

    // -------------------------------------------------------------------------
    // 5. DynamicDownloadConcurrencyGate stress test & atomic ProgressiveSession
    // -------------------------------------------------------------------------
    @Test
    fun test05_downloadConcurrencyGateStressFairnessAndProgressiveAtomicity() = runBlocking {
        // Part A: Strict FIFO fairness + limit increase waking queued waiters
        val limit = AtomicInteger(1)
        val gate = DynamicDownloadConcurrencyGate { limit.get() }
        val order = Collections.synchronizedList(mutableListOf<Int>())

        gate.acquire() // slot 1 held
        val releaseWorkers = CompletableDeferred<Unit>()
        val w1 = launch(Dispatchers.Default) {
            gate.acquire()
            order.add(1)
            releaseWorkers.await()
            gate.release()
        }
        while (gate.waiterCountForTesting() < 1) delay(2)
        val w2 = launch(Dispatchers.Default) {
            gate.acquire()
            order.add(2)
            releaseWorkers.await()
            gate.release()
        }
        while (gate.waiterCountForTesting() < 2) delay(2)
        val w3 = launch(Dispatchers.Default) {
            gate.acquire()
            order.add(3)
            releaseWorkers.await()
            gate.release()
        }
        while (gate.waiterCountForTesting() < 3) delay(2)

        // Step 1: Increase limit 1 -> 2 while w1, w2, w3 are queued; onLimitChanged() must wake ONLY w1 (strict FIFO)
        limit.set(2)
        gate.onLimitChanged()
        withTimeout(3_000L) {
            while (order.size < 1) delay(2)
        }
        assertEquals(listOf(1), order.toList())
        assertEquals(2, gate.waiterCountForTesting())

        // Step 2: Increase limit 2 -> 3 while w2, w3 are queued; onLimitChanged() must wake ONLY w2 next
        limit.set(3)
        gate.onLimitChanged()
        withTimeout(3_000L) {
            while (order.size < 2) delay(2)
        }
        assertEquals(listOf(1, 2), order.toList())
        assertEquals(1, gate.waiterCountForTesting())

        // Step 3: Release initial slot -> w3 wakes last, then release all held worker slots
        withTimeout(3_000L) {
            gate.release()
            while (order.size < 3) delay(2)
            releaseWorkers.complete(Unit)
            w1.join()
            w2.join()
            w3.join()
        }
        assertEquals(listOf(1, 2, 3), order.toList())
        assertEquals(0, gate.activeCountForTesting())
        assertEquals(0, gate.waiterCountForTesting())

        // Part B: Cancellation racing with release + limit shrinkage while active + simultaneous releases
        limit.set(3)
        val maxObservedActive = AtomicInteger(0)
        val currentInCritical = AtomicInteger(0)
        val jobs = (0 until 40).map { idx ->
            launch(Dispatchers.Default) {
                try {
                    gate.acquire()
                    try {
                        val activeNow = currentInCritical.incrementAndGet()
                        maxObservedActive.accumulateAndGet(activeNow, ::maxOf)
                        if (idx == 5) {
                            // Shrink limit while downloads are active
                            limit.set(1)
                        } else if (idx == 20) {
                            limit.set(4)
                            gate.onLimitChanged()
                        }
                        delay(5)
                    } finally {
                        currentInCritical.decrementAndGet()
                        gate.release()
                    }
                } catch (_: CancellationException) {
                    // Expected for intentionally cancelled jobs
                }
            }
        }
        delay(10)
        // Cancel every 4th job mid-wait or mid-flight to hammer cancel-vs-release handoff
        for (i in jobs.indices step 4) {
            jobs[i].cancel()
        }
        withTimeout(10_000L) {
            jobs.forEach { it.join() }
        }
        assertEquals("No active slots may be leaked after stress cancellation", 0, gate.activeCountForTesting())
        assertEquals("No permanently suspended waiters may remain", 0, gate.waiterCountForTesting())

        // Part C: ProgressiveDownloadSessionRegistry atomic updateSession under contention
        val sessionId = 999_4242L
        val dummyFile = File.createTempFile("prog_test", ".flac")
        try {
            ProgressiveDownloadSessionRegistry.registerSession(
                ProgressiveSession(
                    trackId = sessionId,
                    title = "Atom",
                    artist = "Tester",
                    sourceStreamUrl = "https://example.com/a.flac",
                    tempFile = dummyFile,
                    downloadedBytes = 0L,
                    expectedTotalBytes = 1000L,
                    state = ProgressiveSessionState.DOWNLOADING
                )
            )
            val updaters = List(20) {
                launch(Dispatchers.Default) {
                    repeat(50) {
                        ProgressiveDownloadSessionRegistry.updateSession(sessionId) { s ->
                            s.copy(downloadedBytes = s.downloadedBytes + 1L)
                        }
                    }
                }
            }
            updaters.forEach { it.join() }
            assertEquals(1000L, ProgressiveDownloadSessionRegistry.getSession(sessionId)?.downloadedBytes)
        } finally {
            ProgressiveDownloadSessionRegistry.removeSession(sessionId)
            dummyFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Lyrics per-track single-flight retrieval, companion LRC priority & non-caching of failures
    // -------------------------------------------------------------------------
    @Test
    fun test06_lyricsSingleFlightCompanionPriorityAndFailureNotCached() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        val tempDir = File(context.cacheDir, "lyrics_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val settings = MutableStateFlow(AppSettings(offlineMode = false, embedLyrics = false, generateLrcFile = false))
            val onlineCalls = AtomicInteger(0)
            val trackAGate = CompletableDeferred<Unit>()
            val trackAStarted = CompletableDeferred<Unit>()
            val failTrackC = AtomicBoolean(true)

            val repo = LyricsRepository(
                context = context,
                trackDao = db.trackDao(),
                cachedLyricDao = db.cachedLyricDao(),
                settingsStateFlow = settings,
                onlineLyricsFetcher = { title, _, _, _ ->
                    onlineCalls.incrementAndGet()
                    when (title) {
                        "Track A" -> {
                            trackAStarted.complete(Unit)
                            trackAGate.await()
                            "[00:01.00] Hello Track A"
                        }
                        "Track B" -> "[00:02.00] Fast Track B"
                        "Track C" -> if (failTrackC.get()) "" else "[00:03.00] Recovered Track C"
                        else -> ""
                    }
                },
                isNetworkAvailableProvider = { true }
            )

            val trackA = DownloadedTrack(id = 0, title = "Track A", artist = "Artist 1", album = "Album 1", localFilePath = "", durationSeconds = 200)
            val trackB = DownloadedTrack(id = 0, title = "Track B", artist = "Artist 2", album = "Album 2", localFilePath = "", durationSeconds = 180)
            val trackC = DownloadedTrack(id = 0, title = "Track C", artist = "Artist 3", album = "Album 3", localFilePath = "", durationSeconds = 190)

            // Same track concurrent requests share single online fetch
            val a1 = async(Dispatchers.Default) { repo.fetchAndSaveLyricsForTrack(trackA) }
            val a2 = async(Dispatchers.Default) { repo.fetchAndSaveLyricsForTrack(trackA) }
            val aCancel = async(Dispatchers.Default) { repo.fetchAndSaveLyricsForTrack(trackA) }
            trackAStarted.await()

            // Different track must NOT be blocked by Track A's slow request
            val bResult = withTimeout(2_000L) { repo.fetchAndSaveLyricsForTrack(trackB) }
            assertEquals("[00:02.00] Fast Track B", bResult)

            // Cancelling one waiter propagates CancellationException without aborting surviving waiters
            aCancel.cancel()
            var cancelObserved = false
            try {
                aCancel.await()
            } catch (_: CancellationException) {
                cancelObserved = true
            }
            assertTrue(cancelObserved)

            trackAGate.complete(Unit)
            assertEquals("[00:01.00] Hello Track A", a1.await())
            assertEquals("[00:01.00] Hello Track A", a2.await())
            assertEquals("Online fetcher should run once for Track A and once for Track B", 2, onlineCalls.get())

            // Failed/empty lookup must NOT be cached permanently
            assertEquals("", repo.fetchAndSaveLyricsForTrack(trackC))
            failTrackC.set(false)
            assertEquals("[00:03.00] Recovered Track C", repo.fetchAndSaveLyricsForTrack(trackC))

            // Companion .lrc retains priority over online providers
            val audioFile = File(tempDir, "companion_song.flac").apply { writeBytes(ByteArray(32) { 1 }) }
            File(tempDir, "companion_song.lrc").writeText("[00:00.50] Local Companion LRC", Charsets.UTF_8)
            val callsBeforeLrc = onlineCalls.get()
            val companionTrack = DownloadedTrack(
                id = 0,
                title = "Track A",
                artist = "Artist 1",
                album = "Album 1",
                localFilePath = audioFile.absolutePath,
                durationSeconds = 200
            )
            val lrcResult = repo.fetchAndSaveLyricsForTrack(companionTrack)
            assertEquals("[00:00.50] Local Companion LRC", lrcResult)
            assertEquals("Companion .lrc must resolve without hitting online fetcher", callsBeforeLrc, onlineCalls.get())
        } finally {
            db.close()
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 7. Backup atomic replacement & failure recovery
    // -------------------------------------------------------------------------
    @Test
    fun test07_backupAtomicReplacementAndFailurePreservesPreviousValidBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val backupDir = File(context.cacheDir, "atomic_backup_test_${System.nanoTime()}").apply { mkdirs() }
        val targetFile = File(backupDir, "obsidian_auto_backup.json")
        try {
            val v1Payload = """{"schemaVersion":1,"version":"v1-good"}"""
            val v2Payload = """{"schemaVersion":1,"version":"v2-good"}"""

            ObsidianBackupManager.writeBackupFileAtomically(targetFile, v1Payload)
            assertEquals(v1Payload, targetFile.readText(Charsets.UTF_8))

            // Simulate mid-write I/O crash on temp file -> prior valid backup must stay 100% intact
            ObsidianBackupManager.atomicTempWriterForTesting = { tmpFile, _ ->
                tmpFile.writeText("""{"truncated":""", Charsets.UTF_8)
                throw IOException("Simulated ENOSPC mid-write")
            }
            var threw = false
            try {
                ObsidianBackupManager.writeBackupFileAtomically(targetFile, """{"schemaVersion":1,"version":"v-corrupt"}""")
            } catch (_: IOException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals("Previous valid backup must be untouched after failed write", v1Payload, targetFile.readText(Charsets.UTF_8))
            assertTrue(
                "Orphan .tmp files must be cleaned up on write failure",
                backupDir.listFiles { f -> f.name.endsWith(".tmp") }?.isEmpty() == true
            )

            // Subsequent healthy write replaces cleanly
            ObsidianBackupManager.atomicTempWriterForTesting = null
            ObsidianBackupManager.writeBackupFileAtomically(targetFile, v2Payload)
            assertEquals(v2Payload, targetFile.readText(Charsets.UTF_8))
        } finally {
            ObsidianBackupManager.atomicTempWriterForTesting = null
            backupDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 8. Library scan cancellation & unchanged-file reuse / change detection
    // -------------------------------------------------------------------------
    @Test
    fun test08_libraryScanCancellationAndFileChangeReuse() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scanDir = File(context.cacheDir, "lib_scan_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val settingsRepo = SettingsRepository(context, db.trackDao(), scanScope)
            val scanner = LibraryScannerRepository(context, db.trackDao(), settingsRepo, scanScope)

            val track1 = File(scanDir, "Artist One - Song Alpha.flac").apply { writeBytes(ByteArray(2048) { 7 }) }
            val track2 = File(scanDir, "Artist Two - Song Beta.mp3").apply { writeBytes(ByteArray(4096) { 9 }) }

            // First scan indexes both tracks
            val firstCount = scanner.scanLocalDirectory(scanDir, context, skipPermissionCheckForTesting = true)
            assertEquals(2, firstCount)
            val indexed = db.trackDao().getAllTracksList()
            assertEquals(2, indexed.size)

            // Mark tracks as tagsLoaded=true so we can verify unchanged re-scan preserves metadata
            db.trackDao().updateTracks(indexed.map { it.copy(tagsLoaded = true, album = "Preserved Album") })

            // Second scan with unchanged files must index 0 new tracks and preserve tagsLoaded=true
            val secondCount = scanner.scanLocalDirectory(scanDir, context, skipPermissionCheckForTesting = true)
            assertEquals(0, secondCount)
            val afterUnchanged = db.trackDao().getAllTracksList()
            assertTrue(afterUnchanged.all { it.tagsLoaded && it.album == "Preserved Album" })

            // Modify track1 size significantly + bump mtime -> scanner must detect change and clear tagsLoaded
            track1.writeBytes(ByteArray(128 * 1024) { 3 })
            track1.setLastModified(System.currentTimeMillis() + 10_000L)
            val thirdCount = scanner.scanLocalDirectory(scanDir, context, skipPermissionCheckForTesting = true)
            assertEquals(0, thirdCount) // updated in-place, not duplicated
            val refreshedTrack1 = db.trackDao().getTrackByPath(track1.absolutePath)!!
            val unchangedTrack2 = db.trackDao().getTrackByPath(track2.absolutePath)!!
            assertFalse("Changed file must invalidate tagsLoaded for re-extraction", refreshedTrack1.tagsLoaded)
            assertTrue("Unchanged sibling file must retain tagsLoaded=true", unchangedTrack2.tagsLoaded)

            // Cancelled scan must propagate CancellationException immediately
            val cancelledJob = launch(Dispatchers.Default) {
                cancel()
                scanner.scanLocalDirectory(scanDir, context, skipPermissionCheckForTesting = true)
            }
            cancelledJob.join()
            assertTrue(cancelledJob.isCancelled)
        } finally {
            scanScope.cancel()
            db.close()
            scanDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 9. Visualizer snapshot concurrency (zero torn reads under concurrent writer/readers)
    // -------------------------------------------------------------------------
    @Test
    fun test09_visualizerSnapshotConcurrentReadsNoTornFrames() {
        val stop = AtomicBoolean(false)
        val tornReadCount = AtomicInteger(0)
        val completedReads = AtomicInteger(0)
        val latch = CountDownLatch(3)

        val writer = Thread {
            try {
                var frame = 1
                while (!stop.get()) {
                    val marker = ((frame % 1000) + 1) / 1000f
                    com.anuj.obsidian.ui.visualizer.AudioAnalysisEngine.publishSyntheticStateForTesting(
                        fillValue = marker,
                        timestamp = frame.toLong(),
                        state = AudioPlaybackState.PLAYING
                    )
                    frame++
                }
            } finally {
                latch.countDown()
            }
        }

        val readers = List(2) {
            Thread {
                try {
                    val localSnap = VisualizerSnapshot.createScratch()
                    while (!stop.get()) {
                        HardwareVisualizerBuffer.readSnapshotInto(localSnap)
                        if (localSnap.timestampMs > 0L) {
                            val expected = localSnap.bassEnergy
                            val expectedWave = expected * 2f - 1f
                            if (abs(localSnap.midEnergy - expected) > 1e-4f ||
                                abs(localSnap.trebleEnergy - expected) > 1e-4f ||
                                abs(localSnap.fftMagnitudes[0] - expected) > 1e-4f ||
                                abs(localSnap.fftMagnitudes[63] - expected) > 1e-4f ||
                                abs(localSnap.waveform[0] - expectedWave) > 1e-4f ||
                                abs(localSnap.waveform[127] - expectedWave) > 1e-4f
                            ) {
                                tornReadCount.incrementAndGet()
                            }
                            completedReads.incrementAndGet()
                        }
                    }
                } finally {
                    latch.countDown()
                }
            }
        }

        try {
            writer.start()
            readers.forEach { it.start() }
            Thread.sleep(200)
            stop.set(true)
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue("Expected substantial concurrent reads", completedReads.get() > 100)
            assertEquals("Seqlock snapshot buffer must produce zero torn reads", 0, tornReadCount.get())
        } finally {
            stop.set(true)
            HardwareVisualizerBuffer.resetSnapshotForTesting()
        }
    }

    // -------------------------------------------------------------------------
    // 10. Notification command dispatch & action constant routing integrity
    // -------------------------------------------------------------------------
    @Test
    fun test10_notificationActionCommandConstantsAndDispatch() {
        val prefixedActions = setOf(
            ObsidianPlaybackService.ACTION_PLAY_PAUSE,
            ObsidianPlaybackService.ACTION_NEXT,
            ObsidianPlaybackService.ACTION_PREVIOUS,
            ObsidianPlaybackService.ACTION_STOP,
            ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE,
            ObsidianPlaybackService.ACTION_SHUFFLE,
            ObsidianPlaybackService.ACTION_REPEAT,
            ObsidianPlaybackService.ACTION_FAST_FORWARD,
            ObsidianPlaybackService.ACTION_REWIND,
            ObsidianPlaybackService.ACTION_CLOSE_APP
        )
        val allActions = prefixedActions + ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION
        assertEquals("All notification action strings must be unique", 11, allActions.size)
        assertEquals(
            "ACTION_CLOSE_NOTIFICATION must match manifest/legacy action contract",
            "ACTION_CLOSE_NOTIFICATION",
            ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION
        )
        prefixedActions.forEach { action ->
            val intent = Intent(action)
            assertEquals(action, intent.action)
            assertTrue("Expected obsidian action prefix for $action", action.startsWith("com.anuj.obsidian.action."))
        }
    }

    // -------------------------------------------------------------------------
    // 11. Coroutine cancellation propagation across enricher & repository boundaries
    // -------------------------------------------------------------------------
    @Test
    fun test11_coroutineCancellationPropagationInEnricherAndRepositories() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        val enrichScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val enricher = LibraryMetadataEnricher(context, db.trackDao(), enrichScope)
            val dummyTrack = DownloadedTrack(
                id = 1,
                title = "Track 1",
                artist = "Unknown Artist",
                album = "Unknown Album",
                durationSeconds = 180,
                localFilePath = ""
            )

            var propagated = false
            val job = launch(Dispatchers.Default) {
                cancel()
                try {
                    enricher.executeBatchEnrichmentBlocking(listOf(dummyTrack), autoApply = false)
                } catch (e: CancellationException) {
                    propagated = true
                    throw e
                }
            }
            job.join()
            assertTrue(job.isCancelled)
            assertTrue("executeBatchEnrichmentBlocking must propagate CancellationException", propagated)

            // Verify ExtensionRegistryService also propagates cancellation immediately
            var registryCancelled = false
            val regJob = launch(Dispatchers.Default) {
                cancel()
                try {
                    ExtensionRegistryService.fetchRegistryWithResult(emptyList(), forceRefresh = true)
                } catch (e: CancellationException) {
                    registryCancelled = true
                    throw e
                }
            }
            regJob.join()
            assertTrue(regJob.isCancelled)
            assertTrue("ExtensionRegistryService must propagate CancellationException", registryCancelled)
        } finally {
            enrichScope.cancel()
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 12. Registry bounded concurrency, deterministic merge order & cancellation
    // -------------------------------------------------------------------------
    @Test
    fun test12_registryBoundedConcurrencyAndDeterministicMergeOrder() = runBlocking {
        ExtensionRegistryService.resetForTesting()
        val activeInFlight = AtomicInteger(0)
        val maxConcurrentObserved = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)

        ExtensionRegistryService.urlFetcherForTesting = { url ->
            val current = activeInFlight.incrementAndGet()
            maxConcurrentObserved.accumulateAndGet(current, ::maxOf)
            totalCalls.incrementAndGet()
            try {
                // Intentionally make earlier repos slower than later repos to prove merge order
                // follows configured repository order, NOT completion order.
                when {
                    url.contains("repo-1.example.com") -> {
                        delay(80)
                        Result.success("""{"extensions":[{"id":"dup-id","name":"From Repo 1","version":"1.0.0"},{"id":"only-1","name":"Only 1","version":"1.0.0"}]}""")
                    }
                    url.contains("repo-2.example.com") -> {
                        delay(20)
                        Result.success("""{"extensions":[{"id":"dup-id","name":"From Repo 2","version":"2.0.0"},{"id":"only-2","name":"Only 2","version":"1.0.0"}]}""")
                    }
                    url.contains("repo-3.example.com") -> {
                        delay(40)
                        Result.success("""{"extensions":[{"id":"only-3","name":"Only 3","version":"1.0.0"}]}""")
                    }
                    url.contains("repo-4.example.com") -> {
                        delay(10)
                        Result.success("""{"extensions":[{"id":"only-4","name":"Only 4","version":"1.0.0"}]}""")
                    }
                    else -> {
                        delay(10)
                        Result.success("""{"extensions":[{"id":"dup-id","name":"From Primary","version":"9.0.0"},{"id":"primary-only","name":"Primary","version":"1.0.0"}]}""")
                    }
                }
            } finally {
                activeInFlight.decrementAndGet()
            }
        }

        val customRepos = listOf(
            "https://repo-1.example.com/registry.json",
            "https://repo-2.example.com/registry.json",
            "https://repo-3.example.com/registry.json",
            "https://repo-4.example.com/registry.json"
        )
        val result = withTimeout(5_000L) {
            ExtensionRegistryService.fetchRegistryWithResult(customRepos, forceRefresh = true)
        }

        assertEquals(5, totalCalls.get())
        assertTrue(
            "Concurrent repo fetches must be bounded by MAX_CONCURRENT_REPO_FETCHES (${ExtensionRegistryService.MAX_CONCURRENT_REPO_FETCHES}), observed ${maxConcurrentObserved.get()}",
            maxConcurrentObserved.get() <= ExtensionRegistryService.MAX_CONCURRENT_REPO_FETCHES
        )
        assertEquals(
            "Bounded concurrency should actually overlap up to limit when multiple repos exist",
            ExtensionRegistryService.MAX_CONCURRENT_REPO_FETCHES,
            maxConcurrentObserved.get()
        )
        // Deterministic merge order: repo-1 precedes repo-2 and primary, so dup-id must come from repo-1
        val dupEntry = result.entries.first { it.id == "dup-id" }
        assertEquals("From Repo 1", dupEntry.name)
        assertEquals(
            listOf("dup-id", "only-1", "only-2", "only-3", "only-4", "primary-only"),
            result.entries.map { it.id }
        )

        // Verify cancellation while mid-fetch propagates CancellationException cleanly
        ExtensionRegistryService.resetForTesting()
        val fetchStarted = CompletableDeferred<Unit>()
        ExtensionRegistryService.urlFetcherForTesting = { _ ->
            fetchStarted.complete(Unit)
            delay(5_000L)
            Result.success("""{"extensions":[]}""")
        }
        val cancellingJob = async(Dispatchers.Default) {
            ExtensionRegistryService.fetchRegistryWithResult(customRepos, forceRefresh = true)
        }
        fetchStarted.await()
        cancellingJob.cancel()
        var cancelled = false
        try {
            cancellingJob.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Mid-flight bounded registry fetch must propagate CancellationException", cancelled)
    }

    // -------------------------------------------------------------------------
    // 13. DynamicDownloadConcurrencyGate stress: cancel before/during/after acquire + dynamic limits
    // -------------------------------------------------------------------------
    @Test
    fun test13_downloadGateStressCancelBeforeDuringAfterAcquireAndDynamicLimits() = runBlocking {
        val limit = AtomicInteger(2)
        val gate = DynamicDownloadConcurrencyGate { limit.get() }

        // Case A: Cancellation BEFORE acquiring a slot while queued
        gate.acquire()
        gate.acquire()
        assertEquals(2, gate.activeCountForTesting())

        val queuedToCancel = launch(Dispatchers.Default) {
            gate.acquire()
            gate.release()
        }
        while (gate.waiterCountForTesting() < 1) delay(1)
        queuedToCancel.cancelAndJoin()
        assertEquals(0, gate.waiterCountForTesting())
        assertEquals(2, gate.activeCountForTesting())

        // Case B: Cancellation racing directly with release() handoff across 60 rapid iterations
        gate.release()
        gate.release()
        assertEquals(0, gate.activeCountForTesting())

        limit.set(1)
        repeat(60) { iter ->
            gate.acquire()
            val victim = launch(Dispatchers.Default) {
                try {
                    gate.acquire()
                    // Immediately release if acquired despite cancellation race
                    gate.release()
                } catch (_: CancellationException) {
                    // Expected when cancelled before/during handoff
                }
            }
            val successor = launch(Dispatchers.Default) {
                gate.acquire()
                gate.release()
            }
            while (gate.waiterCountForTesting() < 2) delay(1)

            // Race victim.cancel() against gate.release()
            if (iter % 2 == 0) {
                victim.cancel()
                gate.release()
            } else {
                gate.release()
                victim.cancel()
            }

            withTimeout(3_000L) {
                victim.join()
                successor.join()
            }
            assertEquals("Iteration $iter leaked active slot", 0, gate.activeCountForTesting())
            assertEquals("Iteration $iter left suspended waiter", 0, gate.waiterCountForTesting())
        }

        // Case C: Concurrent simultaneous releases + dynamic limit shrinkage & expansion
        limit.set(4)
        val acquired = List(4) {
            launch(Dispatchers.Default) {
                gate.acquire()
            }
        }
        acquired.forEach { it.join() }
        assertEquals(4, gate.activeCountForTesting())

        // Shrink limit from 4 -> 1 while 4 slots are active; enqueue 2 waiters
        limit.set(1)
        val enteredAfterShrink = AtomicInteger(0)
        val waiters = List(2) {
            launch(Dispatchers.Default) {
                gate.acquire()
                try {
                    enteredAfterShrink.incrementAndGet()
                    delay(15)
                } finally {
                    gate.release()
                }
            }
        }
        while (gate.waiterCountForTesting() < 2) delay(1)

        // Release 3 slots concurrently: activeCount drops 4 -> 1 (still == limit=1), so NO waiter may enter yet
        val releasers3 = List(3) {
            launch(Dispatchers.Default) { gate.release() }
        }
        releasers3.forEach { it.join() }
        delay(20)
        assertEquals(1, gate.activeCountForTesting())
        assertEquals("Waiters must stay blocked until activeCount < shrunk limit", 0, enteredAfterShrink.get())

        // Release final initial slot -> waiters run sequentially under limit=1
        gate.release()
        withTimeout(3_000L) { waiters.forEach { it.join() } }
        assertEquals(2, enteredAfterShrink.get())
        assertEquals(0, gate.activeCountForTesting())
        assertEquals(0, gate.waiterCountForTesting())
    }

    // -------------------------------------------------------------------------
    // 14. AppDatabase corruption classifier never wipes non-corrupt transient errors
    // -------------------------------------------------------------------------
    @Test
    fun test14_appDatabaseCorruptionClassifierNeverWipesTransientErrors() {
        assertTrue(
            "Direct SQLiteDatabaseCorruptException must trigger corruption recovery",
            AppDatabase.isDatabaseCorruptionFailure(SQLiteDatabaseCorruptException("corrupt header"))
        )
        assertTrue(
            "Wrapped SQLiteDatabaseCorruptException in cause chain must trigger corruption recovery",
            AppDatabase.isDatabaseCorruptionFailure(
                RuntimeException("wrapper", IllegalStateException("open failed", SQLiteDatabaseCorruptException("bad page")))
            )
        )
        assertFalse(
            "SQLiteDatabaseLockedException must NOT wipe user database",
            AppDatabase.isDatabaseCorruptionFailure(SQLiteDatabaseLockedException("database is locked"))
        )
        assertFalse(
            "SQLiteFullException must NOT wipe user database",
            AppDatabase.isDatabaseCorruptionFailure(SQLiteFullException("disk full"))
        )
        assertFalse(
            "Schema migration IllegalStateException must NOT wipe user database",
            AppDatabase.isDatabaseCorruptionFailure(IllegalStateException("Migration didn't properly handle table"))
        )
        assertFalse(
            "Transient IOException must NOT wipe user database",
            AppDatabase.isDatabaseCorruptionFailure(IOException("EIO"))
        )
    }

    // -------------------------------------------------------------------------
    // 15. MediaSession ACTION_REPEAT support & lifecycle controller authorization
    // -------------------------------------------------------------------------
    @OptIn(UnstableApi::class)
    @Test
    fun test15_mediaSessionRepeatCommandAndControllerAuthorization() {
        val serviceController = Robolectric.buildService(ObsidianPlaybackService::class.java).create()
        val service = serviceController.get()
        try {
            val sessionField = ObsidianPlaybackService::class.java.getDeclaredField("mediaSession").apply {
                isAccessible = true
            }
            val callbackField = ObsidianPlaybackService::class.java.getDeclaredField("customSessionCallback").apply {
                isAccessible = true
            }
            val session = sessionField.get(service) as MediaSession
            val callback = callbackField.get(service) as PlaybackServiceSessionCallback

            val untrustedController = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                "com.untrusted.external.app",
                12345,
                99999,
                1,
                1,
                false,
                Bundle.EMPTY,
                false
            )
            val trustedSelfController = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                service.packageName,
                Process.myPid(),
                Process.myUid(),
                1,
                1,
                true,
                Bundle.EMPTY,
                false
            )

            assertFalse(
                "External third-party package must not be trusted for destructive lifecycle commands",
                callback.isTrustedLifecycleController(session, untrustedController)
            )
            assertTrue(
                "App's own package/UID must be trusted for lifecycle commands",
                callback.isTrustedLifecycleController(session, trustedSelfController)
            )

            // Untrusted controller must be denied every app-specific command, not only the
            // destructive lifecycle ones (enforced inside onCustomCommand, not just onConnect).
            listOf(
                ObsidianPlaybackService.ACTION_CLOSE_NOTIFICATION,
                ObsidianPlaybackService.ACTION_STOP,
                ObsidianPlaybackService.ACTION_CLOSE_APP,
                ObsidianPlaybackService.ACTION_SHUFFLE,
                ObsidianPlaybackService.ACTION_REPEAT,
                ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE,
                ObsidianPlaybackService.ACTION_FAST_FORWARD,
                ObsidianPlaybackService.ACTION_REWIND
            ).forEach { destructiveAction ->
                val result = callback.onCustomCommand(
                    session,
                    untrustedController,
                    SessionCommand(destructiveAction, Bundle.EMPTY),
                    Bundle.EMPTY
                ).get(2, TimeUnit.SECONDS)
                assertEquals(
                    "Untrusted controller must receive ERROR_PERMISSION_DENIED for $destructiveAction",
                    SessionError.ERROR_PERMISSION_DENIED,
                    result.resultCode
                )
            }

            // ACTION_REPEAT must be handled (RESULT_SUCCESS when playerManager exists, never ERROR_NOT_SUPPORTED)
            val repeatResult = callback.onCustomCommand(
                session,
                trustedSelfController,
                SessionCommand(ObsidianPlaybackService.ACTION_REPEAT, Bundle.EMPTY),
                Bundle.EMPTY
            ).get(2, TimeUnit.SECONDS)
            assertTrue(
                "ACTION_REPEAT must be supported (got ${repeatResult.resultCode})",
                repeatResult.resultCode == SessionResult.RESULT_SUCCESS ||
                    repeatResult.resultCode == SessionError.ERROR_INVALID_STATE
            )
            assertFalse(
                "ACTION_REPEAT must never return ERROR_NOT_SUPPORTED",
                repeatResult.resultCode == SessionError.ERROR_NOT_SUPPORTED
            )

            // Unknown custom command still returns ERROR_NOT_SUPPORTED
            val unknownResult = callback.onCustomCommand(
                session,
                trustedSelfController,
                SessionCommand("com.anuj.obsidian.action.UNKNOWN_TEST_CMD", Bundle.EMPTY),
                Bundle.EMPTY
            ).get(2, TimeUnit.SECONDS)
            assertEquals(SessionError.ERROR_NOT_SUPPORTED, unknownResult.resultCode)
        } finally {
            serviceController.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    // -------------------------------------------------------------------------
    // 16. ProjectMNative once-only destroy & zero JNI calls after native destruction
    // -------------------------------------------------------------------------
    @Test
    fun test16_projectMNativeSessionLifecycleAndNoCallsAfterDestroy() {
        ProjectMNative.resetSessionsForTesting()
        val initCalls = AtomicInteger(0)
        val resizeCalls = AtomicInteger(0)
        val renderCalls = AtomicInteger(0)
        val pcmCalls = AtomicInteger(0)
        val presetCalls = AtomicInteger(0)
        val destroyCalls = AtomicInteger(0)
        val calledAfterDestroy = AtomicBoolean(false)
        val isDestroyed = AtomicBoolean(false)

        ProjectMNative.isLoadedOverrideForTesting = true
        ProjectMNative.nativeBridgeOverride = object : ProjectMNative.NativeBridge {
            override fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean {
                isDestroyed.set(false)
                initCalls.incrementAndGet()
                return true
            }
            override fun nativeResize(width: Int, height: Int) {
                if (isDestroyed.get()) calledAfterDestroy.set(true)
                resizeCalls.incrementAndGet()
            }
            override fun nativeRender() {
                if (isDestroyed.get()) calledAfterDestroy.set(true)
                renderCalls.incrementAndGet()
            }
            override fun nativeAddPcmF32(samples: FloatArray, channels: Int) {
                if (isDestroyed.get()) calledAfterDestroy.set(true)
                pcmCalls.incrementAndGet()
            }
            override fun nativeSetTextureSearchPaths(paths: Array<String>) = Unit
            override fun nativeLoadPreset(path: String, smooth: Boolean): Boolean {
                if (isDestroyed.get()) calledAfterDestroy.set(true)
                presetCalls.incrementAndGet()
                return true
            }
            override fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean {
                if (isDestroyed.get()) calledAfterDestroy.set(true)
                presetCalls.incrementAndGet()
                return true
            }
            override fun nativeSetBeatSensitivity(value: Float) = Unit
            override fun nativeSetMeshSize(width: Int, height: Int) = Unit
            override fun nativeSetSoftCutDuration(seconds: Double) = Unit
            override fun nativeGetLastPresetError(): String? = null
            override fun nativeDestroy() {
                isDestroyed.set(true)
                destroyCalls.incrementAndGet()
            }
        }

        val session1 = ProjectMNative.createSession()
        assertTrue(ProjectMNative.safeInit(1080, 1920, null, sessionId = session1))
        ProjectMNative.safeResize(1080, 1920, sessionId = session1)
        ProjectMNative.safeRender(sessionId = session1)
        ProjectMNative.safeAddPcmF32(FloatArray(512), 2, sessionId = session1)
        assertTrue(ProjectMNative.safeLoadPreset("/tmp/test.milk", smooth = false, sessionId = session1))

        // Destroy session twice -> nativeDestroy must run exactly once
        assertTrue(ProjectMNative.destroySession(session1))
        assertFalse(ProjectMNative.destroySession(session1))
        ProjectMNative.safeDestroy()
        assertEquals("Native instance must be destroyed exactly once", 1, destroyCalls.get())
        assertFalse(ProjectMNative.isNativeInitialized)

        val renderBefore = renderCalls.get()
        val resizeBefore = resizeCalls.get()
        val pcmBefore = pcmCalls.get()
        val presetBefore = presetCalls.get()

        // Any calls after destruction must be ignored cleanly with zero JNI invocations
        ProjectMNative.safeResize(1080, 1920, sessionId = session1)
        ProjectMNative.safeRender(sessionId = session1)
        ProjectMNative.safeAddPcmF32(FloatArray(512), 2, sessionId = session1)
        assertFalse(ProjectMNative.safeLoadPreset("/tmp/after.milk", smooth = true, sessionId = session1))
        assertFalse(ProjectMNative.safeLoadPresetDataSmooth("MILKDROP_PRESET_VERSION=201", true, sessionId = session1))

        assertFalse("No JNI method may be invoked after nativeDestroy()", calledAfterDestroy.get())
        assertEquals(renderBefore, renderCalls.get())
        assertEquals(resizeBefore, resizeCalls.get())
        assertEquals(pcmBefore, pcmCalls.get())
        assertEquals(presetBefore, presetCalls.get())

        // Stale session cannot clobber newly created active session
        val session2 = ProjectMNative.createSession()
        assertTrue(ProjectMNative.safeInit(720, 1280, null, sessionId = session2))
        ProjectMNative.destroyNativeInstanceForSession(session1) // stale session must be ignored
        assertTrue("Stale session must not destroy active session2", ProjectMNative.isNativeInitialized)
        assertTrue(ProjectMNative.destroySession(session2))
        assertEquals(2, destroyCalls.get())
    }
}

