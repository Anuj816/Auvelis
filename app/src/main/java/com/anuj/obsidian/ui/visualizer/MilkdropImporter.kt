package com.anuj.obsidian.ui.visualizer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class ImportResult(
    val presets: Int,
    val textures: Int,
    val skipped: Int,
    val errors: List<String>,
    val ignored: Int = 0,
    val unchanged: Int = 0
)

/**
 * Safe, idempotent in-app importer for MilkDrop presets (.milk) and textures
 * (.jpg, .jpeg, .dds, .png, .tga, .bmp, .dib) from individual files, ZIP packs, or SAF folders.
 */
object MilkdropImporter {
    private const val TAG = "MilkdropImporter"
    private const val PREFS_NAME = "obsidian_milkdrop_prefs"
    private const val KEY_SYNC_TREE_URI = "milkdrop_sync_tree_uri"

    const val MAX_PRESET_BYTES: Long = 5L * 1024L * 1024L
    const val MAX_TEXTURE_BYTES: Long = 32L * 1024L * 1024L
    const val MAX_TOTAL_BYTES: Long = 1024L * 1024L * 1024L
    const val MAX_ENTRIES: Int = 20_000
    const val MIN_FREE_SPACE_RESERVE_BYTES: Long = 8L * 1024L * 1024L

    private val PRESET_EXTENSIONS = setOf("milk")
    private val UNSUPPORTED_MILK2_EXTENSION = "milk2"
    private val TEXTURE_EXTENSIONS = setOf("jpg", "jpeg", "dds", "png", "tga", "bmp", "dib")
    private val JUNK_FILE_NAMES = setOf("thumbs.db", "desktop.ini")

    private enum class RouteKind { PRESET, TEXTURE, UNSUPPORTED_MILK2, SKIP }

    /**
     * Returns true if [rawPath] is macOS archive metadata (`__MACOSX/...`, `._*`, `.DS_Store`),
     * any hidden dotfile/dot-folder (excluding `..` parent traversal so `safeDest` reports zip-slip),
     * or Windows shell metadata (`Thumbs.db`, `desktop.ini`).
     */
    internal fun isJunkEntry(rawPath: String): Boolean {
        val normalized = rawPath.replace('\\', '/').trim('/')
        if (normalized.isEmpty()) return true
        val segments = normalized.split('/')
        for (segment in segments) {
            val trimmed = segment.trim()
            if (trimmed.equals("__MACOSX", ignoreCase = true)) return true
            if (trimmed.startsWith(".") && trimmed != "..") return true
        }
        val leafName = segments.last().trim()
        if (leafName.startsWith(".") && leafName != "..") return true
        if (leafName.lowercase() in JUNK_FILE_NAMES) return true
        return false
    }

    private fun routeExtension(name: String): RouteKind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext in PRESET_EXTENSIONS -> RouteKind.PRESET
            ext == UNSUPPORTED_MILK2_EXTENSION -> RouteKind.UNSUPPORTED_MILK2
            ext in TEXTURE_EXTENSIONS -> RouteKind.TEXTURE
            else -> RouteKind.SKIP
        }
    }

    internal fun hasEnoughUsableSpace(
        targetDir: File,
        requiredBytes: Long,
        minReserveBytes: Long = MIN_FREE_SPACE_RESERVE_BYTES,
        usableSpaceOverrideBytes: Long? = null
    ): Boolean {
        val dir = if (targetDir.exists()) targetDir else (targetDir.parentFile ?: targetDir)
        val usable = usableSpaceOverrideBytes ?: runCatching { dir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        // File.usableSpace returns 0L only when path does not exist and could not be queried
        if (usable <= 0L && usableSpaceOverrideBytes == null && !dir.exists()) return true
        val needed = requiredBytes.coerceAtLeast(0L) + minReserveBytes.coerceAtLeast(0L)
        return usable >= needed
    }

    fun getSavedSyncTreeUri(context: Context): Uri? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SYNC_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun saveSyncTreeUri(context: Context, uri: Uri?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (uri == null) {
            prefs.edit().remove(KEY_SYNC_TREE_URI).apply()
        } else {
            prefs.edit().putString(KEY_SYNC_TREE_URI, uri.toString()).apply()
        }
    }

    /**
     * Resolves [entryName] safely beneath [root], rejecting zip-slip traversal (".."),
     * absolute paths, and backslash escape tricks.
     */
    private val WINDOWS_DRIVE_PREFIX_REGEX = Regex("^[a-zA-Z]:.*")

    internal fun safeDest(root: File, entryName: String): File? {
        if (entryName.isBlank() || entryName.contains('\u0000')) return null
        val normalized = entryName.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.matches(WINDOWS_DRIVE_PREFIX_REGEX)) return null
        val rel = normalized.trimStart('/')
        if (rel.isBlank() || rel.split('/').any { it == ".." || it.isEmpty() }) return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val dest = runCatching { File(canonicalRoot, rel).canonicalFile }.getOrNull() ?: return null
        return if (dest.path.startsWith(canonicalRoot.path + File.separator)) dest else null
    }

    /**
     * Copies up to [limit] bytes from [input] into [dest]. If [limit] is exceeded,
     * closes the stream, deletes the partial file, and returns false.
     */
    internal fun copyLimited(input: InputStream, dest: File, limit: Long): Boolean {
        dest.parentFile?.mkdirs()
        var total = 0L
        dest.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) {
                    out.close()
                    dest.delete()
                    return false
                }
                out.write(buf, 0, n)
            }
        }
        return true
    }

    private fun sha1OfFile(file: File): ByteArray? {
        return runCatching {
            val md = MessageDigest.getInstance("SHA-1")
            val buf = ByteArray(32 * 1024)
            file.inputStream().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest()
        }.getOrNull()
    }

    private enum class WriteOutcome { WRITTEN, UNCHANGED, LIMIT_EXCEEDED, INSUFFICIENT_SPACE, ERROR }

    /**
     * Copies [input] to a temp sibling, enforces [perFileLimit], [remainingTotalLimit], and volume
     * usable space, and only replaces [dest] if content or size actually changed (idempotent re-import).
     */
    private fun copyIdempotent(
        input: InputStream,
        dest: File,
        perFileLimit: Long,
        remainingTotalLimit: Long,
        minFreeSpaceReserveBytes: Long = MIN_FREE_SPACE_RESERVE_BYTES,
        usableSpaceOverrideBytes: Long? = null
    ): Pair<WriteOutcome, Long> {
        val effectiveLimit = minOf(perFileLimit, remainingTotalLimit).coerceAtLeast(0L)
        val parentDir = dest.parentFile ?: dest
        parentDir.mkdirs()
        if (!hasEnoughUsableSpace(parentDir, requiredBytes = 4096L, minReserveBytes = minFreeSpaceReserveBytes, usableSpaceOverrideBytes = usableSpaceOverrideBytes)) {
            return WriteOutcome.INSUFFICIENT_SPACE to 0L
        }
        val tmp = File(parentDir, ".${dest.name}.import.tmp")
        return try {
            val ok = copyLimited(input, tmp, effectiveLimit)
            if (!ok) {
                tmp.delete()
                return WriteOutcome.LIMIT_EXCEEDED to 0L
            }
            val writtenBytes = tmp.length()
            if (!hasEnoughUsableSpace(parentDir, requiredBytes = writtenBytes, minReserveBytes = minFreeSpaceReserveBytes, usableSpaceOverrideBytes = usableSpaceOverrideBytes)) {
                tmp.delete()
                return WriteOutcome.INSUFFICIENT_SPACE to 0L
            }
            if (dest.exists() && dest.length() == writtenBytes) {
                val oldHash = sha1OfFile(dest)
                val newHash = sha1OfFile(tmp)
                if (oldHash != null && newHash != null && oldHash.contentEquals(newHash)) {
                    tmp.delete()
                    return WriteOutcome.UNCHANGED to 0L
                }
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            WriteOutcome.WRITTEN to writtenBytes
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            Log.w(TAG, "copyIdempotent failed for ${dest.name}: ${t.message}")
            WriteOutcome.ERROR to 0L
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        val fromCursor = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
            }
        }.getOrNull()
        val raw = fromCursor?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: ""
        return raw.substringAfterLast('/').substringAfterLast('\\').trim()
    }

    suspend fun importUris(
        context: Context,
        uris: List<Uri>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ImportResult = withContext(Dispatchers.IO) {
        val presetsRoot = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesRoot = MilkdropFileStructure.getImportedTexturesDirectory(context)
        presetsRoot.mkdirs()
        texturesRoot.mkdirs()
        var presets = 0
        var textures = 0
        var ignored = 0
        var unchanged = 0
        var totalBytes = 0L
        val errors = mutableListOf<String>()
        val total = uris.size

        for ((index, uri) in uris.withIndex()) {
            currentCoroutineContext().ensureActive()
            val name = resolveDisplayName(context, uri)
            if (name.isBlank()) {
                ignored++
                errors.add("Unreadable filename for $uri")
                onProgress(index + 1, total)
                continue
            }

            if (isJunkEntry(name)) {
                ignored++
                onProgress(index + 1, total)
                continue
            }

            if (name.lowercase().endsWith(".zip")) {
                val zipRes = importZip(context, uri) { _, _ -> }
                presets += zipRes.presets
                textures += zipRes.textures
                ignored += zipRes.ignored
                unchanged += zipRes.unchanged
                errors.addAll(zipRes.errors)
                onProgress(index + 1, total)
                continue
            }

            when (val route = routeExtension(name)) {
                RouteKind.UNSUPPORTED_MILK2 -> {
                    ignored++
                    errors.add("Unsupported .milk2 double-preset format (not supported by native projectM): $name")
                    onProgress(index + 1, total)
                    continue
                }
                RouteKind.SKIP -> {
                    ignored++
                    onProgress(index + 1, total)
                    continue
                }
                RouteKind.PRESET, RouteKind.TEXTURE -> {
                    val root = if (route == RouteKind.PRESET) presetsRoot else texturesRoot
                    val limit = if (route == RouteKind.PRESET) MAX_PRESET_BYTES else MAX_TEXTURE_BYTES
                    val dest = safeDest(root, name)
                    if (dest == null) {
                        ignored++
                        errors.add("Rejected unsafe path: $name")
                        onProgress(index + 1, total)
                        continue
                    }

                    if (!hasEnoughUsableSpace(root, requiredBytes = 4096L)) {
                        ignored++
                        errors.add("Insufficient storage space on device; stopped before importing $name")
                        break
                    }

                    try {
                        val stream = context.contentResolver.openInputStream(uri)
                        if (stream == null) {
                            ignored++
                            errors.add("Could not open stream for $name")
                        } else {
                            var outOfSpace = false
                            stream.use { ins ->
                                val (outcome, written) = copyIdempotent(ins, dest, limit, MAX_TOTAL_BYTES - totalBytes)
                                when (outcome) {
                                    WriteOutcome.WRITTEN -> {
                                        totalBytes += written
                                        if (route == RouteKind.PRESET) presets++ else textures++
                                    }
                                    WriteOutcome.UNCHANGED -> {
                                        unchanged++
                                    }
                                    WriteOutcome.LIMIT_EXCEEDED -> {
                                        ignored++
                                        errors.add("Exceeded size limit: $name")
                                    }
                                    WriteOutcome.INSUFFICIENT_SPACE -> {
                                        ignored++
                                        errors.add("Insufficient storage space on device while importing $name")
                                        outOfSpace = true
                                    }
                                    WriteOutcome.ERROR -> {
                                        ignored++
                                        errors.add("Failed writing $name")
                                    }
                                }
                            }
                            if (outOfSpace) break
                        }
                    } catch (t: Throwable) {
                        ignored++
                        errors.add("Error importing $name: ${t.message ?: "unknown error"}")
                    }
                }
            }
            onProgress(index + 1, total)
        }

        if (textures > 0) {
            ProjectMGLSurfaceView.refreshAllTexturePaths(force = true)
        }

        ImportResult(
            presets = presets,
            textures = textures,
            skipped = ignored + unchanged,
            errors = errors,
            ignored = ignored,
            unchanged = unchanged
        )
    }

    suspend fun importZip(
        context: Context,
        zipUri: Uri,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ImportResult = withContext(Dispatchers.IO) {
        val presetsRoot = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesRoot = MilkdropFileStructure.getImportedTexturesDirectory(context)
        val inputStream = try {
            context.contentResolver.openInputStream(zipUri)
        } catch (t: Throwable) {
            return@withContext ImportResult(0, 0, 0, listOf("Cannot open ZIP: ${t.message}"))
        } ?: return@withContext ImportResult(0, 0, 0, listOf("Cannot open ZIP stream"))

        val result = inputStream.use { raw ->
            importZipStream(presetsRoot, texturesRoot, BufferedInputStream(raw), onProgress = onProgress)
        }
        if (result.textures > 0) {
            ProjectMGLSurfaceView.refreshAllTexturePaths(force = true)
        }
        result
    }

    /**
     * Extracts presets & textures from a ZIP [inputStream] into [presetsRoot] and [texturesRoot].
     * Enforces zip-slip protection, macOS/junk filtering, `.milk2` rejection, volume free-space check,
     * per-file size caps, total size cap, entry count cap, cooperative cancellation, and idempotent re-import.
     */
    internal suspend fun importZipStream(
        presetsRoot: File,
        texturesRoot: File,
        inputStream: InputStream,
        maxPresetBytes: Long = MAX_PRESET_BYTES,
        maxTextureBytes: Long = MAX_TEXTURE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        minFreeSpaceReserveBytes: Long = MIN_FREE_SPACE_RESERVE_BYTES,
        usableSpaceOverrideBytes: Long? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ImportResult {
        presetsRoot.mkdirs()
        texturesRoot.mkdirs()
        var presets = 0
        var textures = 0
        var ignored = 0
        var unchanged = 0
        var processedEntries = 0
        var totalBytes = 0L
        val errors = mutableListOf<String>()

        try {
            val bufferedInput = if (inputStream is BufferedInputStream) {
                inputStream
            } else {
                BufferedInputStream(inputStream, 64 * 1024)
            }
            ZipInputStream(bufferedInput).use { zis ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    processedEntries++
                    if (processedEntries > maxEntries) {
                        errors.add("Stopped after reaching max entry cap ($maxEntries)")
                        zis.closeEntry()
                        break
                    }

                    val entryName = entry.name ?: ""
                    if (isJunkEntry(entryName)) {
                        ignored++
                        zis.closeEntry()
                        onProgress(processedEntries, 0)
                        continue
                    }

                    val route = routeExtension(entryName)
                    if (route == RouteKind.UNSUPPORTED_MILK2) {
                        ignored++
                        errors.add("Unsupported .milk2 double-preset format (not supported by native projectM): $entryName")
                        zis.closeEntry()
                        onProgress(processedEntries, 0)
                        continue
                    }
                    if (route == RouteKind.SKIP) {
                        ignored++
                        zis.closeEntry()
                        onProgress(processedEntries, 0)
                        continue
                    }

                    val root = if (route == RouteKind.PRESET) presetsRoot else texturesRoot
                    val perFileLimit = if (route == RouteKind.PRESET) maxPresetBytes else maxTextureBytes
                    val dest = safeDest(root, entryName)
                    if (dest == null) {
                        ignored++
                        errors.add("Rejected unsafe zip entry: $entryName")
                        zis.closeEntry()
                        onProgress(processedEntries, 0)
                        continue
                    }

                    if (totalBytes >= maxTotalBytes) {
                        errors.add("Stopped after reaching total import cap (${maxTotalBytes / (1024 * 1024)} MB)")
                        zis.closeEntry()
                        break
                    }

                    val declaredSize = entry.size.takeIf { it > 0L } ?: 4096L
                    if (!hasEnoughUsableSpace(
                            targetDir = root,
                            requiredBytes = declaredSize,
                            minReserveBytes = minFreeSpaceReserveBytes,
                            usableSpaceOverrideBytes = usableSpaceOverrideBytes
                        )
                    ) {
                        ignored++
                        errors.add("Insufficient storage space on device; stopped before extracting $entryName")
                        zis.closeEntry()
                        break
                    }

                    val (outcome, written) = copyIdempotent(
                        input = zis,
                        dest = dest,
                        perFileLimit = perFileLimit,
                        remainingTotalLimit = maxTotalBytes - totalBytes,
                        minFreeSpaceReserveBytes = minFreeSpaceReserveBytes,
                        usableSpaceOverrideBytes = usableSpaceOverrideBytes
                    )
                    var stopForLowSpace = false
                    when (outcome) {
                        WriteOutcome.WRITTEN -> {
                            totalBytes += written
                            if (route == RouteKind.PRESET) presets++ else textures++
                        }
                        WriteOutcome.UNCHANGED -> {
                            unchanged++
                        }
                        WriteOutcome.LIMIT_EXCEEDED -> {
                            ignored++
                            errors.add("Exceeded size limit: $entryName")
                        }
                        WriteOutcome.INSUFFICIENT_SPACE -> {
                            ignored++
                            errors.add("Insufficient storage space on device while extracting $entryName")
                            stopForLowSpace = true
                        }
                        WriteOutcome.ERROR -> {
                            ignored++
                            errors.add("Failed extracting: $entryName")
                        }
                    }

                    zis.closeEntry()
                    onProgress(processedEntries, 0)
                    if (stopForLowSpace) break
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            errors.add("ZIP error: ${t.message ?: "corrupted archive"}")
        }

        return ImportResult(
            presets = presets,
            textures = textures,
            skipped = ignored + unchanged,
            errors = errors,
            ignored = ignored,
            unchanged = unchanged
        )
    }

    /**
     * Recursively syncs a persisted SAF folder tree into internal presets & textures directories.
     */
    suspend fun syncDocumentTree(
        context: Context,
        treeUri: Uri,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ImportResult = withContext(Dispatchers.IO) {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: return@withContext ImportResult(0, 0, 0, listOf("Cannot access selected folder (permission revoked or missing)"))
        if (!rootDoc.exists() || !rootDoc.canRead()) {
            return@withContext ImportResult(0, 0, 0, listOf("Folder is no longer readable; please re-select it"))
        }

        val presetsRoot = MilkdropFileStructure.getInternalPresetsDirectory(context)
        val texturesRoot = MilkdropFileStructure.getImportedTexturesDirectory(context)
        presetsRoot.mkdirs()
        texturesRoot.mkdirs()
        val collected = mutableListOf<Pair<String, DocumentFile>>()

        suspend fun collect(dir: DocumentFile, prefix: String) {
            currentCoroutineContext().ensureActive()
            for (child in dir.listFiles()) {
                if (collected.size >= MAX_ENTRIES) return
                val childName = child.name ?: continue
                val rel = if (prefix.isEmpty()) childName else "$prefix/$childName"
                if (child.isDirectory) {
                    if (!isJunkEntry(rel)) {
                        collect(child, rel)
                    }
                } else if (child.isFile) {
                    collected.add(rel to child)
                }
            }
        }

        collect(rootDoc, "")

        var presets = 0
        var textures = 0
        var ignored = 0
        var unchanged = 0
        var totalBytes = 0L
        val errors = mutableListOf<String>()
        val total = collected.size

        for ((idx, pair) in collected.withIndex()) {
            currentCoroutineContext().ensureActive()
            val (relPath, doc) = pair
            if (isJunkEntry(relPath)) {
                ignored++
                onProgress(idx + 1, total)
                continue
            }
            val route = routeExtension(relPath)
            if (route == RouteKind.UNSUPPORTED_MILK2) {
                ignored++
                errors.add("Unsupported .milk2 double-preset format (not supported by native projectM): $relPath")
                onProgress(idx + 1, total)
                continue
            }
            if (route == RouteKind.SKIP) {
                ignored++
                onProgress(idx + 1, total)
                continue
            }
            val root = if (route == RouteKind.PRESET) presetsRoot else texturesRoot
            val limit = if (route == RouteKind.PRESET) MAX_PRESET_BYTES else MAX_TEXTURE_BYTES
            val dest = safeDest(root, relPath)
            if (dest == null) {
                ignored++
                errors.add("Rejected unsafe path: $relPath")
                onProgress(idx + 1, total)
                continue
            }
            if (totalBytes >= MAX_TOTAL_BYTES) {
                errors.add("Stopped after reaching 1 GB import cap")
                break
            }
            if (!hasEnoughUsableSpace(root, requiredBytes = doc.length().coerceAtLeast(4096L))) {
                ignored++
                errors.add("Insufficient storage space on device; stopped before syncing $relPath")
                break
            }
            try {
                val stream = context.contentResolver.openInputStream(doc.uri)
                if (stream == null) {
                    ignored++
                    errors.add("Could not read: $relPath")
                } else {
                    var stopForLowSpace = false
                    stream.use { ins ->
                        val (outcome, written) = copyIdempotent(ins, dest, limit, MAX_TOTAL_BYTES - totalBytes)
                        when (outcome) {
                            WriteOutcome.WRITTEN -> {
                                totalBytes += written
                                if (route == RouteKind.PRESET) presets++ else textures++
                            }
                            WriteOutcome.UNCHANGED -> unchanged++
                            WriteOutcome.LIMIT_EXCEEDED -> {
                                ignored++
                                errors.add("Exceeded size limit: $relPath")
                            }
                            WriteOutcome.INSUFFICIENT_SPACE -> {
                                ignored++
                                errors.add("Insufficient storage space on device while syncing $relPath")
                                stopForLowSpace = true
                            }
                            WriteOutcome.ERROR -> {
                                ignored++
                                errors.add("Write failed: $relPath")
                            }
                        }
                    }
                    if (stopForLowSpace) break
                }
            } catch (t: Throwable) {
                ignored++
                errors.add("Error reading $relPath: ${t.message}")
            }
            onProgress(idx + 1, total)
        }

        if (textures > 0) {
            ProjectMGLSurfaceView.refreshAllTexturePaths(force = true)
        }

        ImportResult(
            presets = presets,
            textures = textures,
            skipped = ignored + unchanged,
            errors = errors,
            ignored = ignored,
            unchanged = unchanged
        )
    }
}
