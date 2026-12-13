package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.PrimaryKey

@Immutable
@Entity(tableName = "extensions")
data class ExtensionItem(
    @PrimaryKey val id: String,
    val name: String,
    val version: String,
    val author: String = "obsidianapp",
    val description: String,
    val repoUrl: String,
    val isEnabled: Boolean = true,
    val isInstalled: Boolean = true,
    val capabilities: String, // comma-separated capabilities: e.g. "spotify, download, metadata, lyrics"
    val pingMs: Int = 20,
    val sourceProvider: String = "Obsidian Registry",
    val isOfficial: Boolean = true,
    val downloadUrl: String = "",
    val category: String = "downloader",
    val iconUrl: String? = null,
    val sha256: String = "",
    val displayName: String = name,
    val minAppVersion: String = "2.0.0"
) {
    val resolvedDisplayName: String
        get() = displayName.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: name.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: id.trim().ifBlank { "Unknown Extension" }

    val isCatalogOnlySflx: Boolean
        get() = downloadUrl.endsWith(".sflx", ignoreCase = true) || repoUrl.endsWith(".sflx", ignoreCase = true)

    fun isCompatibleWithApp(appVersionName: String): Boolean {
        return ExtensionRegistryEntry.compareVersions(appVersionName, minAppVersion) >= 0
    }
}
