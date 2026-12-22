package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.FolderSyncResult
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.components.formatFolderSyncSummary
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FolderSelectionAndSyncTest {

    private fun makeTrack(
        id: Long = 0L,
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        path: String,
        providerSource: String = "local",
        dateAddedTimestamp: Long = 1_720_000_000_000L
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = 180,
        localFilePath = path,
        providerSource = providerSource,
        dateAddedTimestamp = dateAddedTimestamp
    )

    @Test
    fun folderBoundaryHelpers_preventSiblingPrefixCollisionsAndTranslateSafPrimaryUris() {
        assertTrue(
            LibraryScannerRepository.isTrackInFolderBoundary(
                "/storage/emulated/0/Music/Jazz/track.flac",
                "/storage/emulated/0/Music"
            )
        )
        assertFalse(
            LibraryScannerRepository.isTrackInFolderBoundary(
                "/storage/emulated/0/Music2/Jazz/track.flac",
                "/storage/emulated/0/Music"
            )
        )

        val safMusicUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FLossless"
        assertEquals(
            "/storage/emulated/0/Music/Lossless",
            LibraryScannerRepository.safTreeToPrimaryFsPath(safMusicUri)
        )
        assertNull(
            LibraryScannerRepository.safTreeToPrimaryFsPath(
                "content://com.android.externalstorage.documents/tree/1234-ABCD%3AMusic"
            )
        )
        assertTrue(
            LibraryScannerRepository.isTrackInFolderBoundary(
                "/storage/emulated/0/Music/Lossless/song.flac",
                safMusicUri
            )
        )
        assertFalse(
            LibraryScannerRepository.isTrackInFolderBoundary(
                "/storage/emulated/0/Music/Lossless2/song.flac",
                safMusicUri
            )
        )
        assertTrue(
            LibraryScannerRepository.isTrackInFolderBoundary(
                "$safMusicUri/document/primary%3AMusic%2FLossless%2Fsong.flac",
                safMusicUri
            )
        )

        assertEquals(
            "/storage/emulated/0/Music",
            LibraryScannerRepository.extractParentDirectoryFast("/storage/emulated/0/Music/song.flac")
        )
        assertEquals(
            "Jazz\\_100\\%",
            LibraryScannerRepository.escapeSqlLikePrefix("Jazz_100%")
        )
    }

    @Test
    fun syncFolder_targetedFolderSyncAddsUpdatesPrunesMissingAndPreservesOtherFolders() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootDir = File(context.cacheDir, "targeted_sync_${System.nanoTime()}").apply { mkdirs() }
        val folderA = File(rootDir, "Music_100%").apply { mkdirs() }
        val folderASibling = File(rootDir, "Music_100%Extra").apply { mkdirs() }
        val folderB = File(rootDir, "Podcasts").apply { mkdirs() }

        try {
            val trackDao = db.trackDao()
            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)

            val trackA1 = File(folderA, "Artist A - Song One.flac").apply { writeBytes(ByteArray(2048) { 1 }) }
            val trackASib = File(folderASibling, "Artist S - Sibling Song.flac").apply { writeBytes(ByteArray(2048) { 2 }) }
            val trackB1 = File(folderB, "Host B - Episode One.mp3").apply { writeBytes(ByteArray(2048) { 3 }) }

            // Seed initial tracks across both folders + sibling
            scanner.syncFolder(folderA.absolutePath, context = context, skipPermissionCheckForTesting = true)
            scanner.syncFolder(folderASibling.absolutePath, context = context, skipPermissionCheckForTesting = true)
            scanner.syncFolder(folderB.absolutePath, context = context, skipPermissionCheckForTesting = true)
            assertEquals(3, trackDao.getTrackCount())

            // Verify TrackDao.getTracksByPathPrefix handles % wildcard safely and post-filter isolates boundary
            val prefixRows = trackDao.getTracksByPathPrefix(LibraryScannerRepository.escapeSqlLikePrefix(folderA.absolutePath))
            assertTrue(prefixRows.any { it.localFilePath == trackA1.absolutePath })
            assertTrue(prefixRows.none { it.localFilePath == trackB1.absolutePath })

            // Now add a new track in folderA AND delete trackA1 in folderA; leave folderB & folderASibling untouched
            assertTrue(trackA1.delete())
            val trackA2 = File(folderA, "Artist A - Song Two.flac").apply { writeBytes(ByteArray(4096) { 5 }) }

            val syncResult = scanner.syncFolder(
                folderUriOrPath = folderA.absolutePath,
                displayName = "Music_100%",
                pruneMissing = true,
                ensureLinked = true,
                context = context,
                skipPermissionCheckForTesting = true
            )

            assertEquals(1, syncResult.addedCount)
            assertEquals(1, syncResult.removedCount)
            assertEquals(1, syncResult.totalTracksInFolder)

            val allPaths = trackDao.getAllTracksList().map { it.localFilePath }.toSet()
            assertFalse("Deleted track in synced folder must be pruned", allPaths.contains(trackA1.absolutePath))
            assertTrue("New track in synced folder must be added", allPaths.contains(trackA2.absolutePath))
            assertTrue("Sibling folder track must not be affected", allPaths.contains(trackASib.absolutePath))
            assertTrue("Unrelated folder track must not be affected", allPaths.contains(trackB1.absolutePath))
            assertTrue(
                "ensureLinked=true should link the folder",
                settingsRepo.settings.value.linkedMusicFolders.any { it.first == folderA.absolutePath }
            )
        } finally {
            scope.cancel()
            db.close()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun syncSelectedFolders_updatesSelectionPrunesUnselectedAndSyncsOnlySelected() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootDir = File(context.cacheDir, "selected_sync_${System.nanoTime()}").apply { mkdirs() }
        val jazzDir = File(rootDir, "Jazz").apply { mkdirs() }
        val rockDir = File(rootDir, "Rock").apply { mkdirs() }

        try {
            val trackDao = db.trackDao()
            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)

            val jazzFile = File(jazzDir, "Miles Davis - So What.flac").apply { writeBytes(ByteArray(1024) { 4 }) }
            val rockFile = File(rockDir, "Led Zeppelin - Kashmir.flac").apply { writeBytes(ByteArray(1024) { 6 }) }

            // Initially index both folders
            scanner.syncFolder(jazzDir.absolutePath, context = context, skipPermissionCheckForTesting = true)
            scanner.syncFolder(rockDir.absolutePath, context = context, skipPermissionCheckForTesting = true)
            assertEquals(2, trackDao.getTrackCount())

            // Select ONLY Jazz and add a second jazz track before syncing selected
            val jazzFile2 = File(jazzDir, "John Coltrane - Blue Train.flac").apply { writeBytes(ByteArray(2048) { 8 }) }
            val results = scanner.syncSelectedFolders(
                folders = listOf(jazzDir.absolutePath to "Jazz"),
                pruneUnselectedTracks = true,
                context = context,
                skipPermissionCheckForTesting = true
            )

            assertEquals(1, results.size)
            assertEquals(1, results.first().addedCount)
            assertEquals(2, results.first().totalTracksInFolder)

            val remainingPaths = trackDao.getAllTracksList().map { it.localFilePath }.toSet()
            assertTrue(remainingPaths.contains(jazzFile.absolutePath))
            assertTrue(remainingPaths.contains(jazzFile2.absolutePath))
            assertFalse("Tracks from unselected Rock folder should be pruned", remainingPaths.contains(rockFile.absolutePath))
            assertEquals(listOf(jazzDir.absolutePath to "Jazz"), settingsRepo.settings.value.linkedMusicFolders)
        } finally {
            scope.cancel()
            db.close()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun folderFilter_matchesExactFolderSegmentOrBoundaryWithoutFilenameFalsePositives() {
        val rockTrack = makeTrack(id = 1L, title = "Kashmir", path = "/storage/emulated/0/Music/Rock/kashmir.flac")
        val falseRockTrack = makeTrack(id = 2L, title = "Rock Mix", path = "/storage/emulated/0/Downloads/rock_mix.mp3")
        val music2Track = makeTrack(id = 3L, title = "Bonus", path = "/storage/emulated/0/Music2/bonus.flac")
        val safVaultTrack = makeTrack(
            id = 4L,
            title = "Teardrop",
            path = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRock/document/primary%3AMusic%2FRock%2Fteardrop.flac",
            providerSource = "Folder: Rock Vault"
        )
        val all = listOf(rockTrack, falseRockTrack, music2Track, safVaultTrack)

        val byName = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = all,
            sortMode = "TITLE",
            isDesc = false,
            folderFilter = "Rock",
            query = "",
            quickFilter = "ALL"
        )
        assertEquals(listOf(1L), byName.map { it.id })

        val byExactPath = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = all,
            sortMode = "TITLE",
            isDesc = false,
            folderFilter = "/storage/emulated/0/Music",
            query = "",
            quickFilter = "ALL"
        )
        assertEquals(listOf(1L), byExactPath.map { it.id })

        val byVaultName = ViewModelLibraryFlows.filterAndSortTracks(
            allTracks = all,
            sortMode = "TITLE",
            isDesc = false,
            folderFilter = "Rock Vault",
            query = "",
            quickFilter = "ALL"
        )
        assertEquals(listOf(4L), byVaultName.map { it.id })
    }

    @Test
    fun formatFolderSyncSummary_formatsChangesAndUpToDateStatesCleanly() {
        assertEquals(
            "Synced Jazz: +3 added, 1 updated, 2 removed",
            formatFolderSyncSummary(
                FolderSyncResult(
                    folderPathOrUri = "/storage/emulated/0/Jazz",
                    folderName = "Jazz",
                    addedCount = 3,
                    updatedCount = 1,
                    removedCount = 2,
                    totalTracksInFolder = 24
                )
            )
        )
        assertEquals(
            "Ambient is up to date (18 songs)",
            formatFolderSyncSummary(
                FolderSyncResult(
                    folderPathOrUri = "/storage/emulated/0/Ambient",
                    folderName = "Ambient",
                    totalTracksInFolder = 18
                )
            )
        )
    }

    @Test
    fun syncFolder_inaccessibleFolderReportsIncompleteAndNeverPrunesExistingTracks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootDir = File(context.cacheDir, "revoked_sync_${System.nanoTime()}").apply { mkdirs() }
        try {
            val trackDao = db.trackDao()
            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)

            File(rootDir, "Artist - Song.flac").apply { writeBytes(ByteArray(1024) { 7 }) }
            scanner.syncFolder(rootDir.absolutePath, context = context, skipPermissionCheckForTesting = true)
            assertEquals(1, trackDao.getTrackCount())

            // Simulate revoked/unmounted storage: the folder is no longer readable.
            assertTrue(rootDir.deleteRecursively())

            val result = scanner.syncFolder(
                folderUriOrPath = rootDir.absolutePath,
                pruneMissing = true,
                context = context,
                skipPermissionCheckForTesting = true
            )
            assertFalse("Inaccessible folder must report an incomplete scan", result.isComplete)
            assertEquals("An incomplete/failed scan must NEVER prune DB entries", 1, trackDao.getTrackCount())
        } finally {
            scope.cancel()
            db.close()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun deduplicateDatabaseTracks_preservesVirtualCueTracksAndRemovesExactDuplicates() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val trackDao = db.trackDao()
            val settingsRepo = SettingsRepository(context, trackDao, scope)
            val scanner = LibraryScannerRepository(context, trackDao, settingsRepo, scope)

            // 1. Clean database with 2 virtual CUE tracks sharing same FLAC path -> zero duplicates reported by SQL
            val cueTrack1 = DownloadedTrack(
                title = "Movement I",
                artist = "Symphony",
                album = "Live Album",
                durationSeconds = 240,
                localFilePath = "/storage/emulated/0/Music/concert.flac",
                isVirtualCueTrack = true,
                cueStartOffsetMs = 0L,
                trackNumber = 1,
                dateAddedTimestamp = 100L
            )
            val cueTrack2 = DownloadedTrack(
                title = "Movement II",
                artist = "Symphony",
                album = "Live Album",
                durationSeconds = 240,
                localFilePath = "/storage/emulated/0/Music/concert.flac",
                isVirtualCueTrack = true,
                cueStartOffsetMs = 240_000L,
                trackNumber = 2,
                dateAddedTimestamp = 200L
            )
            val regularTrack = makeTrack(title = "Solo", path = "/storage/emulated/0/Music/solo.flac", dateAddedTimestamp = 300L)
            trackDao.insertTracks(listOf(cueTrack1, cueTrack2, regularTrack))

            assertFalse("Distinct CUE tracks and unique regular paths must not trigger duplicate scan", trackDao.hasDuplicateTrackPaths())
            scanner.deduplicateDatabaseTracks()
            assertEquals(3, trackDao.getTrackCount())

            // 2. Insert a duplicate regular track with case/whitespace variation -> SQL catches it & dedup deletes it
            trackDao.insertTrack(
                makeTrack(title = "Solo Dup", path = " /STORAGE/EMULATED/0/MUSIC/SOLO.FLAC ", dateAddedTimestamp = 250L)
            )
            assertTrue("Duplicate non-CUE path must trigger deduplication", trackDao.hasDuplicateTrackPaths())

            scanner.deduplicateDatabaseTracks()
            assertEquals(3, trackDao.getTrackCount())
            assertFalse(trackDao.hasDuplicateTrackPaths())
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
