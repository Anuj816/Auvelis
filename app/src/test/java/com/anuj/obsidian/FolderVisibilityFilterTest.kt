package com.anuj.obsidian

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.repository.SettingsRepository
import com.anuj.obsidian.ui.viewmodel.ViewModelLibraryFlows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FolderVisibilityFilterTest {

    private fun makeTrack(
        id: Long,
        title: String,
        path: String
    ): DownloadedTrack = DownloadedTrack(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationSeconds = 180,
        localFilePath = path,
        providerSource = if (path.isBlank()) "youtube" else "local"
    )

    @Test
    fun settingsRepository_persistsAndRestoresHiddenFoldersNormalized() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val prefsName = "obsidian_settings"
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()

            val repo = SettingsRepository(context, db.trackDao(), scope)
            assertTrue(repo.settings.value.hiddenLibraryFolders.isEmpty())

            repo.toggleFolderVisibility("/storage/emulated/0/Podcasts/")
            assertTrue("/storage/emulated/0/Podcasts" in repo.settings.value.hiddenLibraryFolders)

            // Reload fresh instance from SharedPreferences to verify persistence & normalization
            val reloaded = SettingsRepository(context, db.trackDao(), scope)
            assertEquals(setOf("/storage/emulated/0/Podcasts"), reloaded.settings.value.hiddenLibraryFolders)

            reloaded.setFolderVisibility("/storage/emulated/0/Ringtones", visible = false)
            assertEquals(2, reloaded.settings.value.hiddenLibraryFolders.size)

            reloaded.toggleFolderVisibility("/storage/emulated/0/Podcasts")
            assertEquals(setOf("/storage/emulated/0/Ringtones"), reloaded.settings.value.hiddenLibraryFolders)

            reloaded.showAllHiddenFolders()
            assertTrue(reloaded.settings.value.hiddenLibraryFolders.isEmpty())
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun libraryFlows_visibleTracksAndDetectedDetailsRespectFolderBoundariesAndShowAll() {
        val tracks = listOf(
            makeTrack(1L, "Keep Music", "/storage/emulated/0/Music/keep.flac"),
            makeTrack(2L, "Hide Podcast", "/storage/emulated/0/Podcasts/Episode1/ep1.mp3"),
            makeTrack(3L, "Keep Sibling Prefix", "/storage/emulated/0/PodcastsExtra/song.mp3"),
            makeTrack(4L, "Online Stream", "")
        )
        val hidden = setOf("/storage/emulated/0/Podcasts")

        val visible = ViewModelLibraryFlows.visibleTracks(tracks, hidden)
        assertEquals(listOf(1L, 3L, 4L), visible.map { it.id })

        val details = ViewModelLibraryFlows.buildDetectedFolderDetails(
            list = tracks,
            linkedFolders = listOf("/storage/emulated/0/Podcasts" to "Podcasts"),
            hiddenFolders = hidden
        )
        val podcastsEntry = details.firstOrNull { it.identifier == "/storage/emulated/0/Podcasts" }
        assertTrue(podcastsEntry != null && podcastsEntry.isHidden)
        assertEquals(1, podcastsEntry?.trackCount)

        val siblingEntry = details.firstOrNull { it.identifier == "/storage/emulated/0/PodcastsExtra" }
        assertTrue(siblingEntry != null && !siblingEntry.isHidden)
        assertEquals(1, siblingEntry?.trackCount)
    }
}
