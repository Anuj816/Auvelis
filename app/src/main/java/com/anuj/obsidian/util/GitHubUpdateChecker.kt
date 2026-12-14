package com.anuj.obsidian.util

import android.content.Context
import android.content.pm.PackageManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.regex.Pattern

/**
 * Result of a GitHub update check. Non-null only when a newer release is available.
 */
data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val downloadUrl: String,
    val htmlUrl: String,
    val releaseNotes: String?,
    val isMandatory: Boolean = false
)

/**
 * Checks GitHub Releases for a newer version of Auvelis.
 *
 * Uses the public GitHub Releases API (no auth required, subject to rate limits).
 * Comparison is done on the installed [PackageManager] versionName vs the latest release tag.
 *
 * The caller is responsible for running this off the main thread.
 */
object GitHubUpdateChecker {
    private const val REPO = "Anuj816/Auvelis"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val USER_AGENT = "Auvelis/UpdateChecker"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000

    private val VERSION_REGEX = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)")

    /**
     * Returns [GitHubReleaseInfo] if a newer release exists on GitHub, otherwise null.
     * Throws on network/parse errors (caller should catch and log).
     */
    fun checkForUpdates(context: Context): GitHubReleaseInfo? {
        val packageInfo = try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        val currentVersion = packageInfo.versionName ?: return null
        if (currentVersion.isBlank()) {
            return null
        }

        val connection = URL(API_URL).openConnection() as HttpURLConnection
        connection.apply {
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
        }

        return try {
            val code = connection.responseCode
            if (code != 200) {
                throw RuntimeException("GitHub API returned HTTP $code")
            }
            val body = BufferedReader(InputStreamReader(connection.inputStream, "UTF-8")).use { it.readText() }
            parseLatestRelease(body, currentVersion)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseLatestRelease(json: String, currentVersion: String): GitHubReleaseInfo? {
        val tagName = extractJsonString(json, "tag_name") ?: return null
        val htmlUrl = extractJsonString(json, "html_url") ?: return null
        val releaseNotes = extractJsonString(json, "body")
        val downloadUrl = extractLatestAssetBrowserDownloadUrl(json) ?: htmlUrl

        val releaseVersion = stripVersionPrefix(tagName)
        if (releaseVersion.isBlank() || releaseVersion == currentVersion) {
            return null
        }

        // Only notify if the release is strictly newer (semver compare).
        if (!isNewerThan(releaseVersion, currentVersion)) {
            return null
        }

        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = releaseVersion,
            downloadUrl = downloadUrl,
            htmlUrl = htmlUrl,
            releaseNotes = releaseNotes
        )
    }

    private fun stripVersionPrefix(tag: String): String {
        return tag.trim().removePrefix("v").removePrefix("V")
    }

    private fun isNewerThan(candidate: String, current: String): Boolean {
        val c = parseSemver(candidate)
        val cur = parseSemver(current)
        if (c == null || cur == null) {
            return candidate != current
        }
        return when {
            c.first != cur.first -> c.first > cur.first
            c.second != cur.second -> c.second > cur.second
            else -> c.third > cur.third
        }
    }

    private fun parseSemver(v: String): Triple<Int, Int, Int>? {
        val m = VERSION_REGEX.matcher(v)
        return if (m.find()) {
            Triple(m.group(1).toInt(), m.group(2).toInt(), m.group(3).toInt())
        } else {
            null
        }
    }

    /**
     * Extracts the browser_download_url of the first asset (prefers an .apk).
     */
    private fun extractLatestAssetBrowserDownloadUrl(json: String): String? {
        val assetsIdx = indexOfKey(json, "\"assets\"")
        if (assetsIdx < 0) {
            return null
        }
        var apkUrl: String? = null
        var firstUrl: String? = null
        var pos = assetsIdx
        while (true) {
            val urlIdx = indexOfKey(json, "\"browser_download_url\"", pos)
            if (urlIdx < 0) {
                break
            }
            val u = extractJsonStringValue(json, urlIdx)
            if (u != null) {
                if (firstUrl == null) {
                    firstUrl = u
                }
                if (u.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = u
                    break
                }
            }
            pos = urlIdx + 1
        }
        return apkUrl ?: firstUrl
    }

    private fun extractJsonString(json: String, key: String): String? {
        val idx = indexOfKey(json, "\"$key\"")
        if (idx < 0) {
            return null
        }
        return extractJsonStringValue(json, idx)
    }

    private fun extractJsonStringValue(json: String, keyIdx: Int): String? {
        var i = json.indexOf(':', keyIdx)
        if (i < 0) {
            return null
        }
        i = json.indexOf('"', i + 1)
        if (i < 0) {
            return null
        }
        val start = i + 1
        var end = start
        while (end < json.length) {
            val ch = json[end]
            if (ch == '\\') {
                end += 2
                continue
            }
            if (ch == '"') {
                break
            }
            end += 1
        }
        return if (end > start) {
            json.substring(start, end).replace("\\\"", "\"").replace("\\\\", "\\")
        } else {
            null
        }
    }

    private fun indexOfKey(json: String, key: String, fromIdx: Int = 0): Int {
        var idx = fromIdx
        while (true) {
            idx = json.indexOf(key, idx)
            if (idx < 0) {
                return -1
            }
            val prev = if (idx == 0) '\u0000' else json[idx - 1]
            val isKey = prev == '{' || prev == ',' || prev == ':' || Character.isWhitespace(prev)
            if (isKey) {
                return idx
            }
            idx += key.length
        }
    }
}
