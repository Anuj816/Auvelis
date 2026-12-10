package com.anuj.obsidian.data.model

import androidx.compose.runtime.Immutable

@Immutable
data class ExtensionRegistryEntry(
    val id: String,
    val name: String,
    val displayName: String = name,
    val version: String = "1.0.0",
    val author: String = "zarzet",
    val description: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
    val iconUrl: String? = null,
    val category: String = "integration", // downloader, metadata, lyrics, scrobble, regional
    val tags: List<String> = emptyList(),
    val downloads: Int = 1000,
    val updatedAt: String = "",
    val minAppVersion: String = "1.0.0"
) {
    val resolvedDisplayName: String
        get() = displayName.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: name.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: id.trim().ifBlank { "Unknown Extension" }

    val isCatalogOnlySflx: Boolean
        get() = downloadUrl.endsWith(".sflx", ignoreCase = true) || downloadUrl.isBlank()

    fun isCompatibleWithApp(appVersionName: String): Boolean {
        return compareVersions(appVersionName, minAppVersion) >= 0
    }

    companion object {
        fun compareVersions(currentVersion: String, requiredMinVersion: String): Int {
            val cleanCurrent = currentVersion.trim().removePrefix("v").removePrefix("V").substringBefore("-")
            val cleanRequired = requiredMinVersion.trim().removePrefix("v").removePrefix("V").substringBefore("-")
            if (cleanRequired.isBlank()) return 0
            val currentParts = cleanCurrent.split(".").map { it.toIntOrNull() ?: 0 }
            val requiredParts = cleanRequired.split(".").map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(currentParts.size, requiredParts.size)
            for (i in 0 until maxLen) {
                val c = currentParts.getOrElse(i) { 0 }
                val r = requiredParts.getOrElse(i) { 0 }
                if (c != r) return c.compareTo(r)
            }
            return 0
        }
    }
}
