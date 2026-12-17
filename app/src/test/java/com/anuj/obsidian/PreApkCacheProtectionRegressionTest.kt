package com.anuj.obsidian

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.ProgressiveDownloadSessionRegistry
import com.anuj.obsidian.data.model.ProgressiveSession
import com.anuj.obsidian.data.model.ProgressiveSessionState
import com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
import com.anuj.obsidian.util.ObsidianStorageCleanupManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class PreApkCacheProtectionRegressionTest {

    private lateinit var context: Context
    private val registeredTaskIds = mutableListOf<Long>()
    private val registeredPlayerTokens = mutableListOf<Any>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearCleanupHooks()
        ObsidianCacheDataSourceFactory.resetSharedCacheStateForTest()
    }

    @After
    fun tearDown() {
        for (id in registeredTaskIds) {
            ProgressiveDownloadSessionRegistry.removeSession(id)
        }
        registeredTaskIds.clear()
        for (token in registeredPlayerTokens) {
            ObsidianCacheDataSourceFactory.unregisterActivePlayer(token)
        }
        registeredPlayerTokens.clear()
        clearCleanupHooks()
        ObsidianCacheDataSourceFactory.resetSharedCacheStateForTest()
    }

    private fun clearCleanupHooks() {
        ObsidianCacheDataSourceFactory.releaseCacheHookForTesting = null
        ObsidianCacheDataSourceFactory.deleteFileHookForTesting = null
        ObsidianStorageCleanupManager.fileDeleteHookForTesting = null
        ObsidianStorageCleanupManager.listFilesHookForTesting = null
        ObsidianStorageCleanupManager.beforeCleanupStepHookForTesting = null
    }

    @Test
    fun activePermanentDownloads_protectedAcrossAllCleanupModesAndReleasedOnTerminalStates() = runBlocking {
        val activeDownloadingFile = File(context.cacheDir, "obsidian_dl_5001_1700000001.flac").apply {
            writeBytes(ByteArray(4096) { 1 })
        }
        val activeSidecarPart = File(context.cacheDir, "obsidian_dl_5001_1700000001.flac.part").apply {
            writeBytes(ByteArray(1024) { 2 })
        }
        val activePlayableFile = File(context.cacheDir, "obsidian_dl_5002_1700000002.flac").apply {
            writeBytes(ByteArray(4096) { 3 })
        }
        val completedFile = File(context.cacheDir, "obsidian_dl_5003_1700000003.flac").apply {
            writeBytes(ByteArray(2048) { 4 })
        }
        val failedFile = File(context.cacheDir, "obsidian_dl_5004_1700000004.flac").apply {
            writeBytes(ByteArray(2048) { 5 })
        }
        val cancelledFile = File(context.cacheDir, "obsidian_dl_5005_1700000005.flac").apply {
            writeBytes(ByteArray(2048) { 6 })
        }
        val abandonedFile = File(context.cacheDir, "obsidian_dl_9999_1600000000.flac").apply {
            writeBytes(ByteArray(2048) { 7 })
        }

        registerSession(5001L, activeDownloadingFile, ProgressiveSessionState.DOWNLOADING)
        registerSession(5002L, activePlayableFile, ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK)
        registerSession(5003L, completedFile, ProgressiveSessionState.COMPLETED)
        registerSession(5004L, failedFile, ProgressiveSessionState.FAILED)
        registerSession(5005L, cancelledFile, ProgressiveSessionState.CANCELLED)

        // Canonical path check works even with non-canonical parent/../cache traversal
        val nonCanonicalRef = File(context.cacheDir, "../${context.cacheDir.name}/${activeDownloadingFile.name}")
        assertTrue(ProgressiveDownloadSessionRegistry.isFileProtected(nonCanonicalRef))
        assertTrue(ProgressiveDownloadSessionRegistry.isFileProtected(activeSidecarPart))
        assertTrue(ProgressiveDownloadSessionRegistry.isFileProtected(activePlayableFile))
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(completedFile))
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(failedFile))
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(cancelledFile))
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(abandonedFile))

        // 1. Manual download temp cleanup
        ObsidianStorageCleanupManager.clearDownloadTempFiles(context, AppSettings())
        assertTrue("DOWNLOADING staging file must survive clearDownloadTempFiles", activeDownloadingFile.exists())
        assertTrue("DOWNLOADING .part sidecar must survive clearDownloadTempFiles", activeSidecarPart.exists())
        assertTrue("AVAILABLE_FOR_PLAYBACK file must survive clearDownloadTempFiles", activePlayableFile.exists())
        assertFalse("COMPLETED temp file must be cleaned", completedFile.exists())
        assertFalse("FAILED temp file must be cleaned", failedFile.exists())
        assertFalse("CANCELLED temp file must be cleaned", cancelledFile.exists())
        assertFalse("Abandoned temp file must be cleaned", abandonedFile.exists())

        // 2. Manual general cache cleanup
        val looseJunk = File(context.cacheDir, "misc_stale_cache.tmp").apply { writeBytes(ByteArray(512)) }
        ObsidianStorageCleanupManager.clearGeneralCache(context)
        assertTrue("DOWNLOADING staging file must survive clearGeneralCache", activeDownloadingFile.exists())
        assertTrue("AVAILABLE_FOR_PLAYBACK file must survive clearGeneralCache", activePlayableFile.exists())
        assertFalse("Unrelated stale cache file must be deleted", looseJunk.exists())

        // 3. Forced cache reset
        val forcedRan = ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = true)
        assertTrue(forcedRan)
        assertTrue("DOWNLOADING staging file must survive forced cache reset", activeDownloadingFile.exists())
        assertTrue("AVAILABLE_FOR_PLAYBACK file must survive forced cache reset", activePlayableFile.exists())

        // 4. Once sessions terminate, files are released and eligible for safe cleanup
        ProgressiveDownloadSessionRegistry.updateSession(5001L) { it.copy(state = ProgressiveSessionState.COMPLETED) }
        ProgressiveDownloadSessionRegistry.updateSession(5002L) { it.copy(state = ProgressiveSessionState.CANCELLED) }
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(activeDownloadingFile))
        assertFalse(ProgressiveDownloadSessionRegistry.isFileProtected(activePlayableFile))

        ObsidianStorageCleanupManager.clearGeneralCache(context)
        assertFalse("Completed staging file should be removable after protection ends", activeDownloadingFile.exists())
        assertFalse("Cancelled staging file should be removable after protection ends", activePlayableFile.exists())
        assertFalse("Completed .part sidecar should be removable after protection ends", activeSidecarPart.exists())
    }

    @Test
    fun media3SimpleCache_excludedFromGenericCleanupAndCoordinatedOnReset() = runBlocking {
        val initialCache = ObsidianCacheDataSourceFactory.getOrCreateSimpleCache(context)
        assertNotNull("SimpleCache should initialize cleanly", initialCache)
        initialCache!!.checkInitialization()
        assertTrue(ObsidianCacheDataSourceFactory.isSimpleCacheOpen())

        val exoDir = File(context.cacheDir, ObsidianCacheDataSourceFactory.CACHE_DIR_NAME)
        exoDir.mkdirs()
        assertTrue(exoDir.isDirectory)
        val simulatedCacheShard = File(exoDir, "0").apply { mkdirs() }
        val cachedPayload = File(simulatedCacheShard, "0.0.123456.v3.exo").apply {
            writeBytes(ByteArray(8192) { 9 })
        }
        val dbFileProbe = File(context.cacheDir, "${StandaloneDatabaseProvider.DATABASE_NAME}-wal")
        assertTrue(ObsidianCacheDataSourceFactory.isManagedCacheDirectory(context, exoDir))
        assertTrue(ObsidianCacheDataSourceFactory.isManagedCacheFile(context, cachedPayload))
        assertTrue(ObsidianCacheDataSourceFactory.isManagedCacheFile(context, dbFileProbe))

        // Generic cache cleanup MUST NOT delete exo_media_cache or close SimpleCache
        val generalTemp = File(context.cacheDir, "unrelated_general.bin").apply { writeBytes(ByteArray(1024)) }
        ObsidianStorageCleanupManager.clearGeneralCache(context)
        assertFalse(generalTemp.exists())
        assertTrue("exo_media_cache payload must survive clearGeneralCache", cachedPayload.exists())
        assertTrue("SimpleCache must remain open after clearGeneralCache", ObsidianCacheDataSourceFactory.isSimpleCacheOpen())

        // Auto limit check with small limit MUST NOT count exo_media_cache toward artwork limit
        val autoTriggered = ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(
            context = context,
            limitBytes = 4096L,
            force = false
        )
        assertFalse("exo_media_cache must not trigger artwork auto-reset", autoTriggered)
        assertTrue(cachedPayload.exists())

        // While an active player holds SimpleCache, neither release nor forced reset may touch it
        val fakePlayerToken = Any()
        registeredPlayerTokens.add(fakePlayerToken)
        ObsidianCacheDataSourceFactory.registerActivePlayer(fakePlayerToken)

        assertFalse(
            "releaseSharedCacheIfIdle must refuse release while player is active",
            ObsidianCacheDataSourceFactory.releaseSharedCacheIfIdle()
        )
        assertTrue(ObsidianCacheDataSourceFactory.isSimpleCacheOpen())

        val blockedReset = ObsidianCacheDataSourceFactory.resetSharedCacheSafely(
            context = context,
            recreateAfterReset = true
        )
        assertFalse("resetSharedCacheSafely must not reset underneath an active player", blockedReset.performed)
        assertNotNull(blockedReset.skippedReason)
        assertTrue("exo_media_cache payload must remain intact while player is active", cachedPayload.exists())

        // Forced storage cleanup also preserves exo_media_cache while player is active
        ObsidianStorageCleanupManager.checkAndEnforceOnlineArtworkLimit(context, force = true)
        assertTrue("Forced cleanup must not delete exo_media_cache underneath an active player", cachedPayload.exists())
        assertTrue(ObsidianCacheDataSourceFactory.isSimpleCacheOpen())

        // Once the active player is unregistered, coordinated reset cancels prefetch, wipes exo_media_cache, and recreates SimpleCache
        ObsidianCacheDataSourceFactory.unregisterActivePlayer(fakePlayerToken)
        registeredPlayerTokens.remove(fakePlayerToken)

        val prefetchCancelled = AtomicBoolean(false)
        val completedReset = ObsidianCacheDataSourceFactory.resetSharedCacheSafely(
            context = context,
            cancelPrefetch = { prefetchCancelled.set(true) },
            recreateAfterReset = true
        )
        assertTrue("Coordinated reset must run once consumers are idle", completedReset.performed)
        assertTrue("Coordinated reset must invoke prefetch cancellation", prefetchCancelled.get())
        assertTrue("Coordinated reset must safely recreate SimpleCache", completedReset.recreated)
        assertTrue("SimpleCache should be open and ready after recreation", ObsidianCacheDataSourceFactory.isSimpleCacheOpen())
        assertFalse("Old cache shard file should have been cleared during coordinated reset", cachedPayload.exists())
        assertNotNull(ObsidianCacheDataSourceFactory.getOrCreateSimpleCache(context))
    }

    private fun registerSession(taskId: Long, file: File, state: ProgressiveSessionState) {
        registeredTaskIds.add(taskId)
        ProgressiveDownloadSessionRegistry.registerSession(
            ProgressiveSession(
                trackId = taskId,
                title = "Track $taskId",
                artist = "Artist",
                sourceStreamUrl = "https://example.com/$taskId.flac",
                tempFile = file,
                downloadedBytes = file.length(),
                expectedTotalBytes = file.length() * 2,
                state = state
            )
        )
    }
}
