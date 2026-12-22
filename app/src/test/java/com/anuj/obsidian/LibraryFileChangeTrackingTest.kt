package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.LibraryScannerRepository
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryFileChangeTrackingTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var scanner: LibraryScannerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scanner = LibraryScannerRepository(
            context,
            db.trackDao(),
            SettingsRepository(context, db.trackDao(), scope),
            scope
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun track(
        path: String = "/music/song.flac",
        fileSizeMb: Float = 1f,
        dateAddedTimestamp: Long = 1_000_000L,
        lastModifiedTimestamp: Long = 0L
    ) = DownloadedTrack(
        id = 1L,
        title = "Song",
        artist = "Artist",
        album = "Album",
        durationSeconds = 180,
        localFilePath = path,
        fileSizeMb = fileSizeMb,
        dateAddedTimestamp = dateAddedTimestamp,
        lastModifiedTimestamp = lastModifiedTimestamp
    )

    private fun sizeBytesFor(mb: Float): Long = (mb * 1024f * 1024f).toLong()

    @Test
    fun `unchanged file is not flagged when dateAdded is older than mtime`() {
        val existing = track(dateAddedTimestamp = 1_000_000L, lastModifiedTimestamp = 2_000_000L)
        assertFalse(scanner.hasFileChanged(existing, sizeBytesFor(1f), 2_000_000L))
    }

    @Test
    fun `genuinely modified file is flagged by newer mtime`() {
        val existing = track(lastModifiedTimestamp = 2_000_000L)
        assertTrue(scanner.hasFileChanged(existing, sizeBytesFor(1f), 2_500_000L))
    }

    @Test
    fun `mtime within filesystem tolerance is not flagged`() {
        val existing = track(lastModifiedTimestamp = 2_000_000L)
        assertFalse(scanner.hasFileChanged(existing, sizeBytesFor(1f), 2_001_000L))
    }

    @Test
    fun `legacy row without stored mtime falls back once then stabilizes`() {
        val legacy = track(dateAddedTimestamp = 1_000_000L, lastModifiedTimestamp = 0L)
        assertFalse(scanner.hasFileChanged(legacy, sizeBytesFor(1f), 1_000_000L))
        assertTrue(
            "Legacy row with a newer mtime is rechecked once",
            scanner.hasFileChanged(legacy, sizeBytesFor(1f), 1_500_000L)
        )
        val persisted = legacy.copy(lastModifiedTimestamp = 1_500_000L)
        assertFalse(
            "After mtime is persisted the same file must not be flagged again",
            scanner.hasFileChanged(persisted, sizeBytesFor(1f), 1_500_000L)
        )
    }

    @Test
    fun `size change is flagged even without mtime`() {
        val existing = track(fileSizeMb = 1f)
        assertTrue(scanner.hasFileChanged(existing, sizeBytesFor(3f), 0L))
    }

    @Test
    fun `local scan persists mtime and does not re-update unchanged files`() = runBlocking {
        val dir = File(context.cacheDir, "mtime_scan_${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "Artist - Song.flac").apply { writeBytes(ByteArray(2048) { 1 }) }

            val first = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals(1, first.addedCount)
            val stored = db.trackDao().getAllTracksList().single()
            assertEquals(file.lastModified(), stored.lastModifiedTimestamp)

            val second = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals(0, second.addedCount)
            assertEquals(0, second.updatedCount)

            val newMtime = file.lastModified() + 60_000L
            assertTrue(file.setLastModified(newMtime))
            val modified = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals(1, modified.updatedCount)

            val third = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals(0, third.updatedCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `legacy row is updated once then not repeatedly flagged`() = runBlocking {
        val dir = File(context.cacheDir, "legacy_scan_${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "Old - Track.flac").apply { writeBytes(ByteArray(2048) { 2 }) }
            val mtime = file.lastModified()
            db.trackDao().insertTrack(
                DownloadedTrack(
                    id = 1L,
                    title = "Old Track",
                    artist = "Old",
                    album = "Album",
                    durationSeconds = 120,
                    localFilePath = file.absolutePath,
                    fileSizeMb = file.length() / (1024f * 1024f),
                    dateAddedTimestamp = mtime - 60_000L,
                    lastModifiedTimestamp = 0L,
                    tagsLoaded = true
                )
            )

            val first = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals(1, first.updatedCount)
            val afterFirst = db.trackDao().getAllTracksList().single()
            assertEquals(mtime, afterFirst.lastModifiedTimestamp)
            assertFalse(afterFirst.tagsLoaded)

            val second = scanner.scanLocalDirectoryInternal(dir, context, skipPermissionCheckForTesting = true)
            assertEquals("Unchanged file must not be flagged again", 0, second.updatedCount)
            assertTrue(db.trackDao().getAllTracksList().single().lastModifiedTimestamp > 0L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `migration 12 to 13 adds lastModifiedTimestamp with zero default for legacy rows`() {
        val dbFile = File(context.cacheDir, "migration_12_13_${System.nanoTime()}.db")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE `downloaded_tracks` (" +
                                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "`title` TEXT NOT NULL, `dateAddedTimestamp` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val sqlDb = helper.writableDatabase
            sqlDb.execSQL("INSERT INTO downloaded_tracks (id, title, dateAddedTimestamp) VALUES (7, 'Legacy', 123456789)")
            AppDatabase.MIGRATION_12_13.migrate(sqlDb)

            sqlDb.query("SELECT lastModifiedTimestamp FROM downloaded_tracks WHERE id = 7").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0L, c.getLong(0))
            }
            sqlDb.query("PRAGMA table_info('downloaded_tracks')").use { c ->
                val nameCol = c.getColumnIndex("name")
                var found = false
                while (c.moveToNext()) {
                    if (c.getString(nameCol) == "lastModifiedTimestamp") found = true
                }
                assertTrue("lastModifiedTimestamp column must exist after migration", found)
            }
        } finally {
            helper.close()
            dbFile.delete()
        }
    }
}
