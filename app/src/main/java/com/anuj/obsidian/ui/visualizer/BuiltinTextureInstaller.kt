package com.anuj.obsidian.ui.visualizer

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Unpacks bundled MilkDrop texture assets (`assets/milkdrop_textures/`) into
 * [MilkdropFileStructure.getBuiltinTexturesDirectory] on Dispatchers.IO.
 *
 * R4 guarantees:
 * - Installation is keyed on a deterministic SHA-256 manifest of sorted `(name, size, sha1)`
 *   of the bundled assets rather than `BuildConfig.VERSION_CODE`, so adding or editing a texture
 *   during development with the same `versionCode` always updates the installed copy.
 * - Any stale or removed files in the builtin textures folder that are not in the current asset
 *   set are deleted.
 * - The manifest marker is written to preferences ONLY when every valid asset file has been
 *   verified or copied to disk (`verifiedCount == validAssets.size`).
 * - Whenever any texture file is copied or deleted, [ProjectMGLSurfaceView.refreshAllTexturePaths]
 *   is invoked with `force = true` so live visualizer sessions rescan immediately.
 */
object BuiltinTextureInstaller {
    private const val TAG = "BuiltinTextureInstaller"
    private const val PREFS_NAME = "obsidian_milkdrop_prefs"
    private const val KEY_INSTALLED_MANIFEST_HASH = "builtin_textures_manifest_sha256"
    private const val ASSET_DIR = "milkdrop_textures"

    internal data class AssetTextureEntry(
        val name: String,
        val size: Long,
        val sha1Hex: String,
        val openStream: () -> InputStream
    )

    suspend fun ensureInstalled(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val targetDir = MilkdropFileStructure.getBuiltinTexturesDirectory(appCtx)
            targetDir.mkdirs()

            val rawAssetFiles = appCtx.assets.list(ASSET_DIR).orEmpty()
                .filter { isValidAssetFileName(it) }
                .sorted()

            if (rawAssetFiles.isEmpty()) {
                Log.w(TAG, "No bundled textures found in assets/$ASSET_DIR")
                return@withContext false
            }

            val entries = ArrayList<AssetTextureEntry>(rawAssetFiles.size)
            for (fileName in rawAssetFiles) {
                val (size, sha1) = computeStreamSizeAndSha1 {
                    appCtx.assets.open("$ASSET_DIR/$fileName")
                } ?: return@withContext false
                entries.add(
                    AssetTextureEntry(
                        name = fileName,
                        size = size,
                        sha1Hex = sha1,
                        openStream = { appCtx.assets.open("$ASSET_DIR/$fileName") }
                    )
                )
            }

            val changed = syncEntriesToDirectory(
                entries = entries,
                targetDir = targetDir,
                storedManifestHash = prefs.getString(KEY_INSTALLED_MANIFEST_HASH, null),
                onCommitManifestHash = { newHash ->
                    prefs.edit().putString(KEY_INSTALLED_MANIFEST_HASH, newHash).apply()
                }
            )

            if (changed) {
                ProjectMGLSurfaceView.refreshAllTexturePaths(force = true)
            }
            changed
        } catch (t: Throwable) {
            Log.w(TAG, "BuiltinTextureInstaller failed: ${t.message}")
            false
        }
    }

    internal fun isValidAssetFileName(fileName: String): Boolean {
        return fileName.isNotBlank() &&
            !fileName.startsWith(".") &&
            !fileName.endsWith(".tmp", ignoreCase = true) &&
            !fileName.contains("..") &&
            !fileName.contains('/') &&
            !fileName.contains('\\')
    }

    internal fun computeManifestHash(entries: List<AssetTextureEntry>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (entry in entries.sortedBy { it.name }) {
            val line = "${entry.name}:${entry.size}:${entry.sha1Hex}\n"
            md.update(line.toByteArray(Charsets.UTF_8))
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun computeStreamSizeAndSha1(open: () -> InputStream): Pair<Long, String>? {
        return runCatching {
            val md = MessageDigest.getInstance("SHA-1")
            var total = 0L
            val buf = ByteArray(16 * 1024)
            open().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    md.update(buf, 0, n)
                }
            }
            total to md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    /**
     * Synchronizes [entries] into [targetDir].
     * Returns true if at least one file was copied or deleted on disk.
     * Invokes [onCommitManifestHash] ONLY when every entry in [entries] is verified on disk
     * and no extra stale files remain.
     */
    internal fun syncEntriesToDirectory(
        entries: List<AssetTextureEntry>,
        targetDir: File,
        storedManifestHash: String?,
        onCommitManifestHash: (String) -> Unit
    ): Boolean {
        targetDir.mkdirs()
        val sortedEntries = entries.sortedBy { it.name }
        val expectedNames = sortedEntries.mapTo(HashSet()) { it.name }
        val manifestHash = computeManifestHash(sortedEntries)

        var anyDiskChange = false

        // 1. Delete stale files or leftover temp files not present in the current asset manifest
        val existingFiles = targetDir.listFiles().orEmpty()
        for (file in existingFiles) {
            if (!file.isFile || file.name !in expectedNames) {
                if (runCatching { file.deleteRecursively() }.getOrDefault(false)) {
                    anyDiskChange = true
                }
            }
        }

        // Fast path: if manifest hash matches and every expected file exists with matching byte size
        if (!anyDiskChange && storedManifestHash == manifestHash) {
            val allMatchSize = sortedEntries.all { entry ->
                val f = File(targetDir, entry.name)
                f.isFile && f.length() == entry.size && entry.size > 0L
            }
            if (allMatchSize) {
                return false
            }
        }

        // 2. Verify or atomically copy each asset entry
        var verifiedCount = 0
        for (entry in sortedEntries) {
            val dest = File(targetDir, entry.name)
            if (dest.isFile && dest.length() == entry.size && entry.size > 0L) {
                val diskInfo = computeStreamSizeAndSha1 { dest.inputStream() }
                if (diskInfo != null && diskInfo.first == entry.size && diskInfo.second == entry.sha1Hex) {
                    verifiedCount++
                    continue
                }
            }

            val tmp = File(targetDir, ".${entry.name}.tmp")
            try {
                entry.openStream().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                if (tmp.length() <= 0L) {
                    tmp.delete()
                    continue
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                if (dest.isFile && dest.length() == entry.size) {
                    verifiedCount++
                    anyDiskChange = true
                }
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                Log.w(TAG, "Failed extracting bundled texture ${entry.name}: ${t.message}")
            }
        }

        // 3. Only commit marker when EVERY single asset file succeeded
        if (verifiedCount == sortedEntries.size) {
            onCommitManifestHash(manifestHash)
            if (anyDiskChange) {
                Log.i(TAG, "Synced $verifiedCount bundled MilkDrop textures to ${targetDir.absolutePath}")
            }
        } else {
            Log.w(
                TAG,
                "Incomplete builtin texture install ($verifiedCount/${sortedEntries.size}); marker not committed so next run will retry"
            )
        }

        return anyDiskChange
    }
}
