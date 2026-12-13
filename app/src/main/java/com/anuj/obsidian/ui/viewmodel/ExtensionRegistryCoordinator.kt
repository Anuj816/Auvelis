package com.anuj.obsidian.ui.viewmodel

import com.anuj.obsidian.BuildConfig
import com.anuj.obsidian.data.model.AppSettings
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.ExtensionRegistryEntry
import com.anuj.obsidian.data.remote.ExtensionRegistryService
import com.anuj.obsidian.data.remote.MusicApiService
import com.anuj.obsidian.data.repository.ObsidianRepository
import com.anuj.obsidian.util.NetworkReachabilityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Modular coordinator for extension installation, provider selection, custom repositories,
 * and single-flight remote registry synchronization extracted from ObsidianViewModel.
 */
internal class ExtensionRegistryCoordinator(
    private val repository: ObsidianRepository,
    private val scope: CoroutineScope,
    private val settingsFlow: StateFlow<AppSettings>,
    private val allExtensionsFlow: StateFlow<List<ExtensionItem>>,
    private val isUpdatingExtensions: MutableStateFlow<Boolean>,
    private val registryEntries: MutableStateFlow<List<ExtensionRegistryEntry>>,
    private val isSyncingRegistry: MutableStateFlow<Boolean>,
    private val registrySyncError: MutableStateFlow<String?>,
    private val customRepos: MutableStateFlow<Set<String>>,
    private val fetchRegistry: suspend (List<String>, Boolean) -> com.anuj.obsidian.data.remote.RegistryFetchResult = { repos, force ->
        ExtensionRegistryService.fetchRegistryWithResult(customRepoUrls = repos, forceRefresh = force)
    },
    private val syncEntriesToStore: suspend (List<ExtensionRegistryEntry>) -> Int = { entries ->
        repository.syncRegistryEntries(entries)
    },
    private val isNetworkAvailableProvider: () -> Boolean = { NetworkReachabilityObserver.isNetworkAvailable }
) {
    private val syncMutex = Mutex()
    private var activeSyncJob: Job? = null

    fun toggleExtension(ext: ExtensionItem) {
        scope.launch {
            val changed = if (settingsFlow.value.singleProviderMode && !ext.isEnabled) {
                val updated = repository.setOnlyProviderEnabled(ext.id)
                repository.updateSettings { it.copy(preferredProviderId = ext.id) }
                updated || settingsFlow.value.preferredProviderId != ext.id
            } else {
                repository.toggleExtension(ext)
            }
            if (changed) {
                MusicApiService.invalidateEnabledExtensionsCache()
            }
        }
    }

    fun toggleExtensionEnabled(extId: String, enabled: Boolean) {
        val target = allExtensionsFlow.value.firstOrNull { it.id == extId } ?: return
        if (settingsFlow.value.singleProviderMode && enabled) {
            setPreferredProviderId(extId)
        } else if (target.isEnabled != enabled) {
            toggleExtension(target)
        }
    }

    fun setSingleProviderMode(enabled: Boolean) {
        val previous = settingsFlow.value.singleProviderMode
        if (previous != enabled) {
            repository.updateSettings { it.copy(singleProviderMode = enabled) }
            MusicApiService.invalidateEnabledExtensionsCache()
        }
        if (enabled) {
            val preferred = settingsFlow.value.preferredProviderId.ifBlank {
                allExtensionsFlow.value.firstOrNull { it.isEnabled && it.isInstalled }?.id ?: "jiosaavn"
            }
            if (settingsFlow.value.preferredProviderId != preferred) {
                repository.updateSettings { it.copy(preferredProviderId = preferred) }
                MusicApiService.invalidateEnabledExtensionsCache()
            }
            scope.launch {
                if (repository.setOnlyProviderEnabled(preferred)) {
                    MusicApiService.invalidateEnabledExtensionsCache()
                }
            }
        }
    }

    fun setPreferredProviderId(providerId: String) {
        val cleanId = providerId.trim()
        if (cleanId.isBlank()) return
        if (settingsFlow.value.preferredProviderId != cleanId) {
            repository.updateSettings { it.copy(preferredProviderId = cleanId) }
            MusicApiService.invalidateEnabledExtensionsCache()
        }
        if (settingsFlow.value.singleProviderMode) {
            scope.launch {
                if (repository.setOnlyProviderEnabled(cleanId)) {
                    MusicApiService.invalidateEnabledExtensionsCache()
                }
            }
        } else {
            val target = allExtensionsFlow.value.firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
            if (target != null && !target.isEnabled) {
                scope.launch {
                    if (repository.toggleExtension(target)) {
                        MusicApiService.invalidateEnabledExtensionsCache()
                    }
                }
            }
        }
    }

    fun installExtension(entry: ExtensionRegistryEntry) {
        scope.launch {
            val display = entry.resolvedDisplayName
            val item = ExtensionItem(
                id = entry.id,
                name = display,
                displayName = display,
                version = entry.version,
                minAppVersion = entry.minAppVersion.ifBlank { "2.0.0" },
                author = entry.author,
                description = entry.description,
                repoUrl = entry.downloadUrl,
                isEnabled = entry.isCompatibleWithApp(BuildConfig.VERSION_NAME),
                isInstalled = true,
                capabilities = entry.tags.joinToString(", "),
                sourceProvider = display,
                isOfficial = true,
                downloadUrl = entry.downloadUrl,
                category = entry.category,
                iconUrl = entry.iconUrl,
                sha256 = entry.sha256
            )
            if (repository.installExtension(item)) {
                MusicApiService.invalidateEnabledExtensionsCache()
            }
        }
    }

    fun uninstallExtension(ext: ExtensionItem) {
        scope.launch {
            if (repository.uninstallExtension(ext)) {
                MusicApiService.invalidateEnabledExtensionsCache()
            }
        }
    }

    fun importCustomSflx(name: String, author: String, description: String, capabilities: String) {
        scope.launch {
            repository.addCustomExtension(
                name = name.ifBlank { "Custom Extension" },
                repoUrl = capabilities,
                author = author.ifBlank { "User" },
                description = description
            )
            MusicApiService.invalidateEnabledExtensionsCache()
        }
    }

    fun autoUpdateExtensions(onComplete: (Int) -> Unit = {}) {
        if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) {
            onComplete(0)
            return
        }
        scope.launch {
            isUpdatingExtensions.value = true
            try {
                val fetchResult = fetchRegistry(customRepos.value.toList(), true)
                val count = if (fetchResult.entries.isNotEmpty()) {
                    syncEntriesToStore(fetchResult.entries)
                } else {
                    0
                }
                if (count > 0) {
                    MusicApiService.invalidateEnabledExtensionsCache()
                }
                onComplete(count)
            } finally {
                isUpdatingExtensions.value = false
            }
        }
    }

    fun syncRegistry(forceRefresh: Boolean = false) {
        if (settingsFlow.value.offlineMode || !isNetworkAvailableProvider()) {
            isSyncingRegistry.value = false
            return
        }
        scope.launch {
            val jobToAwait: Job = syncMutex.withLock {
                val existing = activeSyncJob
                if (existing != null && existing.isActive) {
                    if (!forceRefresh) {
                        // Single-flight reuse: do not spawn overlapping registry syncs on reconnect
                        return@withLock existing
                    }
                    existing.cancel()
                }
                scope.launch {
                    isSyncingRegistry.value = true
                    if (forceRefresh) {
                        registrySyncError.value = null
                    }
                    try {
                        val fetchResult = fetchRegistry(customRepos.value.toList(), forceRefresh)
                        registrySyncError.value = fetchResult.errorMessage
                        val updatedCount = if (fetchResult.entries.isNotEmpty()) {
                            syncEntriesToStore(fetchResult.entries)
                        } else {
                            0
                        }
                        if (updatedCount > 0) {
                            MusicApiService.invalidateEnabledExtensionsCache()
                        }
                        if (fetchResult.entries.isNotEmpty()) {
                            registryEntries.value = fetchResult.entries
                        } else {
                            val current = allExtensionsFlow.value.map { ext ->
                                ExtensionRegistryEntry(
                                    id = ext.id,
                                    name = ext.name,
                                    displayName = ext.resolvedDisplayName,
                                    version = ext.version,
                                    minAppVersion = ext.minAppVersion,
                                    author = ext.author,
                                    description = ext.description,
                                    downloadUrl = ext.downloadUrl.ifBlank { ext.repoUrl },
                                    sha256 = ext.sha256,
                                    iconUrl = ext.iconUrl,
                                    category = ext.category,
                                    tags = ext.capabilities.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                )
                            }
                            registryEntries.value = current
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        registrySyncError.value = "Registry sync failed: ${e.message ?: "Network error"}"
                        android.util.Log.w("ExtensionRegistryCoord", "syncRegistry failed: ${e.message}")
                    } finally {
                        isSyncingRegistry.value = false
                    }
                }.also { launched ->
                    activeSyncJob = launched
                }
            }
            jobToAwait.join()
        }
    }

    fun addCustomRepoUrl(url: String) {
        val clean = ExtensionRegistryService.normalizeRepoUrl(url)
        if (clean.isBlank()) return
        if (!clean.startsWith("https://", ignoreCase = true)) {
            registrySyncError.value = "Invalid repository URL: HTTPS is required"
            return
        }
        val alreadyPresent = customRepos.value.any { ExtensionRegistryService.normalizeRepoUrl(it) == clean }
        if (alreadyPresent) return
        customRepos.update { it + clean }
        repository.updateSettings { it.copy(customRepoUrl = customRepos.value.joinToString(",")) }
        ExtensionRegistryService.invalidateCache()
        syncRegistry(true)
    }

    fun removeCustomRepoUrl(url: String) {
        val targetNorm = ExtensionRegistryService.normalizeRepoUrl(url)
        val before = customRepos.value
        val after = before.filterNot { it == url || ExtensionRegistryService.normalizeRepoUrl(it) == targetNorm }.toSet()
        if (after == before) return
        customRepos.value = after
        repository.updateSettings { it.copy(customRepoUrl = after.joinToString(",")) }
        ExtensionRegistryService.invalidateCache()
        syncRegistry(true)
    }
}
