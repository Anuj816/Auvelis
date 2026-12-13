package com.anuj.obsidian.di

import android.content.Context
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.ui.player.AudioOffloadController
import com.anuj.obsidian.ui.player.AudioPlayerManager
import com.anuj.obsidian.ui.player.ObsidianMediaItemFactory
import com.anuj.obsidian.ui.player.PlayerErrorRecoveryCoordinator
import kotlinx.coroutines.CoroutineScope

/**
 * Constructor-injectable dependency container for Obsidian application-scoped services.
 * Enables clean dependency inversion and isolated testing without heavyweight DI codegen overhead.
 */
interface ObsidianAppContainer {
    val applicationScope: CoroutineScope
    val database: AppDatabase
    val repository: ObsidianRepository
    val playerManager: AudioPlayerManager
    val initializedPlayerManagerOrNull: AudioPlayerManager?
        get() = null
    val initializedRepositoryOrNull: ObsidianRepository?
        get() = null
    val mediaItemFactory: ObsidianMediaItemFactory
    val offloadController: AudioOffloadController
    val errorRecoveryCoordinator: PlayerErrorRecoveryCoordinator
}

class DefaultObsidianAppContainer(
    private val context: Context,
    override val applicationScope: CoroutineScope
) : ObsidianAppContainer {

    override val database: AppDatabase by lazy {
        AppDatabase.getDatabase(context, applicationScope)
    }

    private val repositoryLazy = lazy {
        ObsidianRepository(
            context = context,
            trackDao = database.trackDao(),
            extensionDao = database.extensionDao(),
            downloadDao = database.downloadDao(),
            searchHistoryDao = database.searchHistoryDao(),
            playlistDao = database.playlistDao(),
            listeningStatsDao = database.listeningStatsDao(),
            cachedLyricDao = database.cachedLyricDao(),
            scope = applicationScope,
            playedSongHistoryDao = database.playedSongHistoryDao()
        )
    }

    override val repository: ObsidianRepository
        get() = repositoryLazy.value

    override val initializedRepositoryOrNull: ObsidianRepository?
        get() = if (repositoryLazy.isInitialized()) repositoryLazy.value else null

    private val playerManagerLazy = lazy {
        AudioPlayerManager(context, applicationScope)
    }

    override val playerManager: AudioPlayerManager
        get() = playerManagerLazy.value

    override val initializedPlayerManagerOrNull: AudioPlayerManager?
        get() = if (playerManagerLazy.isInitialized()) playerManagerLazy.value else null

    override val mediaItemFactory: ObsidianMediaItemFactory
        get() = ObsidianMediaItemFactory

    override val offloadController: AudioOffloadController
        get() = AudioOffloadController

    override val errorRecoveryCoordinator: PlayerErrorRecoveryCoordinator
        get() = PlayerErrorRecoveryCoordinator
}
