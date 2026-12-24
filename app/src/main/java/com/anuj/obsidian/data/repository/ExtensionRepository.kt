package com.anuj.obsidian.data.repository

import android.util.Log
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.local.ExtensionDao
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.remote.ExtensionRegistryService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * ExtensionRepository: Manages streaming/metadata provider extensions, Obsidian registry sync,
 * installing, enabling, disabling, and custom user extension additions.
 *
 * Honesty note: Remote `.sflx` packages in `registry.json` are catalog entries only; Obsidian does not
 * execute arbitrary `.sflx` scripts at runtime. Toggling an extension controls built-in Kotlin provider
 * routing for search, metadata, and stream resolution.
 */
class ExtensionRepository(
    private val extensionDao: ExtensionDao
) {
    val extensions: Flow<List<ExtensionItem>> = extensionDao.getAllExtensions()

    suspend fun autoUpdateExtensions(
        customRepoUrls: List<String> = emptyList(),
        forceRefresh: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        try {
            val result = ExtensionRegistryService.fetchRegistryWithResult(
                customRepoUrls = customRepoUrls,
                forceRefresh = forceRefresh
            )
            syncRegistryEntries(result.entries)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ExtensionRepository.autoUpdateExtensions")
            Log.e("ExtensionRepo", "Failed to fetch remote registry", e)
            0
        }
    }

    /**
     * Synchronizes already-fetched registry entries into Room without re-fetching the network.
     *
     * - Loads existing records in a single query.
     * - Preserves each existing extension's `isEnabled` and `isInstalled` flags so registry
     *   metadata refreshes never silently re-enable an extension that was disabled.
     * - Compares candidate vs. existing record and skips unchanged rows completely so Room
     *   performs zero unnecessary writes and emits zero spurious Flow updates.
     */
    suspend fun syncRegistryEntries(
        entries: List<com.anuj.obsidian.data.model.ExtensionRegistryEntry>
    ): Int = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext 0

        try {
            val existingById = extensionDao.getAllExtensionsDirect().associateBy { it.id }
            val toInsert = mutableListOf<ExtensionItem>()
            val toUpdate = mutableListOf<ExtensionItem>()
            val seenIds = HashSet<String>(entries.size)

            for (entry in entries) {
                val id = entry.id.trim()
                if (id.isBlank() || !seenIds.add(id)) continue

                val displayName = entry.resolvedDisplayName
                val providerName = resolveProviderName(id, displayName)
                val capabilitiesStr = entry.tags.joinToString(", ").ifBlank { entry.category }
                val existing = existingById[id]

                if (existing == null) {
                    toInsert.add(
                        ExtensionItem(
                            id = id,
                            name = displayName,
                            displayName = displayName,
                            version = entry.version,
                            author = entry.author,
                            description = entry.description,
                            repoUrl = entry.downloadUrl,
                            isEnabled = entry.isCompatibleWithApp(com.anuj.obsidian.BuildConfig.VERSION_NAME),
                            isInstalled = true,
                            capabilities = capabilitiesStr,
                            pingMs = Random.nextInt(15, 45),
                            sourceProvider = providerName,
                            isOfficial = id in OFFICIAL_EXTENSION_IDS,
                            downloadUrl = entry.downloadUrl,
                            category = entry.category,
                            iconUrl = entry.iconUrl,
                            sha256 = entry.sha256,
                            minAppVersion = entry.minAppVersion
                        )
                    )
                } else {
                    val candidate = existing.copy(
                        name = displayName,
                        displayName = displayName,
                        version = entry.version.ifBlank { existing.version },
                        author = entry.author.ifBlank { existing.author },
                        description = entry.description.ifBlank { existing.description },
                        repoUrl = entry.downloadUrl.ifBlank { existing.repoUrl },
                        capabilities = capabilitiesStr.ifBlank { existing.capabilities },
                        isEnabled = existing.isEnabled,
                        isInstalled = existing.isInstalled,
                        sourceProvider = providerName,
                        downloadUrl = entry.downloadUrl.ifBlank { existing.downloadUrl },
                        category = entry.category.ifBlank { existing.category },
                        iconUrl = entry.iconUrl ?: existing.iconUrl,
                        sha256 = entry.sha256.ifBlank { existing.sha256 },
                        minAppVersion = entry.minAppVersion.ifBlank { existing.minAppVersion }
                    )
                    if (candidate != existing) {
                        toUpdate.add(candidate)
                    }
                }
            }

            if (toInsert.isNotEmpty()) {
                extensionDao.insertExtensions(toInsert)
            }
            if (toUpdate.isNotEmpty()) {
                extensionDao.updateExtensions(toUpdate)
            }
            toInsert.size + toUpdate.size
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ObsidianCrashLogger.logException(e, "ExtensionRepository.syncRegistryEntries")
            Log.e("ExtensionRepo", "Failed to synchronize registry entries", e)
            0
        }
    }

    private val OFFICIAL_EXTENSION_IDS = setOf(
        "spotify-web", "amazon", "apple-music", "soundcloud", "ytmusic-spotiflac",
        "deezer", "qobuz-web", "tidal-web", "jiosaavn", "bugs-music", "melon-music", "genie-music"
    )

    private fun resolveProviderName(id: String, fallbackDisplayName: String): String = when (id) {
        "spotify-web" -> "Spotify Web"
        "amazon" -> "Amazon Music"
        "apple-music" -> "Apple Music"
        "soundcloud" -> "SoundCloud"
        "ytmusic-spotiflac" -> "YouTube Music"
        "deezer" -> "Deezer"
        "qobuz-web" -> "Qobuz"
        "tidal-web" -> "Tidal"
        "jiosaavn" -> "JioSaavn"
        "bugs-music" -> "Bugs Music"
        "melon-music" -> "Melon Music"
        "genie-music" -> "Genie Music"
        else -> fallbackDisplayName
    }

    suspend fun toggleExtension(extension: ExtensionItem): Boolean = withContext(Dispatchers.IO) {
        val current = extensionDao.getExtensionById(extension.id) ?: extension
        val nextEnabled = !current.isEnabled
        val nextInstalled = if (nextEnabled) true else current.isInstalled
        val updated = current.copy(isEnabled = nextEnabled, isInstalled = nextInstalled)
        if (updated == current) return@withContext false
        extensionDao.updateExtension(updated)
        true
    }

    suspend fun setOnlyProviderEnabled(providerId: String): Boolean = withContext(Dispatchers.IO) {
        val normalizedTarget = providerId.trim()
        if (normalizedTarget.isBlank()) return@withContext false
        val all = extensionDao.getAllExtensionsDirect()
        if (all.isEmpty()) return@withContext false
        val toUpdate = mutableListOf<ExtensionItem>()
        for (ext in all) {
            val isTarget = ext.id.equals(normalizedTarget, ignoreCase = true)
            val updated = if (isTarget) {
                ext.copy(isEnabled = true, isInstalled = true)
            } else {
                ext.copy(isEnabled = false)
            }
            if (updated != ext) {
                toUpdate.add(updated)
            }
        }
        if (toUpdate.isEmpty()) return@withContext false
        extensionDao.updateExtensions(toUpdate)
        true
    }

    suspend fun installExtension(extension: ExtensionItem): Boolean = withContext(Dispatchers.IO) {
        val existing = extensionDao.getExtensionById(extension.id)
        val updated = extension.copy(
            name = extension.resolvedDisplayName,
            displayName = extension.resolvedDisplayName,
            isInstalled = true,
            isEnabled = extension.isEnabled
        )
        if (existing != null && existing == updated) return@withContext false
        extensionDao.insertExtension(updated)
        true
    }

    suspend fun uninstallExtension(extension: ExtensionItem): Boolean = withContext(Dispatchers.IO) {
        val current = extensionDao.getExtensionById(extension.id) ?: extension
        if (!current.isInstalled && !current.isEnabled) return@withContext false
        val updated = current.copy(isInstalled = false, isEnabled = false)
        extensionDao.updateExtension(updated)
        true
    }

    suspend fun addCustomExtension(name: String, repoUrl: String, author: String, description: String) = withContext(Dispatchers.IO) {
        val id = "ext.custom." + System.currentTimeMillis()
        val cleanName = name.trim().ifBlank { "Custom Provider" }
        val item = ExtensionItem(
            id = id,
            name = cleanName,
            displayName = cleanName,
            version = "1.0.0",
            author = author.ifBlank { "Custom Developer" },
            description = description.ifBlank { "Custom metadata/stream catalog entry." },
            repoUrl = repoUrl,
            isEnabled = true,
            isInstalled = true,
            capabilities = "Custom Provider, Search",
            pingMs = Random.nextInt(20, 60),
            sourceProvider = cleanName,
            isOfficial = false,
            minAppVersion = "2.0.0"
        )
        extensionDao.insertExtension(item)
    }
}
