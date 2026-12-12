package com.anuj.obsidian.data.remote.github

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.anuj.obsidian.BuildConfig
import com.anuj.obsidian.data.remote.ObsidianHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@androidx.compose.runtime.Immutable
data class GitHubReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

@androidx.compose.runtime.Immutable
data class GitHubReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val body: String,
    val htmlUrl: String,
    val publishedAt: String,
    val isPreRelease: Boolean,
    val assets: List<GitHubReleaseAsset>,
    val matchedApkAsset: GitHubReleaseAsset?
)

@androidx.compose.runtime.Immutable
data class GitHubUpdateConfig(
    val repoSlug: String = "",
    val includePreReleases: Boolean = false,
    val lastCheckedMs: Long = 0L,
    val lastKnownTag: String = "",
    val lastKnownUrl: String = ""
)

sealed class GitHubUpdateCheckResult {
    data class UpdateAvailable(
        val release: GitHubReleaseInfo,
        val currentVersion: String
    ) : GitHubUpdateCheckResult()

    data class UpToDate(
        val release: GitHubReleaseInfo,
        val currentVersion: String
    ) : GitHubUpdateCheckResult()

    data class Error(val message: String) : GitHubUpdateCheckResult()
}

/**
 * Queries the GitHub Releases API for app updates, compares semantic versions against
 * [BuildConfig.VERSION_NAME], matches the best APK asset for the device's CPU ABI, and opens
 * validated `https://github.com` URLs in the user's browser (zero restricted permissions, no DCL).
 */
object GitHubUpdateManager {

    /**
     * Developer-configured GitHub repository (`"owner/repo"` or full `https://github.com/owner/repo` URL).
     * Set this once before publishing releases so users can update with 1 tap without seeing repo settings.
     */
    const val DEFAULT_GITHUB_REPO: String = "Anuj816/obsidian-music-player-"

    private const val PREFS_NAME = "obsidian_github_updates_prefs"
    private const val KEY_INCLUDE_PRERELEASES = "include_prereleases"
    private const val KEY_LAST_CHECKED_MS = "last_checked_ms"
    private const val KEY_LAST_KNOWN_TAG = "last_known_tag"
    private const val KEY_LAST_KNOWN_URL = "last_known_url"

    private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}$")
    private val TRUSTED_GITHUB_HOSTS = setOf(
        "github.com",
        "www.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun resolveConfiguredRepo(overrideRepo: String = ""): String? {
        val candidate = overrideRepo.ifBlank { DEFAULT_GITHUB_REPO }
        return normalizeRepoSlug(candidate)
    }

    fun loadConfig(context: Context): GitHubUpdateConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return GitHubUpdateConfig(
            repoSlug = resolveConfiguredRepo().orEmpty(),
            includePreReleases = prefs.getBoolean(KEY_INCLUDE_PRERELEASES, false),
            lastCheckedMs = prefs.getLong(KEY_LAST_CHECKED_MS, 0L),
            lastKnownTag = prefs.getString(KEY_LAST_KNOWN_TAG, "")?.trim().orEmpty(),
            lastKnownUrl = prefs.getString(KEY_LAST_KNOWN_URL, "")?.trim().orEmpty()
        )
    }

    fun savePreReleasePreference(context: Context, includePreReleases: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_INCLUDE_PRERELEASES, includePreReleases)
            .apply()
    }

    /**
     * Accepts `"owner/repo"`, `"https://github.com/owner/repo"`, `"github.com/owner/repo/releases"`,
     * or `"owner/repo.git"` and returns canonical `"owner/repo"`, or `null` if invalid/unsafe.
     */
    fun normalizeRepoSlug(rawInput: String): String? {
        var cleaned = rawInput.trim()
        if (cleaned.isEmpty()) return null
        cleaned = cleaned
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        if (cleaned.startsWith("github.com/", ignoreCase = true)) {
            cleaned = cleaned.substringAfter("/")
        }
        cleaned = cleaned.trim('/')
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val owner = parts[0]
        val repo = parts[1].removeSuffix(".git")
        if (owner == "." || owner == ".." || repo == "." || repo == "..") return null
        val candidate = "$owner/$repo"
        return if (REPO_SLUG_REGEX.matches(candidate)) candidate else null
    }

    fun buildReleasesPageUrl(repoSlug: String): String? {
        val normalized = normalizeRepoSlug(repoSlug) ?: return null
        return "https://github.com/$normalized/releases"
    }

    fun isTrustedGitHubUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        val afterScheme = trimmed.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return host in TRUSTED_GITHUB_HOSTS
    }

    /**
     * Compares two semantic version strings (e.g. `"v2.7.0"` vs `"2.6.1"`, `"2.6.2-rc1"` vs `"2.6.2"`).
     * Returns > 0 if [latestVersion] is newer than [currentVersion], 0 if equal, < 0 if older.
     */
    fun compareVersions(latestVersion: String, currentVersion: String): Int {
        val latestClean = latestVersion.trim().removePrefix("v").removePrefix("V")
        val currentClean = currentVersion.trim().removePrefix("v").removePrefix("V")
        if (latestClean.isEmpty() && currentClean.isEmpty()) return 0
        if (latestClean.isEmpty()) return -1
        if (currentClean.isEmpty()) return 1

        val latestCoreStr = latestClean.substringBefore('-').substringBefore('+')
        val currentCoreStr = currentClean.substringBefore('-').substringBefore('+')
        val latestPre = latestClean.substringAfter('-', "").substringBefore('+')
        val currentPre = currentClean.substringAfter('-', "").substringBefore('+')

        val latestParts = latestCoreStr.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val currentParts = currentCoreStr.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(latestParts.size, currentParts.size)

        for (i in 0 until maxLen) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l.compareTo(c)
        }

        // Same numeric core: stable release > prerelease
        if (latestPre.isEmpty() && currentPre.isNotEmpty()) return 1
        if (latestPre.isNotEmpty() && currentPre.isEmpty()) return -1
        return latestPre.compareTo(currentPre, ignoreCase = true)
    }

    private val DEBUG_APK_TOKEN_REGEX = Regex("(debug|androidtest)", RegexOption.IGNORE_CASE)
    private val RELEASE_APK_TOKEN_REGEX = Regex("(^|[-_.\\s])release([-_.\\s]|$)", RegexOption.IGNORE_CASE)

    internal fun isDebugApkAsset(assetName: String): Boolean {
        val trimmed = assetName.trim()
        if (!trimmed.endsWith(".apk", ignoreCase = true)) return false
        val stem = trimmed.substring(0, trimmed.length - 4)
        return DEBUG_APK_TOKEN_REGEX.containsMatchIn(stem)
    }

    internal fun isReleaseApkAsset(assetName: String): Boolean {
        val trimmed = assetName.trim()
        if (!trimmed.endsWith(".apk", ignoreCase = true)) return false
        val stem = trimmed.substring(0, trimmed.length - 4)
        return RELEASE_APK_TOKEN_REGEX.containsMatchIn(stem) && !isDebugApkAsset(trimmed)
    }

    fun selectBestApkAsset(
        assets: List<GitHubReleaseAsset>,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()
    ): GitHubReleaseAsset? {
        val apkAssets = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) &&
                isTrustedGitHubUrl(it.downloadUrl) &&
                !isDebugApkAsset(it.name)
        }
        if (apkAssets.isEmpty()) return null

        // Prioritize explicit *-release.apk builds ahead of generic unsigned/untagged APKs within each tier.
        val prioritizedAssets = apkAssets.sortedByDescending { asset ->
            if (isReleaseApkAsset(asset.name)) 1 else 0
        }

        for (abi in supportedAbis) {
            val normalizedAbi = abi.lowercase(Locale.ROOT)
            val directMatch = prioritizedAssets.firstOrNull {
                it.name.lowercase(Locale.ROOT).contains(normalizedAbi)
            }
            if (directMatch != null) return directMatch
        }

        val universal = prioritizedAssets.firstOrNull {
            val lower = it.name.lowercase(Locale.ROOT)
            lower.contains("universal") || lower.contains("all")
        }
        if (universal != null) return universal

        // Prefer an APK without another architecture name if available, otherwise highest-priority release APK
        val knownArchTokens = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        return prioritizedAssets.firstOrNull { asset ->
            val lower = asset.name.lowercase(Locale.ROOT)
            knownArchTokens.none { token -> lower.contains(token) }
        } ?: prioritizedAssets.first()
    }

    fun parseReleaseObject(
        obj: JSONObject,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()
    ): GitHubReleaseInfo? {
        if (obj.optBoolean("draft", false)) return null
        val tagName = obj.optString("tag_name").trim()
        val htmlUrl = obj.optString("html_url").trim()
        if (tagName.isEmpty() || !isTrustedGitHubUrl(htmlUrl)) return null

        val releaseName = obj.optString("name").trim().ifBlank { tagName }
        val body = obj.optString("body").trim()
        val publishedAt = obj.optString("published_at").trim().substringBefore('T')
        val isPreRelease = obj.optBoolean("prerelease", false)

        val assetsArray = obj.optJSONArray("assets") ?: JSONArray()
        val assets = ArrayList<GitHubReleaseAsset>(assetsArray.length())
        for (i in 0 until assetsArray.length()) {
            val a = assetsArray.optJSONObject(i) ?: continue
            val name = a.optString("name").trim()
            val url = a.optString("browser_download_url").trim()
            val size = a.optLong("size", 0L).coerceAtLeast(0L)
            if (name.isNotBlank() && isTrustedGitHubUrl(url)) {
                assets.add(GitHubReleaseAsset(name = name, downloadUrl = url, sizeBytes = size))
            }
        }

        return GitHubReleaseInfo(
            tagName = tagName,
            releaseName = releaseName,
            body = body,
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            isPreRelease = isPreRelease,
            assets = assets,
            matchedApkAsset = selectBestApkAsset(assets, supportedAbis)
        )
    }

    fun parseReleasesArray(
        rawJson: String,
        includePreReleases: Boolean,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()
    ): GitHubReleaseInfo? {
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val parsed = parseReleaseObject(obj, supportedAbis) ?: continue
            if (!includePreReleases && parsed.isPreRelease) continue
            return parsed
        }
        return null
    }

    suspend fun checkForUpdates(
        context: Context,
        includePreReleases: Boolean,
        repoOverride: String = "",
        currentVersion: String = BuildConfig.VERSION_NAME
    ): GitHubUpdateCheckResult = withContext(Dispatchers.IO) {
        savePreReleasePreference(context, includePreReleases)
        val slug = resolveConfiguredRepo(repoOverride)
            ?: return@withContext GitHubUpdateCheckResult.Error(
                "Automatic update checking is not linked to a release channel in this build yet."
            )

        val apiUrl = if (includePreReleases) {
            "https://api.github.com/repos/$slug/releases?per_page=10"
        } else {
            "https://api.github.com/repos/$slug/releases/latest"
        }

        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "AuvelisAudio/$currentVersion")
            .get()
            .build()

        try {
            ObsidianHttpClient.baseClient.newCall(request).execute().use { response ->
                val code = response.code
                val bodyStr = response.body?.string().orEmpty()

                if (code == 404) {
                    return@withContext GitHubUpdateCheckResult.Error(
                        if (includePreReleases) {
                            "No releases are published yet. Please check again later."
                        } else {
                            "No stable update has been published yet. Try enabling Early Access Builds."
                        }
                    )
                }
                if (code == 403 || code == 429) {
                    return@withContext GitHubUpdateCheckResult.Error(
                        "Update check limit reached temporarily. Please try again in a few minutes."
                    )
                }
                if (!response.isSuccessful || bodyStr.isBlank()) {
                    return@withContext GitHubUpdateCheckResult.Error(
                        "Could not check for updates (HTTP $code)."
                    )
                }

                val release = if (includePreReleases) {
                    parseReleasesArray(bodyStr, includePreReleases = true)
                } else {
                    runCatching { JSONObject(bodyStr) }.getOrNull()?.let { parseReleaseObject(it) }
                } ?: return@withContext GitHubUpdateCheckResult.Error(
                    "No valid published releases found in '$slug'."
                )

                val now = System.currentTimeMillis()
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_CHECKED_MS, now)
                    .putString(KEY_LAST_KNOWN_TAG, release.tagName)
                    .putString(KEY_LAST_KNOWN_URL, release.htmlUrl)
                    .apply()

                if (compareVersions(release.tagName, currentVersion) > 0) {
                    GitHubUpdateCheckResult.UpdateAvailable(release, currentVersion)
                } else {
                    GitHubUpdateCheckResult.UpToDate(release, currentVersion)
                }
            }
        } catch (_: ObsidianHttpClient.OfflineFastFailException) {
            GitHubUpdateCheckResult.Error(
                "Offline Mode is active or the device has no internet connection."
            )
        } catch (e: Exception) {
            GitHubUpdateCheckResult.Error(
                "Could not reach GitHub: ${e.message ?: "network error"}"
            )
        }
    }

    fun openTrustedUrlInBrowser(context: Context, url: String): Boolean {
        if (!isTrustedGitHubUrl(url)) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "Unknown size"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            "${com.anuj.obsidian.util.formatFixed(mb, 1)} MB"
        } else {
            val kb = (bytes / 1024.0).coerceAtLeast(1.0)
            "${com.anuj.obsidian.util.formatFixed(kb, 0)} KB"
        }
    }
}
