package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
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
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryMissingFilePruneTest {

    private fun track(id: Long, path: String) = DownloadedTrack(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationSeconds = 180,
        localFilePath = path
    )

    @Test
    fun pruneMissingFiles_dropsDeletedFiles_keepsExistingAndUnmountedVolumeRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val trackDao = db.trackDao()
            val scanner = LibraryScannerRepository(
                context,
                trackDao,
                SettingsRepository(context, trackDao, scope),
                scope
            )
            val folder = File(context.cacheDir, "prune_${System.nanoTime()}").apply { mkdirs() }
            val kept = File(folder, "kept.mp3").apply { writeBytes(ByteArray(32)) }
            val deleted = File(folder, "deleted.mp3")
            // Parent folder absent: looks like an unmounted volume, must be left alone
            val unmounted = File(context.cacheDir, "missing_volume_${System.nanoTime()}/song.mp3")

            trackDao.insertTracks(
                listOf(
                    track(1L, kept.path),
                    track(2L, deleted.path),
                    track(3L, unmounted.path),
                    track(4L, "https://cdn.example.com/stream.flac")
                )
            )

            scanner.pruneMissingFiles()

            val remainingIds = trackDao.getAllTracksList().map { it.id }.sorted()
            assertEquals(listOf(1L, 3L, 4L), remainingIds)
        } finally {
            db.close()
            scope.cancel()
        }
    }
}
