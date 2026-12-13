package com.anuj.obsidian

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashLoopState(
    val isCrashLoopActive: Boolean,
    val crashMessage: String,
    val consecutiveStartupCrashes: Int
)

data class CrashResetResult(
    val success: Boolean,
    val backupDir: File? = null,
    val backedUpPrefsCount: Int = 0,
    val backedUpDbFilesCount: Int = 0,
    val errorMessage: String? = null,
    val originalsIntact: Boolean = false,
    val backupVerified: Boolean = backupDir != null
)

/**
 * Internal-only crash loop manager backed by private SharedPreferences (`obsidian_crash_state`).
 * External Intent extras (`crash_loop_detected`, `crash_message`) are NEVER trusted.
 */
object CrashLoopManager {
    private const val PREFS_NAME = "obsidian_crash_state"
    private const val KEY_ACTIVE = "crash_loop_active"
    private const val KEY_MESSAGE = "crash_loop_message"
    private const val KEY_CRASH_COUNT = "consecutive_startup_crashes"
    private const val KEY_LAST_CRASH_TS = "last_crash_timestamp_ms"
    const val STARTUP_CRASH_WINDOW_MS = 30_000L
    private const val CRASH_WINDOW_MS = STARTUP_CRASH_WINDOW_MS
    private const val CRASH_THRESHOLD = 3
    private val SQLITE_HEADER_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    @Volatile
    internal var isCriticalStartupCompleted: Boolean = false
        private set

    private val backupTimestampFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun onProcessStartupReset() {
        isCriticalStartupCompleted = false
    }

    fun markCriticalStartupCompleted() {
        isCriticalStartupCompleted = true
    }

    fun isWithinStartupCrashWindow(elapsedMs: Long): Boolean =
        elapsedMs in 0L..CRASH_WINDOW_MS

    fun isEligibleForHealthyLaunch(
        elapsedSinceStartMs: Long = ObsidianCrashLogger.startupElapsedMs(),
        criticalStartupCompleted: Boolean = isCriticalStartupCompleted
    ): Boolean = criticalStartupCompleted && elapsedSinceStartMs >= STARTUP_CRASH_WINDOW_MS

    @SuppressLint("ApplySharedPref") // Synchronous commit required immediately prior to process crash termination
    fun recordStartupCrash(context: Context, message: String, nowMs: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val lastTs = p.getLong(KEY_LAST_CRASH_TS, 0L)
        val prevCount = if (nowMs - lastTs <= CRASH_WINDOW_MS) p.getInt(KEY_CRASH_COUNT, 0) else 0
        val newCount = prevCount + 1
        p.edit()
            .putInt(KEY_CRASH_COUNT, newCount)
            .putLong(KEY_LAST_CRASH_TS, nowMs)
            .putString(KEY_MESSAGE, message.take(500).ifBlank { "An unexpected persistent error occurred" })
            .putBoolean(KEY_ACTIVE, newCount >= CRASH_THRESHOLD)
            .commit()
    }

    /**
     * Marks the current launch healthy ONLY after critical startup initialization has completed
     * AND the process has remained stable past [STARTUP_CRASH_WINDOW_MS].
     * Returns true if the crash counter was reset cleanly, false if called prematurely.
     */
    @JvmOverloads
    fun markHealthyLaunch(
        context: Context,
        elapsedSinceStartMs: Long = ObsidianCrashLogger.startupElapsedMs(),
        criticalStartupCompleted: Boolean = isCriticalStartupCompleted
    ): Boolean {
        if (!isEligibleForHealthyLaunch(elapsedSinceStartMs, criticalStartupCompleted)) {
            return false
        }
        prefs(context).edit()
            .putInt(KEY_CRASH_COUNT, 0)
            .putBoolean(KEY_ACTIVE, false)
            .remove(KEY_MESSAGE)
            .apply()
        return true
    }

    fun readState(context: Context): CrashLoopState {
        val p = prefs(context)
        return CrashLoopState(
            isCrashLoopActive = p.getBoolean(KEY_ACTIVE, false),
            crashMessage = p.getString(KEY_MESSAGE, "An unexpected persistent error occurred")
                ?: "An unexpected persistent error occurred",
            consecutiveStartupCrashes = p.getInt(KEY_CRASH_COUNT, 0)
        )
    }

    /**
     * "Restart" option: clears only the active crash-loop flag and preserves ALL user settings and database rows.
     */
    fun restartWithoutWiping(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_ACTIVE, false)
            .putInt(KEY_CRASH_COUNT, 0)
            .apply()
    }

    private fun copyAndVerifyFile(src: File, dst: File) {
        if (!src.isFile || !src.canRead()) {
            throw IOException("Source file unreadable: ${src.name}")
        }
        dst.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Unable to create backup directory: ${parent.name}")
            }
        }
        val expectedDigest = MessageDigest.getInstance("SHA-256")
        val actualDigest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(src).use { input ->
            FileOutputStream(dst, false).use { output ->
                var read = input.read(buffer)
                while (read >= 0) {
                    if (read > 0) {
                        expectedDigest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    read = input.read(buffer)
                }
                output.flush()
                output.fd.sync()
            }
        }
        if (!dst.isFile || !dst.canRead() || dst.length() != src.length()) {
            throw IOException("Backup size verification failed for ${src.name}")
        }
        FileInputStream(dst).use { checkIn ->
            var read = checkIn.read(buffer)
            while (read >= 0) {
                if (read > 0) actualDigest.update(buffer, 0, read)
                read = checkIn.read(buffer)
            }
        }
        if (!expectedDigest.digest().contentEquals(actualDigest.digest())) {
            throw IOException("Backup checksum mismatch for ${src.name}")
        }
    }

    private fun startsWithSqliteMagic(file: File): Boolean {
        if (!file.isFile || file.length() < SQLITE_HEADER_MAGIC.size) return false
        return runCatching {
            val head = ByteArray(SQLITE_HEADER_MAGIC.size)
            FileInputStream(file).use { input ->
                var off = 0
                while (off < head.size) {
                    val read = input.read(head, off, head.size - off)
                    if (read <= 0) break
                    off += read
                }
                off == head.size && head.contentEquals(SQLITE_HEADER_MAGIC)
            }
        }.getOrDefault(false)
    }

    private fun verifyBackedUpSqliteConsistency(backupDbDir: File, baseName: String) {
        val dbFile = File(backupDbDir, baseName)
        val presentSidecars = listOf("-wal", "-shm", "-journal").filter { suffix ->
            File(backupDbDir, "$baseName$suffix").exists()
        }
        if (!dbFile.exists() && presentSidecars.isEmpty()) return
        if (!dbFile.isFile || dbFile.length() == 0L) {
            throw IOException("SQLite sidecars (${presentSidecars.joinToString()}) exist without an intact main database for $baseName")
        }
        if (!startsWithSqliteMagic(dbFile)) {
            throw IOException("Database file $baseName failed SQLite header validation (${dbFile.length()} bytes)")
        }

        // Verify on an isolated scratch copy so READ_WRITE / WAL replay never mutates the archived backup bytes.
        val verifyDir = File(backupDbDir, ".verify_${baseName}_${System.nanoTime()}").apply {
            if (!mkdirs()) throw IOException("Unable to create SQLite verification workspace")
        }
        try {
            val verifyMain = File(verifyDir, baseName)
            for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                val archived = File(backupDbDir, "$baseName$suffix")
                if (archived.isFile) {
                    copyAndVerifyFile(archived, File("${verifyMain.absolutePath}$suffix"))
                }
            }
            val db = SQLiteDatabase.openDatabase(
                verifyMain.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE
            )
            try {
                db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (!cursor.moveToFirst()) {
                        throw IOException("SQLite quick_check returned no rows for $baseName")
                    }
                    val status = cursor.getString(0)?.trim().orEmpty()
                    if (!status.equals("ok", ignoreCase = true)) {
                        throw IOException("SQLite integrity check failed for $baseName: $status")
                    }
                }
            } finally {
                runCatching { db.close() }
            }
        } finally {
            runCatching { verifyDir.deleteRecursively() }
        }
    }

    /**
     * "Reset app data" option: quiesces active Room database connections, creates a staged and
     * checksum/SQLite-verified backup of SharedPreferences and DB (+ WAL/SHM/journal) files, and
     * clears Room databases + temp caches ONLY after the backup is verified complete and readable.
     */
    @JvmOverloads
    fun backupAndResetAppData(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        quiesceDatabase: () -> Unit = {
            if (!com.anuj.obsidian.data.local.AppDatabase.quiesceAndCloseForReset()) {
                throw IOException("Unable to checkpoint WAL and close active database before reset")
            }
        }
    ): CrashResetResult {
        val appCtx = context.applicationContext
        val stamp = (backupTimestampFormat.get() ?: SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)).format(Date(nowMs))
        val backupRoot = File(appCtx.filesDir, "recovery_backups")
        if (!backupRoot.exists() && !backupRoot.mkdirs()) {
            return CrashResetResult(
                success = false,
                errorMessage = "Unable to create recovery backup directory",
                originalsIntact = true,
                backupVerified = false
            )
        }
        val stagingDir = File(backupRoot, ".staging_backup_${stamp}_${System.nanoTime()}")
        var finalBackupDir = File(backupRoot, "backup_$stamp")
        if (finalBackupDir.exists()) {
            finalBackupDir = File(backupRoot, "backup_${stamp}_${System.nanoTime()}")
        }

        var backedUpPrefsCount = 0
        var backedUpDbFilesCount = 0
        val dbCanonicalName = com.anuj.obsidian.data.local.AppDatabase.DATABASE_NAME
        val dbLegacyName = com.anuj.obsidian.data.local.AppDatabase.LEGACY_DATABASE_NAME
        val dbSuffixes = listOf("", "-wal", "-shm", "-journal")
        val targetDbFileNames = buildSet {
            for (base in listOf(dbCanonicalName, dbLegacyName)) {
                for (suffix in dbSuffixes) add("$base$suffix")
            }
        }
        val expectedPrefsFiles = mutableListOf<Pair<String, Long>>()
        val expectedDbFiles = mutableListOf<Pair<String, Long>>()

        try {
            // 1. Quiesce open Room operations and flush WAL before reading or deleting DB files.
            quiesceDatabase()

            if (!stagingDir.mkdirs()) {
                throw IOException("Unable to create staging backup directory")
            }

            // 2. Back up critical SharedPreferences XML files with size + SHA-256 verification.
            val sharedPrefsDir = File(appCtx.dataDirCompat(), "shared_prefs")
            if (sharedPrefsDir.exists() && sharedPrefsDir.isDirectory) {
                val listedPrefs = sharedPrefsDir.listFiles()
                    ?: throw IOException("Unable to list shared_prefs directory")
                val criticalPrefsFiles = listedPrefs.filter { file ->
                    file.isFile &&
                        !file.name.startsWith("obsidian_crash_state") &&
                        file.name.endsWith(".xml", ignoreCase = true)
                }
                if (criticalPrefsFiles.isNotEmpty()) {
                    val prefsBackupDir = File(stagingDir, "shared_prefs").apply {
                        if (!exists() && !mkdirs()) {
                            throw IOException("Unable to create shared_prefs backup folder")
                        }
                    }
                    for (file in criticalPrefsFiles) {
                        val target = File(prefsBackupDir, file.name)
                        copyAndVerifyFile(file, target)
                        expectedPrefsFiles.add(file.name to file.length())
                        backedUpPrefsCount++
                    }
                }
            }

            // 3. Back up Room database + WAL/SHM/journal sidecar files and verify SQLite consistency.
            val dbDir = File(appCtx.dataDirCompat(), "databases")
            if (dbDir.exists() && dbDir.isDirectory) {
                val listedDbFiles = dbDir.listFiles()
                    ?: throw IOException("Unable to list databases directory")
                val criticalDbFiles = listedDbFiles.filter { file ->
                    file.isFile && file.name in targetDbFileNames
                }
                if (criticalDbFiles.isNotEmpty()) {
                    val dbBackupDir = File(stagingDir, "databases").apply {
                        if (!exists() && !mkdirs()) {
                            throw IOException("Unable to create databases backup folder")
                        }
                    }
                    for (file in criticalDbFiles) {
                        val target = File(dbBackupDir, file.name)
                        copyAndVerifyFile(file, target)
                        expectedDbFiles.add(file.name to file.length())
                        backedUpDbFilesCount++
                    }
                    verifyBackedUpSqliteConsistency(dbBackupDir, dbCanonicalName)
                    verifyBackedUpSqliteConsistency(dbBackupDir, dbLegacyName)
                }
            }

            // Promote verified staging backup to final backup directory before touching live data.
            if (!stagingDir.renameTo(finalBackupDir)) {
                throw IOException("Unable to finalize verified recovery backup directory")
            }
            if (!finalBackupDir.isDirectory || !finalBackupDir.canRead()) {
                throw IOException("Finalized backup directory is unreadable")
            }
            val finalPrefsDir = File(finalBackupDir, "shared_prefs")
            for ((name, expectedLen) in expectedPrefsFiles) {
                val f = File(finalPrefsDir, name)
                if (!f.isFile || !f.canRead() || f.length() != expectedLen) {
                    throw IOException("Finalized prefs backup verification failed for $name")
                }
            }
            val finalDbDir = File(finalBackupDir, "databases")
            for ((name, expectedLen) in expectedDbFiles) {
                val f = File(finalDbDir, name)
                if (!f.isFile || !f.canRead() || f.length() != expectedLen) {
                    throw IOException("Finalized database backup verification failed for $name")
                }
            }
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            runCatching { stagingDir.deleteRecursively() }
            if (finalBackupDir.exists()) {
                runCatching { finalBackupDir.deleteRecursively() }
            }
            ObsidianCrashLogger.logException(t, "CrashLoopManager.backupAndResetAppData.backup")
            return CrashResetResult(
                success = false,
                backupDir = null,
                backedUpPrefsCount = backedUpPrefsCount,
                backedUpDbFilesCount = backedUpDbFilesCount,
                errorMessage = t.message?.take(220) ?: "Failed to create verified backup",
                originalsIntact = true,
                backupVerified = false
            )
        }

        // 4. Backup verified complete — only NOW delete Room databases and temporary caches.
        val deletionFailures = mutableListOf<String>()
        var anyOriginalDeleted = false
        for (dbName in listOf(dbCanonicalName, dbLegacyName)) {
            val dbBaseFile = appCtx.getDatabasePath(dbName)
            val existingSuffixesBefore = dbSuffixes.filter { suffix ->
                File("${dbBaseFile.absolutePath}$suffix").exists()
            }
            if (existingSuffixesBefore.isEmpty()) continue
            runCatching { appCtx.deleteDatabase(dbName) }
            for (suffix in dbSuffixes) {
                val f = File("${dbBaseFile.absolutePath}$suffix")
                if (f.exists()) {
                    val deleted = runCatching { f.delete() }.getOrDefault(false)
                    if (!deleted) {
                        deletionFailures.add(f.name)
                    } else if (suffix in existingSuffixesBefore) {
                        anyOriginalDeleted = true
                    }
                } else if (suffix in existingSuffixesBefore) {
                    anyOriginalDeleted = true
                }
            }
        }

        if (deletionFailures.isNotEmpty()) {
            val msg = "Unable to delete active database file(s): ${deletionFailures.joinToString(", ")}"
            ObsidianCrashLogger.logWarning("CrashLoopManager", msg)
            return CrashResetResult(
                success = false,
                backupDir = finalBackupDir,
                backedUpPrefsCount = backedUpPrefsCount,
                backedUpDbFilesCount = backedUpDbFilesCount,
                errorMessage = msg,
                originalsIntact = !anyOriginalDeleted,
                backupVerified = true
            )
        }

        val cacheDirs = listOf("image_cache", "TempMusic", "DirectArtCache")
        for (dirName in cacheDirs) {
            runCatching { File(appCtx.cacheDir, dirName).deleteRecursively() }
        }
        runCatching {
            com.anuj.obsidian.ui.player.ObsidianCacheDataSourceFactory
                .resetSharedCacheSafelyBlocking(appCtx, recreateAfterReset = false)
        }
        ObsidianCrashLogger.clearLogs()
        restartWithoutWiping(appCtx)

        return CrashResetResult(
            success = true,
            backupDir = finalBackupDir,
            backedUpPrefsCount = backedUpPrefsCount,
            backedUpDbFilesCount = backedUpDbFilesCount,
            originalsIntact = !anyOriginalDeleted,
            backupVerified = true
        )
    }

    fun buildRelaunchIntent(context: Context): Intent? {
        return context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun Context.dataDirCompat(): File = dataDir
}

