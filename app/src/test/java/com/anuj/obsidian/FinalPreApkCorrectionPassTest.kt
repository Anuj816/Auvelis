package com.anuj.obsidian

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PriorityTaskManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.TrackSourceResolver
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import com.anuj.obsidian.data.remote.nas.LanHttpTransport
import com.anuj.obsidian.data.remote.nas.PrivateLanHttpDataSource
import com.anuj.obsidian.data.remote.unified.TempAudioCacheManager
import com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import com.anuj.obsidian.util.ObsidianStorageCleanupManager
import com.anuj.obsidian.util.TrackShareHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class FinalPreApkCorrectionPassTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TempAudioCacheManager.resetForTesting()
        ObsidianCacheDataSourceFactory.releaseCacheHookForTesting = null
        ObsidianCacheDataSourceFactory.deleteFileHookForTesting = null
        ObsidianStorageCleanupManager.fileDeleteHookForTesting = null
        ObsidianStorageCleanupManager.listFilesHookForTesting = null
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = null
        ObsidianCacheDataSourceFactory.resetSharedCacheStateForTest()
    }

    @After
    fun tearDown() {
        TempAudioCacheManager.resetForTesting()
        ObsidianCacheDataSourceFactory.releaseCacheHookForTesting = null
        ObsidianCacheDataSourceFactory.deleteFileHookForTesting = null
        ObsidianStorageCleanupManager.fileDeleteHookForTesting = null
        ObsidianStorageCleanupManager.listFilesHookForTesting = null
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = null
        ObsidianCacheDataSourceFactory.resetSharedCacheStateForTest()
    }

    // -------------------------------------------------------------------------
    // 1 & 2. Shared Media3 Cache Atomic Ownership, Reset Hardening & Writer Cleanup
    // -------------------------------------------------------------------------

    @Test
    fun media3Cache_atomicPlayerAndWriterLeases_blockConcurrentResetUntilReleased() = runBlocking {
        val acquired = ObsidianCacheDataSourceFactory.acquireCacheWithLease(
            context,
            ObsidianCacheDataSourceFactory.CacheConsumerKind.PLAYER
        )
        assertNotNull("Expected SimpleCache with atomic PLAYER lease", acquired)
        val lease = acquired!!.lease
        assertTrue(ObsidianCacheDataSourceFactory.hasActivePlaybackConsumers())
        assertTrue(ObsidianCacheDataSourceFactory.hasActiveCacheConsumers())

        // Reset and idle-release MUST refuse while the pre-player lease is active
        assertFalse(ObsidianCacheDataSourceFactory.releaseSharedCacheIfIdle())
        val blockedDuringBuild = ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking(context)
        assertFalse(blockedDuringBuild.performed)
        assertNotNull(blockedDuringBuild.skippedReason)

        // Bind lease to a player token, then unregister -> lease releases cleanly
        val playerToken = Any()
        ObsidianCacheDataSourceFactory.bindPlayerLease(playerToken, lease)
        assertTrue(ObsidianCacheDataSourceFactory.hasActivePlaybackConsumers())
        ObsidianCacheDataSourceFactory.unregisterActivePlayer(playerToken)
        assertFalse(ObsidianCacheDataSourceFactory.hasActivePlaybackConsumers())

        // Writer lease also blocks concurrent reset until closed
        val writerAcquired = ObsidianCacheDataSourceFactory.acquireCacheWithLease(
            context,
            ObsidianCacheDataSourceFactory.CacheConsumerKind.CACHE_WRITER
        )
        assertNotNull(writerAcquired)
        assertTrue(ObsidianCacheDataSourceFactory.hasActiveCacheConsumers())
        assertFalse(ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking(context).performed)
        writerAcquired!!.close()
        assertFalse(ObsidianCacheDataSourceFactory.hasActiveCacheConsumers())

        // Now reset succeeds
        val done = ObsidianCacheDataSourceFactory.resetSharedCacheSafely(context, recreateAfterReset = true)
        assertTrue(done.performed)
        assertTrue(done.recreated)
    }

    @Test
    fun media3Cache_resetPropagatesCancellation_andAbortsOnReleaseOrDeleteFailure() = runBlocking {
        val initialCache = ObsidianCacheDataSourceFactory.getOrCreateSimpleCache(context)
        assertNotNull(initialCache)
        initialCache!!.checkInitialization()
        val exoDir = File(context.cacheDir, ObsidianCacheDataSourceFactory.CACHE_DIR_NAME)
        exoDir.mkdirs()
        assertTrue(exoDir.isDirectory)
        val payload = File(exoDir, "shard_keep.exo").apply { writeBytes(ByteArray(4096) { 5 }) }

        // A. CancellationException in cancelPrefetch MUST propagate without deleting files
        var caughtCancel = false
        try {
            ObsidianCacheDataSourceFactory.resetSharedCacheSafely(
                context = context,
                cancelPrefetch = { throw CancellationException("caller cancelled") },
                recreateAfterReset = true
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("CancellationException must propagate out of resetSharedCacheSafely", caughtCancel)
        assertTrue("Cache file must NOT be deleted when reset is cancelled", payload.exists())

        // B. If SimpleCache.release() throws, reset MUST abort without deleting cache files
        ObsidianCacheDataSourceFactory.releaseCacheHookForTesting = {
            throw IllegalStateException("simulated release lock failure")
        }
        try {
            val failedRelease = ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking(context)
            assertFalse("performed must be false when SimpleCache.release() fails", failedRelease.performed)
            assertEquals(0L, failedRelease.freedBytes)
            assertTrue("Cache file must remain intact when release fails", payload.exists())
            assertTrue("SimpleCache must remain open when release fails", ObsidianCacheDataSourceFactory.isSimpleCacheOpen())
        } finally {
            ObsidianCacheDataSourceFactory.releaseCacheHookForTesting = null
        }

        // C. If a cache file fails to delete, freedBytes must not count it and performed must be false
        val deletable = File(exoDir, "shard_del.exo").apply { writeBytes(ByteArray(2048) { 2 }) }
        ObsidianCacheDataSourceFactory.deleteFileHookForTesting = { f ->
            if (f.name == "shard_keep.exo") false else null
        }
        val partialDelete = try {
            ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking(
                context = context,
                recreateAfterReset = true
            )
        } finally {
            ObsidianCacheDataSourceFactory.deleteFileHookForTesting = null
        }
        assertFalse("performed must be false when a file cannot be deleted", partialDelete.performed)
        assertTrue("Protected undeletable file still exists", payload.exists())
        assertFalse("Deletable file was removed", deletable.exists())
        assertTrue("freedBytes must count deleted shard (2048) but not undeletable shard", partialDelete.freedBytes >= 2048L)
        assertFalse("freedBytes must not falsely include undeletable file", partialDelete.freedBytes == 2048L + 4096L)

        // Cleanup with clean reset
        val finalReset = ObsidianCacheDataSourceFactory.resetSharedCacheSafelyBlocking(context, recreateAfterReset = true)
        assertTrue(finalReset.performed)
        assertFalse(payload.exists())
    }

    @Test
    fun media3Cache_writerCleanupGuaranteedEvenIfPriorityTaskManagerThrows() {
        val acquired = ObsidianCacheDataSourceFactory.acquireCacheWithLease(
            context,
            ObsidianCacheDataSourceFactory.CacheConsumerKind.CACHE_WRITER
        )
        assertNotNull(acquired)
        acquired!!.use { leased ->
            val factory = ObsidianCacheDataSourceFactory(context, simpleCache = leased.cache)
            val cacheDs: CacheDataSource = factory.createPrefetchCacheDataSource(leased.cache)!!
            val writer = CacheWriter(cacheDs, DataSpec(Uri.parse("https://example.com/a.flac")), ByteArray(1024), null)
            var threwOnAdd = false
            try {
                ObsidianCacheDataSourceFactory.runCacheWriterPassWithPriority(
                    writer = writer,
                    addPriority = { throw IllegalStateException("priority add failure") },
                    executeWrite = { fail("executeWrite must not run if add throws") }
                )
            } catch (_: IllegalStateException) {
                threwOnAdd = true
            }
            assertTrue(threwOnAdd)
            assertEquals(
                "activeCacheWriters must be cleaned even when PriorityTaskManager.add throws",
                0,
                ObsidianCacheDataSourceFactory.activeCacheWriterRegistryCount()
            )

            // Also verify activeCacheWriters cleanup even when PriorityTaskManager.remove throws!
            ObsidianCacheDataSourceFactory.runCacheWriterPassWithPriority(
                writer = writer,
                addPriority = {},
                removePriority = { throw IllegalStateException("priority remove failure") },
                executeWrite = {}
            )
            assertEquals(
                "activeCacheWriters must be cleaned even when PriorityTaskManager.remove throws",
                0,
                ObsidianCacheDataSourceFactory.activeCacheWriterRegistryCount()
            )
        }
        assertEquals(0, ObsidianCacheDataSourceFactory.activeConsumerCount())
    }

    // -------------------------------------------------------------------------
    // 3 & 4. TempAudioCacheManager Ref-Counted Single-Flight & Atomic Promotion
    // -------------------------------------------------------------------------

    @Test
    fun tempAudioCache_singleFlightMutex_neverEvictsActiveOrWaitingCallersAndDrainsIdleEntries() = runBlocking {
        val activeInCriticalSection = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)

        // Hammer 160 distinct keys plus 24 contending callers on the SAME hot key simultaneously
        val hotKey = "hot_single_flight_key"
        val hotJobs = (1..24).map {
            async(Dispatchers.Default) {
                TempAudioCacheManager.withSingleFlight(hotKey) {
                    val cur = activeInCriticalSection.incrementAndGet()
                    maxObservedConcurrency.accumulateAndGet(cur, ::maxOf)
                    delay(5L)
                    activeInCriticalSection.decrementAndGet()
                }
            }
        }
        val noiseJobs = (1..160).map { idx ->
            async(Dispatchers.Default) {
                TempAudioCacheManager.withSingleFlight("noise_key_$idx") {
                    delay(2L)
                }
            }
        }
        (hotJobs + noiseJobs).awaitAll()

        assertEquals(
            "Mutual exclusion must strictly hold for same key even with >128 distinct keys active",
            1,
            maxObservedConcurrency.get()
        )
        assertEquals(
            "All idle single-flight mutex entries must be reclaimed after callers finish",
            0,
            TempAudioCacheManager.activeSingleFlightLockCount()
        )

        // Cancelled waiter releases refcount cleanly while holder retains lock
        val holderEntered = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()
        val holderJob = launch(Dispatchers.Default) {
            TempAudioCacheManager.withSingleFlight("cancel_key") {
                holderEntered.complete(Unit)
                releaseHolder.await()
            }
        }
        holderEntered.await()
        val waiterJob = launch(Dispatchers.Default) {
            TempAudioCacheManager.withSingleFlight("cancel_key") {
                fail("Cancelled waiter should not enter critical section")
            }
        }
        delay(20L)
        waiterJob.cancel()
        waiterJob.join()
        assertEquals("Holder entry must remain registered after waiter cancels", 1, TempAudioCacheManager.activeSingleFlightLockCount())
        releaseHolder.complete(Unit)
        holderJob.join()
        assertEquals("Lock table must drain to 0 once holder completes", 0, TempAudioCacheManager.activeSingleFlightLockCount())
    }

    @Test
    fun tempAudioCache_commitToCache_isAtomicPreservesExistingEntryOnFailureAndCleansStaging() {
        val dir = TempAudioCacheManager.getTempMusicDir(context)
        dir.listFiles()?.forEach { it.delete() }

        fun makeValidFlacBytes(fillByte: Byte, size: Int = 32_768): ByteArray {
            val data = ByteArray(size) { fillByte }
            data[0] = 'f'.code.toByte()
            data[1] = 'L'.code.toByte()
            data[2] = 'a'.code.toByte()
            data[3] = 'C'.code.toByte()
            return data
        }

        val originalBytes = makeValidFlacBytes(0x11)
        val newBytes = makeValidFlacBytes(0x22)
        val src1 = File(context.cacheDir, "src_atomic_1.flac").apply { writeBytes(originalBytes) }
        val src2 = File(context.cacheDir, "src_atomic_2.flac").apply { writeBytes(newBytes) }
        val key = "atomic_test_key"

        try {
            val committed1 = TempAudioCacheManager.commitToCache(context, src1, key, preferredExt = "flac", alreadyValidated = true)
            assertNotNull(committed1)
            assertArrayEquals(originalBytes, committed1!!.readBytes())

            // Simulate atomic promotion failure -> existing valid cache entry MUST survive intact & no staging left!
            TempAudioCacheManager.atomicMoveOverrideForTesting = { _, _ -> false }
            val failedCommit = TempAudioCacheManager.commitToCache(context, src2, key, preferredExt = "flac", alreadyValidated = true)
            TempAudioCacheManager.atomicMoveOverrideForTesting = null

            assertNull("Failed promotion must return null", failedCommit)
            assertTrue("Original cache entry must survive promotion failure", committed1.exists())
            assertArrayEquals("Original cache bytes must remain untouched", originalBytes, committed1.readBytes())
            val leftoverStaging = dir.listFiles()?.filter { it.name.contains(".staging_") }.orEmpty()
            assertTrue("Abandoned staging files must be cleaned on failure", leftoverStaging.isEmpty())

            // Protected active playback target must never be overwritten
            TempAudioCacheManager.setActivePlaybackUri(committed1.absolutePath)
            val protectedResult = TempAudioCacheManager.commitToCache(context, src2, key, preferredExt = "flac", alreadyValidated = true)
            assertEquals(committed1.canonicalPath, protectedResult?.canonicalPath)
            assertArrayEquals("Playback-protected file must not be overwritten", originalBytes, committed1.readBytes())
            TempAudioCacheManager.setActivePlaybackUri(null)

            // Once unprotected, atomic replacement succeeds cleanly
            val committed2 = TempAudioCacheManager.commitToCache(context, src2, key, preferredExt = "flac", alreadyValidated = true)
            assertNotNull(committed2)
            assertArrayEquals(newBytes, committed2!!.readBytes())
        } finally {
            src1.delete()
            src2.delete()
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    // -------------------------------------------------------------------------
    // 5 & 8. TrackShareHelper Credential Sanitization & Narrow FileProvider Paths
    // -------------------------------------------------------------------------

    @Test
    fun trackShareHelper_neverLeaksCredentialsTokensSaltsSessionsPinsSecretsOrRawStreamUrls() {
        val sensitiveTracks = listOf(
            DownloadedTrack(
                id = 10L,
                title = "Midnight City",
                artist = "M83",
                album = "NAS",
                durationSeconds = 244,
                localFilePath = "http://192.168.1.50:4533/rest/stream.view?id=42&u=anuj&t=deadbeef99&s=randomsalt42&p=SuperSecretPass&v=1.16.1"
            ),
            DownloadedTrack(
                id = 11L,
                title = "Party Track",
                artist = "Host DJ",
                album = "PartyLink",
                durationSeconds = 180,
                localFilePath = "http://192.168.1.12:49453/live-audio?token=abcd1234ef56&pin=948271&session=sess_xyz99"
            ),
            DownloadedTrack(
                id = 12L,
                title = "Cloud Stream",
                artist = "Artist",
                album = "Cloud",
                durationSeconds = 200,
                localFilePath = "https://alice:hunter2@media.example.com/audio.flac?auth=bearer_tok&secret=top_secret_val&api_key=AIzaFakeKey123&sig=signedhash#access_token=frag_tok"
            )
        )

        val forbiddenFragments = listOf(
            "http://", "https://", "192.168.1.50", "192.168.1.12", "media.example.com",
            "deadbeef99", "randomsalt42", "SuperSecretPass", "abcd1234ef56", "948271",
            "sess_xyz99", "alice", "hunter2", "bearer_tok", "top_secret_val",
            "AIzaFakeKey123", "signedhash", "frag_tok", "token=", "salt=", "password=",
            "session=", "pin=", "secret=", "auth=", "api_key="
        )

        for (track in sensitiveTracks) {
            val intent = TrackShareHelper.buildShareIntent(context, listOf(track))
            assertNotNull(intent)
            assertEquals(Intent.ACTION_SEND, intent!!.action)
            assertEquals("text/plain", intent.type)
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            assertTrue("Expected title in shared text", text.contains(track.title))
            assertTrue("Expected artist in shared text", text.contains(track.artist))
            for (forbidden in forbiddenFragments) {
                assertFalse("Shared text leaked '$forbidden': $text", text.contains(forbidden, ignoreCase = true))
                assertFalse("Shared subject leaked '$forbidden': $subject", subject.contains(forbidden, ignoreCase = true))
            }
        }
    }

    @Test
    fun fileProviderPaths_hasNoWildcardCacheOrExternalRoots_andPreservesLocalTrackSharing() {
        val xmlResId = context.resources.getIdentifier("file_paths", "xml", context.packageName)
        assertTrue("file_paths.xml resource must exist", xmlResId != 0)
        val parser = context.resources.getXml(xmlResId)
        val declaredPaths = mutableListOf<Pair<String, String>>()
        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name != "paths") {
                val pathAttr = parser.getAttributeValue(null, "path").orEmpty()
                declaredPaths.add(parser.name to pathAttr)
            }
            event = parser.next()
        }
        assertTrue(declaredPaths.isNotEmpty())
        for ((tag, path) in declaredPaths) {
            assertFalse(
                "FileProvider must NOT expose broad wildcard root <$tag path=\"$path\" />",
                (tag == "cache-path" || tag == "external-path") && (path == "." || path == "/" || path.isBlank())
            )
        }

        // Verify local file outside app-owned FileProvider subdirs is still shareable via shared_tracks/ staging
        val outsideDir = File(context.cacheDir, "unexposed_external_sim_${System.nanoTime()}").apply { mkdirs() }
        val localAudio = File(outsideDir, "demo.flac").apply { writeBytes(ByteArray(1024) { 4 }) }
        try {
            val track = DownloadedTrack(
                id = 0L,
                title = "Local Demo",
                artist = "Tester",
                album = "Album",
                durationSeconds = 120,
                localFilePath = localAudio.absolutePath
            )
            val intent = TrackShareHelper.buildShareIntent(context, listOf(track))
            assertNotNull(intent)
            assertEquals("audio/flac", intent!!.type)
            val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            assertNotNull(uri)
            assertEquals("content", uri!!.scheme)
            assertTrue(uri.toString().contains("shared_tracks"))
        } finally {
            outsideDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Private-LAN HTTP Playback Policy & Real Loopback Streaming/Range/Redirect
    // -------------------------------------------------------------------------

    @Test
    fun privateLanHttpPolicy_streamsAndSeeksPrivateLan_andBlocksPublicCleartextAndUnsafeRedirects() {
        // Host classification parity
        val privateHosts = listOf(
            "10.0.0.5", "127.0.0.1", "169.254.10.20", "172.16.0.1", "172.31.255.254",
            "192.168.1.42", "::1", "[::1]", "fc00::1", "fd12::34", "fe80::1%wlan0",
            "localhost", "nas.local", "music.lan", "box.home.arpa"
        )
        for (h in privateHosts) {
            assertTrue("Expected private/local host: $h", TrackSourceResolver.isLiteralPrivateOrLocalHost(h))
            assertTrue("Expected LanHttpTransport private host: $h", LanHttpTransport.isPrivateLanHost(h))
        }
        val publicHosts = listOf("8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.1.1", "example.com", "2001:4860:4860::8888")
        for (h in publicHosts) {
            assertFalse("Public host must NOT be classified private: $h", TrackSourceResolver.isLiteralPrivateOrLocalHost(h))
        }
        assertTrue(TrackSourceResolver.isPrivateOrLocalInetAddress(InetAddress.getByName("fd00::1")))
        assertFalse(TrackSourceResolver.isPrivateOrLocalInetAddress(InetAddress.getByName("8.8.8.8")))

        val factory = PrivateLanHttpDataSource.RoutingHttpFactory(DefaultHttpDataSource.Factory())

        // 1. Public cleartext HTTP MUST fail cleanly with CleartextNotPermittedException
        val dsPublic = factory.createDataSource()
        try {
            dsPublic.open(DataSpec(Uri.parse("http://example.com/audio.flac")))
            fail("Public cleartext HTTP must be rejected by Media3 RoutingHttpFactory")
        } catch (e: HttpDataSource.CleartextNotPermittedException) {
            val pbEx = PlaybackException("cleartext", e, PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED)
            assertFalse(PlayerErrorRecoveryCoordinator.isRecoverableStreamSourceError(pbEx))
            assertFalse(PlayerErrorRecoveryCoordinator.isTransientNetworkError(pbEx))
            assertTrue(PlayerErrorRecoveryCoordinator.toUserFriendlyMessage(pbEx).contains("HTTPS", ignoreCase = true))
        } finally {
            dsPublic.close()
        }

        // 2. OkHttp also blocks public cleartext HTTP consistently
        var okHttpBlocked = false
        try {
            ObsidianHttpClient.baseClient.newCall(
                Request.Builder().url("http://example.com/test").build()
            ).execute().close()
        } catch (_: ObsidianHttpClient.PublicCleartextBlockedException) {
            okHttpBlocked = true
        }
        assertTrue("ObsidianHttpClient must reject public cleartext HTTP", okHttpBlocked)

        // 3. Real local ServerSocket test: full 200 stream, Range 206 seek, chunked stream, and redirect to public HTTP blocked
        val payload = ByteArray(1024) { (it % 251).toByte() }
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val serverThread = thread(isDaemon = true) {
                repeat(4) {
                    val client = runCatching { server.accept() }.getOrNull() ?: return@thread
                    client.use { sock ->
                        val reader = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val reqLine = reader.readLine().orEmpty()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val out = sock.getOutputStream()
                        when {
                            reqLine.contains("/unsafe-redirect") -> {
                                val resp = "HTTP/1.1 302 Found\r\nLocation: http://example.com/leak.mp3\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray(Charsets.ISO_8859_1))
                            }
                            reqLine.contains("/chunked") -> {
                                val head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                                out.write(head.toByteArray(Charsets.ISO_8859_1))
                                out.write("100\r\n".toByteArray(Charsets.ISO_8859_1))
                                out.write(payload, 0, 256)
                                out.write("\r\n0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            }
                            rangeHeader != null -> {
                                val start = rangeHeader.substringAfter("bytes=").substringBefore("-").toInt()
                                val sliceLen = payload.size - start
                                val head = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-${payload.size - 1}/${payload.size}\r\nContent-Length: $sliceLen\r\nConnection: close\r\n\r\n"
                                out.write(head.toByteArray(Charsets.ISO_8859_1))
                                out.write(payload, start, sliceLen)
                            }
                            else -> {
                                val head = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                                out.write(head.toByteArray(Charsets.ISO_8859_1))
                                out.write(payload)
                            }
                        }
                        out.flush()
                    }
                }
            }

            // 3a. Full 200 streaming
            val fullBytes = readAll(factory.createDataSource(), DataSpec(Uri.parse("http://127.0.0.1:$port/track.flac")))
            assertArrayEquals(payload, fullBytes)

            // 3b. Range 206 seek from offset 512
            val rangeSpec = DataSpec.Builder()
                .setUri(Uri.parse("http://127.0.0.1:$port/track.flac"))
                .setPosition(512L)
                .build()
            val rangeBytes = readAll(factory.createDataSource(), rangeSpec)
            assertArrayEquals(payload.copyOfRange(512, payload.size), rangeBytes)

            // 3c. Streaming chunked response
            val chunkedBytes = readAll(factory.createDataSource(), DataSpec(Uri.parse("http://127.0.0.1:$port/chunked")))
            assertArrayEquals(payload.copyOfRange(0, 256), chunkedBytes)

            // 3d. Redirect from private LAN HTTP to public HTTP MUST be blocked!
            val dsRedirect = factory.createDataSource()
            try {
                dsRedirect.open(DataSpec(Uri.parse("http://127.0.0.1:$port/unsafe-redirect")))
                fail("Redirect from private LAN HTTP to public HTTP must be blocked")
            } catch (_: HttpDataSource.CleartextNotPermittedException) {
                // expected
            } finally {
                dsRedirect.close()
            }
            serverThread.join(2000L)
        }
    }

    private fun readAll(ds: androidx.media3.datasource.DataSource, spec: DataSpec): ByteArray {
        val out = ByteArrayOutputStream()
        try {
            ds.open(spec)
            val buf = ByteArray(128)
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                out.write(buf, 0, n)
            }
        } finally {
            ds.close()
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------------------
    // 7. ObsidianStorageCleanupManager Error Reporting, Cancellation & Serialization
    // -------------------------------------------------------------------------

    @Test
    fun storageCleanup_countsOnlyVerifiedDeletions_tracksTraversalErrors_propagatesCancellation_andSerializesForce() = runBlocking {
        val tempDir = File(context.cacheDir, "TempMusic").apply { mkdirs() }
        val f1 = File(tempDir, "ok_delete.bin").apply { writeBytes(ByteArray(1500) { 1 }) }
        val f2 = File(tempDir, "fail_delete.bin").apply { writeBytes(ByteArray(3500) { 2 }) }

        // A. Failed deletion must NOT be counted in freedBytes and marks outcome incomplete
        ObsidianStorageCleanupManager.fileDeleteHookForTesting = { file ->
            if (file.name == "fail_delete.bin") false else null
        }
        val freed = ObsidianStorageCleanupManager.clearDownloadTempFiles(context, AppSettings())
        ObsidianStorageCleanupManager.fileDeleteHookForTesting = null
        val outcomeAfterPartial = ObsidianStorageCleanupManager.lastCleanupOutcome.value
        assertNotNull(outcomeAfterPartial)
        assertEquals(1500L, freed)
        assertFalse("Outcome must reflect failed deletion", outcomeAfterPartial!!.completedCleanly)
        assertTrue(outcomeAfterPartial.failedDeletions >= 1)
        assertTrue("Undeleted file should still exist", f2.exists())
        assertFalse("Deleted file should be gone", f1.exists())
        f2.delete()

        // B. Directory traversal failure (listFiles == null) must be recorded
        ObsidianStorageCleanupManager.listFilesHookForTesting = { dir ->
            if (dir.name == "TempMusic") null else dir.listFiles()
        }
        ObsidianStorageCleanupManager.clearDownloadTempFiles(context, AppSettings())
        ObsidianStorageCleanupManager.listFilesHookForTesting = null
        val outcomeAfterTraversalErr = ObsidianStorageCleanupManager.lastCleanupOutcome.value
        assertNotNull(outcomeAfterTraversalErr)
        assertFalse(outcomeAfterTraversalErr!!.completedCleanly)
        assertTrue(outcomeAfterTraversalErr.traversalErrors >= 1)

        // C. CancellationException must propagate out of cleanup methods
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = {
            throw CancellationException("user cancelled cleanup")
        }
        var cancelledGeneral = false
        try {
            ObsidianStorageCleanupManager.clearGeneralCache(context)
        } catch (_: CancellationException) {
            cancelledGeneral = true
        }
        var cancelledAutoLimit = false
        try {
            ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = true)
        } catch (_: CancellationException) {
            cancelledAutoLimit = true
        }
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = null
        assertTrue("clearGeneralCache must propagate CancellationException", cancelledGeneral)
        assertTrue("checkAndEnforceOnlineArtworkLimit must propagate CancellationException", cancelledAutoLimit)

        // D. Forced cleanup MUST serialize cleanly with an already-running cleanup (never overlap!)
        val insideCleanup = AtomicInteger(0)
        val maxOverlap = AtomicInteger(0)
        val firstEntered = CompletableDeferred<Unit>()
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = {
            val cur = insideCleanup.incrementAndGet()
            maxOverlap.accumulateAndGet(cur, ::maxOf)
            firstEntered.complete(Unit)
            delay(80L)
            insideCleanup.decrementAndGet()
        }
        val firstJob = async(Dispatchers.Default) {
            ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = true)
        }
        firstEntered.await()
        val secondForcedJob = async(Dispatchers.Default) {
            ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = true)
        }
        val skippedNonForced = ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = false)
        assertFalse("Non-forced cleanup should skip while another cleanup holds mutex", skippedNonForced)
        assertTrue(firstJob.await())
        assertTrue(secondForcedJob.await())
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = null
        assertEquals("Forced cleanup must never overlap concurrently with an active cleanup", 1, maxOverlap.get())
    }
}
