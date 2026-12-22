package com.anuj.obsidian.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anuj.obsidian.data.model.DownloadTask
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.ExtensionItem
import com.anuj.obsidian.data.model.SearchHistoryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        DownloadedTrack::class,
        ExtensionItem::class,
        DownloadTask::class,
        SearchHistoryItem::class,
        com.anuj.obsidian.data.model.Playlist::class,
        com.anuj.obsidian.data.model.PlaylistTrack::class,
        com.anuj.obsidian.data.model.PlaylistOnlineTrack::class,
        com.anuj.obsidian.data.model.TrackListeningStat::class,
        com.anuj.obsidian.data.model.CachedLyric::class,
        com.anuj.obsidian.data.model.PlayedSongHistory::class,
        com.anuj.obsidian.data.model.SmartPlaylistEntity::class,
        com.anuj.obsidian.data.model.PendingScrobbleEntity::class,
        com.anuj.obsidian.data.model.TrackBookmarkEntity::class
    ],
    version = 13,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun trackDao(): TrackDao
    abstract fun extensionDao(): ExtensionDao
    abstract fun downloadDao(): DownloadDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun listeningStatsDao(): ListeningStatsDao
    abstract fun cachedLyricDao(): CachedLyricDao
    abstract fun playedSongHistoryDao(): PlayedSongHistoryDao
    abstract fun smartPlaylistDao(): SmartPlaylistDao
    abstract fun pendingScrobbleDao(): PendingScrobbleDao
    abstract fun trackBookmarkDao(): TrackBookmarkDao

    companion object {
        /**
         * Canonical Room database filename.
         * Prior installs (up through v2.6.0 / versionCode 3) used [LEGACY_DATABASE_NAME] due to a
         * historical double-prefix typo. On first open, [resolveDatabaseNameWithSafeMigration]
         * atomically migrates existing legacy DB + WAL/SHM sidecar files to [DATABASE_NAME] while
         * falling back to [LEGACY_DATABASE_NAME] if filesystem migration cannot complete, ensuring
         * zero data loss for existing installs and a clean name for fresh installs.
         */
        const val DATABASE_NAME = "obsidian_database"
        internal const val LEGACY_DATABASE_NAME = "obsidianobsidian_database"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        internal fun isDatabaseCorruptionFailure(throwable: Throwable): Boolean {
            var cursor: Throwable? = throwable
            var depth = 0
            while (cursor != null && depth < 12) {
                if (cursor is android.database.sqlite.SQLiteDatabaseCorruptException) {
                    return true
                }
                cursor = cursor.cause
                depth++
            }
            return false
        }

        private val SQLITE_HEADER_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        @androidx.annotation.VisibleForTesting
        @Volatile
        internal var failStageVerificationForTesting: Boolean = false

        private fun startsWithSqliteMagic(file: java.io.File): Boolean {
            if (!file.exists() || !file.isFile || file.length() < SQLITE_HEADER_MAGIC.size) return false
            return runCatching {
                val head = ByteArray(SQLITE_HEADER_MAGIC.size)
                java.io.FileInputStream(file).use { input ->
                    var offset = 0
                    while (offset < head.size) {
                        val read = input.read(head, offset, head.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    offset == head.size && head.contentEquals(SQLITE_HEADER_MAGIC)
                }
            }.getOrDefault(false)
        }

        private fun sha256OfFile(file: java.io.File): ByteArray {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            java.io.FileInputStream(file).use { input ->
                var read = input.read(buffer)
                while (read >= 0) {
                    if (read > 0) digest.update(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
            return digest.digest()
        }

        private fun stagedHashesMatch(a: java.io.File, b: java.io.File): Boolean {
            if (!a.exists() || !b.exists() || a.length() != b.length()) return false
            return runCatching { sha256OfFile(a).contentEquals(sha256OfFile(b)) }.getOrDefault(false)
        }

        private fun copyFileVerifiedWithSync(src: java.io.File, dst: java.io.File): ByteArray {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val srcDigest = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            java.io.FileInputStream(src).use { input ->
                java.io.FileOutputStream(dst, false).use { output ->
                    var read = input.read(buffer)
                    while (read >= 0) {
                        if (read > 0) {
                            srcDigest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                        read = input.read(buffer)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!dst.exists() || dst.length() != src.length()) {
                throw java.io.IOException("Migrated DB size mismatch for ${dst.name}")
            }
            java.io.FileInputStream(dst).use { checkIn ->
                var read = checkIn.read(buffer)
                while (read >= 0) {
                    if (read > 0) digest.update(buffer, 0, read)
                    read = checkIn.read(buffer)
                }
            }
            val expectedHash = srcDigest.digest()
            val actualHash = digest.digest()
            if (!expectedHash.contentEquals(actualHash)) {
                throw java.io.IOException("Migrated DB checksum mismatch for ${dst.name}")
            }
            return actualHash
        }

        private fun verifySqliteDatabaseIntegrity(
            sourceBaseFile: java.io.File,
            suffixes: List<String>
        ): Boolean {
            if (!sourceBaseFile.exists() || !sourceBaseFile.isFile || sourceBaseFile.length() <= 0L) {
                android.util.Log.w("AppDatabase", "SQLite verification failed: missing or empty main database ${sourceBaseFile.name}")
                return false
            }
            if (!startsWithSqliteMagic(sourceBaseFile)) {
                android.util.Log.w("AppDatabase", "SQLite verification failed: invalid SQLite header in ${sourceBaseFile.name}")
                return false
            }
            val verifyDir = java.io.File(sourceBaseFile.parentFile, ".obsidian_db_verify_${System.nanoTime()}")
            return try {
                if (!verifyDir.mkdirs()) return false
                val verifyDbFile = java.io.File(verifyDir, "verify_target.db")
                for (suffix in suffixes) {
                    val src = java.io.File("${sourceBaseFile.absolutePath}$suffix")
                    if (src.exists() && src.isFile) {
                        copyFileVerifiedWithSync(src, java.io.File("${verifyDbFile.absolutePath}$suffix"))
                    }
                }
                val db = android.database.sqlite.SQLiteDatabase.openDatabase(
                    verifyDbFile.absolutePath,
                    null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
                )
                try {
                    db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                        if (!cursor.moveToFirst()) return false
                        val result = cursor.getString(0)?.trim().orEmpty()
                        if (!result.equals("ok", ignoreCase = true)) {
                            android.util.Log.e("AppDatabase", "SQLite PRAGMA quick_check failed: $result")
                            return false
                        }
                    }
                    db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { cursor ->
                        cursor.moveToFirst()
                    }
                    true
                } finally {
                    runCatching { db.close() }
                }
            } catch (e: Exception) {
                android.util.Log.w("AppDatabase", "SQLite verification failed: ${e.message}")
                false
            } finally {
                runCatching { verifyDir.deleteRecursively() }
            }
        }

        private fun cleanupArtifacts(basePath: String, suffixes: List<String>, artifactExt: String) {
            for (suffix in suffixes) {
                val f = java.io.File("${basePath}$suffix$artifactExt")
                if (f.exists()) runCatching { f.delete() }
            }
        }

        /**
         * One-time, crash-safe migration from [LEGACY_DATABASE_NAME] to [DATABASE_NAME].
         * Uses staged temporary copies + fsync + SHA-256 verification + ephemeral SQLite
         * `PRAGMA quick_check` validation before atomic promotion with rollback backup.
         * If [LEGACY_DATABASE_NAME] still exists alongside a partial/unverified [DATABASE_NAME]
         * (e.g., from an interrupted copy), recovers safely from [LEGACY_DATABASE_NAME].
         * Legacy files are removed ONLY after the promoted canonical DB is verified.
         */
        internal fun resolveDatabaseNameWithSafeMigration(context: Context): String {
            val canonicalFile = context.getDatabasePath(DATABASE_NAME)
            val legacyFile = context.getDatabasePath(LEGACY_DATABASE_NAME)
            val suffixes = listOf("", "-wal", "-shm", "-journal")
            val stageExt = ".migrating_tmp"
            val rollbackExt = ".rollback_bak"

            // Clean up any leftover staging artifacts from an earlier crash.
            cleanupArtifacts(canonicalFile.absolutePath, suffixes, stageExt)

            val hasLegacy = legacyFile.exists() && legacyFile.isFile && legacyFile.length() > 0L
            val hasLegacySidecars = suffixes.filter { it.isNotEmpty() }.any { suffix ->
                val f = java.io.File("${legacyFile.absolutePath}$suffix")
                f.exists() && f.isFile
            }
            val hasCanonical = canonicalFile.exists() && canonicalFile.isFile && canonicalFile.length() > 0L
            val hasCanonicalSidecars = suffixes.filter { it.isNotEmpty() }.any { suffix ->
                val f = java.io.File("${canonicalFile.absolutePath}$suffix")
                f.exists() && f.isFile
            }

            if (!hasLegacy) {
                if (hasLegacySidecars) {
                    android.util.Log.w(
                        "AppDatabase",
                        "Found legacy SQLite sidecars without an intact $LEGACY_DATABASE_NAME main file; preserving sidecars."
                    )
                    com.anuj.obsidian.ObsidianCrashLogger.logWarning(
                        "AppDatabase",
                        "Orphan legacy SQLite sidecar files detected without main database"
                    )
                }
                if (hasCanonical || !hasCanonicalSidecars) {
                    cleanupArtifacts(canonicalFile.absolutePath, suffixes, rollbackExt)
                }
                return DATABASE_NAME
            }

            // If canonical DB (or stray canonical sidecars) already exists while legacy DB is still present,
            // verify that ALL present artifacts (main + sidecars) match legacy hashes AND pass SQLite integrity.
            // Never trust unverified/partial canonical copies or delete legacy DB before full verification.
            if (hasCanonical || hasCanonicalSidecars) {
                val allPresentArtifactsMatch = hasCanonical && suffixes.all { suffix ->
                    val src = java.io.File("${legacyFile.absolutePath}$suffix")
                    val dst = java.io.File("${canonicalFile.absolutePath}$suffix")
                    if (src.exists() && src.isFile) {
                        stagedHashesMatch(src, dst)
                    } else {
                        !dst.exists()
                    }
                }
                val canonicalValid = allPresentArtifactsMatch &&
                    startsWithSqliteMagic(canonicalFile) &&
                    verifySqliteDatabaseIntegrity(canonicalFile, suffixes)
                if (canonicalValid) {
                    cleanupArtifacts(canonicalFile.absolutePath, suffixes, rollbackExt)
                    for (suffix in suffixes) {
                        val src = java.io.File("${legacyFile.absolutePath}$suffix")
                        if (src.exists()) runCatching { src.delete() }
                    }
                    return DATABASE_NAME
                } else {
                    android.util.Log.w(
                        "AppDatabase",
                        "Detected incomplete/corrupt canonical DB alongside intact legacy DB; discarding partial canonical files and restoring from $LEGACY_DATABASE_NAME."
                    )
                    cleanupArtifacts(canonicalFile.absolutePath, suffixes, "")
                }
            }

            return try {
                canonicalFile.parentFile?.mkdirs()
                val stagedFiles = mutableListOf<Pair<String, java.io.File>>()
                for (suffix in suffixes) {
                    val src = java.io.File("${legacyFile.absolutePath}$suffix")
                    if (src.exists() && src.isFile) {
                        val staged = java.io.File("${canonicalFile.absolutePath}$suffix$stageExt")
                        copyFileVerifiedWithSync(src, staged)
                        stagedFiles.add(suffix to staged)
                    }
                }
                if (stagedFiles.none { it.first == "" }) {
                    throw java.io.IOException("Staged canonical DB file missing")
                }

                if (failStageVerificationForTesting) {
                    throw java.io.IOException("Injected verification failure for migration rollback test")
                }

                // Always validate SQLite header and PRAGMA quick_check on staged main + sidecars,
                // including small malformed files (never bypass integrity checks by file size).
                val stagedMain = stagedFiles.first { it.first == "" }.second
                if (!startsWithSqliteMagic(stagedMain)) {
                    throw java.io.IOException("Legacy database failed SQLite header check (${stagedMain.length()} bytes)")
                }
                val sidecarVerifyDir = java.io.File(canonicalFile.parentFile, ".obsidian_stage_verify_${System.nanoTime()}")
                val verified = try {
                    sidecarVerifyDir.mkdirs()
                    val tempMain = java.io.File(sidecarVerifyDir, DATABASE_NAME)
                    for ((suffix, staged) in stagedFiles) {
                        copyFileVerifiedWithSync(staged, java.io.File("${tempMain.absolutePath}$suffix"))
                    }
                    verifySqliteDatabaseIntegrity(tempMain, suffixes)
                } finally {
                    runCatching { sidecarVerifyDir.deleteRecursively() }
                }
                if (!verified) {
                    throw java.io.IOException("Staged SQLite database failed integrity quick_check")
                }

                // Clear any stale rollback files, then move any existing canonical/sidecar files to rollback backup
                cleanupArtifacts(canonicalFile.absolutePath, suffixes, rollbackExt)
                val movedToRollback = mutableListOf<Pair<java.io.File, java.io.File>>()
                for (suffix in suffixes) {
                    val dst = java.io.File("${canonicalFile.absolutePath}$suffix")
                    if (dst.exists()) {
                        val bak = java.io.File("${canonicalFile.absolutePath}$suffix$rollbackExt")
                        if (!dst.renameTo(bak)) {
                            throw java.io.IOException("Unable to back up existing canonical file ${dst.name}")
                        }
                        movedToRollback.add(bak to dst)
                    }
                }

                // Atomically promote staged files to canonical destinations
                val promoted = mutableListOf<java.io.File>()
                try {
                    for ((suffix, staged) in stagedFiles) {
                        val dst = java.io.File("${canonicalFile.absolutePath}$suffix")
                        if (!staged.renameTo(dst)) {
                            copyFileVerifiedWithSync(staged, dst)
                            runCatching { staged.delete() }
                        }
                        promoted.add(dst)
                    }
                    if (!canonicalFile.exists() || canonicalFile.length() <= 0L) {
                        throw java.io.IOException("Canonical DB file missing after atomic promotion")
                    }
                    if (!verifySqliteDatabaseIntegrity(canonicalFile, suffixes)) {
                        throw java.io.IOException("Promoted canonical DB failed SQLite integrity check")
                    }
                } catch (promoteErr: Exception) {
                    // Roll back promoted files and restore previous canonical state if any
                    for (p in promoted) runCatching { if (p.exists()) p.delete() }
                    for ((bak, orig) in movedToRollback) {
                        runCatching { if (bak.exists()) bak.renameTo(orig) }
                    }
                    throw promoteErr
                }

                // Cleanup rollback backups and legacy DB ONLY after canonical DB is verified in place
                cleanupArtifacts(canonicalFile.absolutePath, suffixes, rollbackExt)
                for (suffix in suffixes) {
                    val src = java.io.File("${legacyFile.absolutePath}$suffix")
                    if (src.exists()) {
                        runCatching { src.delete() }
                    }
                }
                android.util.Log.i("AppDatabase", "Migrated Room database from $LEGACY_DATABASE_NAME to $DATABASE_NAME")
                DATABASE_NAME
            } catch (e: Exception) {
                cleanupArtifacts(canonicalFile.absolutePath, suffixes, stageExt)
                cleanupArtifacts(canonicalFile.absolutePath, suffixes, rollbackExt)
                android.util.Log.w("AppDatabase", "Could not migrate $LEGACY_DATABASE_NAME; continuing with legacy DB: ${e.message}")
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.resolveDatabaseNameWithSafeMigration")
                LEGACY_DATABASE_NAME
            }
        }

        private fun quarantineCorruptDatabaseAndPrefs(context: Context, dbName: String): java.io.File? {
            return try {
                val appCtx = context.applicationContext
                val quarantineDir = java.io.File(
                    appCtx.filesDir,
                    "recovery_backups/corrupt_db_${System.currentTimeMillis()}"
                )
                if (!quarantineDir.mkdirs() && !quarantineDir.isDirectory) return null
                // A copy that silently failed (e.g. disk full - the usual cause of corruption)
                // must not count as a preserved backup, or the caller deletes the only copy.
                fun copyVerified(src: java.io.File): Boolean {
                    val dst = java.io.File(quarantineDir, src.name)
                    val copied = runCatching { src.copyTo(dst, overwrite = true) }.getOrNull()
                    return copied != null && copied.length() == src.length()
                }
                val dbFile = appCtx.getDatabasePath(dbName)
                val dbArtifacts = listOf("", "-wal", "-shm", "-journal")
                    .map { java.io.File("${dbFile.absolutePath}$it") }
                    .filter { it.exists() && it.isFile }
                if (dbArtifacts.any { !copyVerified(it) }) {
                    android.util.Log.e("AppDatabase", "Quarantine copy failed; not reporting a valid snapshot")
                    return null
                }
                // Also snapshot critical playback session & settings files before rebuilding (best effort)
                val snapshotFile = java.io.File(appCtx.filesDir, com.anuj.obsidian.data.repository.SettingsRepository.SNAPSHOT_FILE_NAME)
                if (snapshotFile.exists() && snapshotFile.isFile) {
                    copyVerified(snapshotFile)
                }
                val prefsFile = java.io.File(appCtx.dataDir, "shared_prefs/obsidian_audio_prefs.xml")
                if (prefsFile.exists() && prefsFile.isFile) {
                    copyVerified(prefsFile)
                }
                quarantineDir
            } catch (e: Exception) {
                android.util.Log.e("AppDatabase", "Failed to quarantine corrupt database artifacts: ${e.message}", e)
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.quarantineCorruptDatabaseAndPrefs")
                null
            }
        }

        /**
         * Safely checkpoints any pending SQLite WAL frames and closes the active Room database
         * instance prior to crash-recovery backup or destructive database deletion.
         *
         * Returns `true` ONLY when WAL checkpoint (with busy == 0) and database close both succeed.
         * Preserves [INSTANCE] when quiescence fails so active connections are never orphaned.
         */
        internal fun quiesceAndCloseForReset(): Boolean {
            synchronized(this) {
                val current = INSTANCE ?: return true
                if (current.isOpen) {
                    val checkpointedCleanly = try {
                        val db = current.openHelper.writableDatabase
                        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                            if (!cursor.moveToFirst()) {
                                false
                            } else {
                                val busy = cursor.getInt(0)
                                busy == 0
                            }
                        }
                    } catch (err: Throwable) {
                        if (err is VirtualMachineError || err is LinkageError) throw err
                        com.anuj.obsidian.ObsidianCrashLogger.logException(err, "AppDatabase.quiesceAndCloseForReset.checkpoint")
                        com.anuj.obsidian.ObsidianCrashLogger.logWarning(
                            "AppDatabase",
                            "WAL checkpoint prior to reset quiesce failed: ${err.message}"
                        )
                        false
                    }
                    if (!checkpointedCleanly) {
                        com.anuj.obsidian.ObsidianCrashLogger.logWarning(
                            "AppDatabase",
                            "Aborting database quiesce: WAL checkpoint incomplete or busy"
                        )
                        return false
                    }
                }
                val closedCleanly = try {
                    current.close()
                    !current.isOpen
                } catch (err: Throwable) {
                    if (err is VirtualMachineError || err is LinkageError) throw err
                    com.anuj.obsidian.ObsidianCrashLogger.logException(err, "AppDatabase.quiesceAndCloseForReset.close")
                    com.anuj.obsidian.ObsidianCrashLogger.logWarning(
                        "AppDatabase",
                        "Database close during reset quiesce failed: ${err.message}"
                    )
                    false
                }
                if (!closedCleanly) {
                    return false
                }
                INSTANCE = null
                return true
            }
        }

        /**
         * Renames the corrupt database and its sidecar files to `.corrupt` when quarantining failed,
         * so corruption recovery never deletes the only copy of the user's data. Returns true when
         * every existing file was preserved.
         */
        private fun preserveCorruptDatabaseFiles(context: Context, dbName: String): Boolean {
            val dbPath = context.getDatabasePath(dbName).path
            var preserved = true
            for (suffix in arrayOf("", "-wal", "-shm", "-journal")) {
                val source = java.io.File(dbPath + suffix)
                if (!source.exists()) continue
                val target = java.io.File(source.path + ".corrupt")
                if (target.exists()) {
                    // Never overwrite a copy preserved by an earlier recovery.
                    if (!source.renameTo(java.io.File(source.path + ".${System.currentTimeMillis()}.corrupt"))) preserved = false
                } else if (!source.renameTo(target)) {
                    preserved = false
                }
            }
            return preserved
        }

        fun getDatabase(context: Context, scope: CoroutineScope): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return@synchronized it }
                val dbName = resolveDatabaseNameWithSafeMigration(context)
                val db = buildDatabase(context, scope, dbName)
                try {
                    // Trigger an active write-ahead log open check to verify integrity instantly
                    db.openHelper.writableDatabase
                    INSTANCE = db
                    db
                } catch (e: Exception) {
                    if (!isDatabaseCorruptionFailure(e)) {
                        // Never wipe user data on transient lock, disk-full, permission, or schema-downgrade errors.
                        runCatching { db.close() }
                        com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.getDatabase - non-corrupt open failure")
                        throw e
                    }
                    android.util.Log.e("AppDatabase", "CRITICAL: Confirmed SQLiteDatabaseCorruptException opening $dbName; quarantining files before rebuild.", e)
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.getDatabase - corruption recovery")
                    runCatching { db.close() }
                    val quarantineDir = quarantineCorruptDatabaseAndPrefs(context, dbName)
                    android.util.Log.e("AppDatabase", "Corrupt DB quarantined at: ${quarantineDir?.absolutePath ?: "unavailable"}")
                    if (quarantineDir != null) {
                        try {
                            context.deleteDatabase(dbName)
                        } catch (delEx: Exception) {
                            com.anuj.obsidian.ObsidianCrashLogger.logException(delEx, "AppDatabase.getDatabase - delete corrupt database")
                            android.util.Log.e("AppDatabase", "Failed to delete corrupted database file", delEx)
                        }
                    } else if (!preserveCorruptDatabaseFiles(context, dbName)) {
                        // No copy of the user's data could be preserved: never wipe the only one.
                        throw e
                    }
                    val freshDb = buildDatabase(context, scope, dbName)
                    freshDb.openHelper.writableDatabase
                    INSTANCE = freshDb
                    freshDb
                }
            }
        }

        // NOTE (Schema Evolution Policy): Historical migrations 1->11 share idempotent ensureSchemaVersion*
        // helpers for compatibility with early builds. All future schema increments (v12+) MUST use
        // explicit, self-contained incremental SQL statements and keep fallbackToDestructiveMigration(false).

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion5(db)
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion5(db)
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion5(db)
            }
        }
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion5(db)
            }
        }
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion6(db)
            }
        }
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion7(db)
            }
        }
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion7(db)
            }
        }
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion9(db)
            }
        }
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion10(db)
            }
        }
        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion11(db)
            }
        }
        val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureSchemaVersion12(db)
            }
        }
        val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    // Existing rows keep the backward-compatible 0 = "unknown mtime" default.
                    db.execSQL("ALTER TABLE `downloaded_tracks` ADD COLUMN `lastModifiedTimestamp` INTEGER NOT NULL DEFAULT 0")
                } catch (e: Exception) {
                    com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.MIGRATION_12_13")
                    throw e
                }
            }
        }

        private fun ensureSchemaVersion12(db: SupportSQLiteDatabase) {
            // v12 is self-contained per the schema-evolution policy: only the new table + index.
            try {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_online_tracks` (" +
                        "`playlistId` INTEGER NOT NULL, " +
                        "`identityKey` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, " +
                        "`durationSeconds` INTEGER NOT NULL, " +
                        "`albumArtUrl` TEXT NOT NULL, " +
                        "`provider` TEXT NOT NULL, " +
                        "`searchId` TEXT NOT NULL, " +
                        "`isrc` TEXT NOT NULL, " +
                        "`artistId` TEXT NOT NULL, " +
                        "`trackNumber` INTEGER NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`playlistId`, `identityKey`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_online_tracks_playlistId_orderIndex` ON `playlist_online_tracks` (`playlistId`, `orderIndex`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion12")
                throw e
            }
        }

        private fun ensureSchemaVersion11(db: SupportSQLiteDatabase) {
            ensureSchemaVersion10(db)
            try {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_isFavorite` ON `downloaded_tracks` (`isFavorite`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_tagsLoaded` ON `downloaded_tracks` (`tagsLoaded`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_dateAddedTimestamp` ON `downloaded_tracks` (`dateAddedTimestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_artist` ON `downloaded_tracks` (`artist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_genre` ON `downloaded_tracks` (`genre`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_tracks_trackId` ON `playlist_tracks` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_tracks_playlistId_orderIndex` ON `playlist_tracks` (`playlistId`, `orderIndex`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion11")
                throw e
            }
        }

        private fun ensureSchemaVersion10(db: SupportSQLiteDatabase) {
            ensureSchemaVersion9(db)
            try {
                val trackCols = listOf(
                    "loudnessLufs" to "REAL DEFAULT NULL",
                    "truePeakDb" to "REAL DEFAULT NULL",
                    "bpm" to "REAL DEFAULT NULL",
                    "musicalKey" to "TEXT NOT NULL DEFAULT ''"
                )
                for (pair in trackCols) {
                    if (!hasColumn(db, "downloaded_tracks", pair.first)) {
                        db.execSQL("ALTER TABLE `downloaded_tracks` ADD COLUMN `${pair.first}` ${pair.second}")
                    }
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `smart_playlists` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, " +
                        "`matchAll` INTEGER NOT NULL, " +
                        "`rulesJson` TEXT NOT NULL, " +
                        "`sortBy` TEXT NOT NULL, " +
                        "`maxTracks` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_scrobbles` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`trackTitle` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, " +
                        "`timestampEpochSec` INTEGER NOT NULL, " +
                        "`durationSeconds` INTEGER NOT NULL, " +
                        "`targetService` TEXT NOT NULL, " +
                        "`retryCount` INTEGER NOT NULL, " +
                        "`lastAttemptMs` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_scrobbles_targetService` ON `pending_scrobbles` (`targetService`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_scrobbles_timestampEpochSec` ON `pending_scrobbles` (`timestampEpochSec`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_bookmarks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`trackId` INTEGER NOT NULL, " +
                        "`trackKey` TEXT NOT NULL, " +
                        "`positionMs` INTEGER NOT NULL, " +
                        "`label` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_bookmarks_trackId` ON `track_bookmarks` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_bookmarks_trackKey` ON `track_bookmarks` (`trackKey`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion10")
                throw e
            }
        }

        private fun ensureSchemaVersion9(db: SupportSQLiteDatabase) {
            ensureSchemaVersion7(db)
            try {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `played_song_history` (" +
                        "`songKey` TEXT NOT NULL, " +
                        "`trackId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, " +
                        "`genre` TEXT NOT NULL, " +
                        "`durationSeconds` INTEGER NOT NULL, " +
                        "`albumArtUrl` TEXT NOT NULL, " +
                        "`localFilePath` TEXT NOT NULL, " +
                        "`providerSource` TEXT NOT NULL, " +
                        "`isrc` TEXT NOT NULL, " +
                        "`playCount` INTEGER NOT NULL, " +
                        "`completedCount` INTEGER NOT NULL, " +
                        "`skipCount` INTEGER NOT NULL, " +
                        "`lastPlayedTimestamp` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`songKey`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_played_song_history_lastPlayedTimestamp` ON `played_song_history` (`lastPlayedTimestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_played_song_history_playCount` ON `played_song_history` (`playCount`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_played_song_history_artist` ON `played_song_history` (`artist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_played_song_history_genre` ON `played_song_history` (`genre`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion9")
                throw e
            }
        }

        private fun ensureSchemaVersion7(db: SupportSQLiteDatabase) {
            ensureSchemaVersion6(db)
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS `cached_lyrics` (`lookupKey` TEXT NOT NULL, `isrc` TEXT NOT NULL, `lyrics` TEXT NOT NULL, `isSynced` INTEGER NOT NULL, `source` TEXT NOT NULL, `updatedTimestamp` INTEGER NOT NULL, PRIMARY KEY(`lookupKey`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_lyrics_lookupKey` ON `cached_lyrics` (`lookupKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_lyrics_isrc` ON `cached_lyrics` (`isrc`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_lyrics_updatedTimestamp` ON `cached_lyrics` (`updatedTimestamp`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion7")
                throw e
            }
        }

        private fun ensureSchemaVersion6(db: SupportSQLiteDatabase) {
            ensureSchemaVersion5(db)
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS `track_listening_stats` (`trackId` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, `lastPlayedTimestamp` INTEGER NOT NULL, PRIMARY KEY(`trackId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_listening_stats_lastPlayedTimestamp` ON `track_listening_stats` (`lastPlayedTimestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_listening_stats_playCount` ON `track_listening_stats` (`playCount`)")
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion6")
                throw e
            }
        }

        private fun ensureSchemaVersion5(db: SupportSQLiteDatabase) {
            try {
                // Ensure downloaded_tracks exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `downloaded_tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL, `durationSeconds` INTEGER NOT NULL, `format` TEXT NOT NULL, `bitDepth` TEXT NOT NULL, `sampleRate` TEXT NOT NULL, `bitrateKbps` INTEGER NOT NULL, `albumArtUrl` TEXT NOT NULL, `localFilePath` TEXT NOT NULL, `fileSizeMb` REAL NOT NULL, `lyrics` TEXT NOT NULL, `isrc` TEXT NOT NULL, `releaseDate` TEXT NOT NULL, `genre` TEXT NOT NULL, `trackNumber` INTEGER NOT NULL, `discNumber` INTEGER NOT NULL, `providerSource` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `dateAddedTimestamp` INTEGER NOT NULL, `tagsLoaded` INTEGER NOT NULL, `isVirtualCueTrack` INTEGER NOT NULL DEFAULT 0, `cueStartOffsetMs` INTEGER NOT NULL DEFAULT 0, `cueDurationMs` INTEGER NOT NULL DEFAULT 0, `cueSheetPath` TEXT NOT NULL DEFAULT '')")
                
                // Add any missing columns to downloaded_tracks in case an older version lacked them
                val cols = listOf(
                    "format" to "TEXT NOT NULL DEFAULT 'FLAC'",
                    "bitDepth" to "TEXT NOT NULL DEFAULT '16-bit'",
                    "sampleRate" to "TEXT NOT NULL DEFAULT '44.1 kHz'",
                    "bitrateKbps" to "INTEGER NOT NULL DEFAULT 2840",
                    "albumArtUrl" to "TEXT NOT NULL DEFAULT ''",
                    "localFilePath" to "TEXT NOT NULL DEFAULT ''",
                    "fileSizeMb" to "REAL NOT NULL DEFAULT 34.5",
                    "lyrics" to "TEXT NOT NULL DEFAULT ''",
                    "isrc" to "TEXT NOT NULL DEFAULT ''",
                    "releaseDate" to "TEXT NOT NULL DEFAULT '2024'",
                    "genre" to "TEXT NOT NULL DEFAULT 'Lossless Master'",
                    "trackNumber" to "INTEGER NOT NULL DEFAULT 1",
                    "discNumber" to "INTEGER NOT NULL DEFAULT 1",
                    "providerSource" to "TEXT NOT NULL DEFAULT 'Qobuz Studio Master'",
                    "isFavorite" to "INTEGER NOT NULL DEFAULT 0",
                    "dateAddedTimestamp" to "INTEGER NOT NULL DEFAULT 0",
                    "tagsLoaded" to "INTEGER NOT NULL DEFAULT 1",
                    "isVirtualCueTrack" to "INTEGER NOT NULL DEFAULT 0",
                    "cueStartOffsetMs" to "INTEGER NOT NULL DEFAULT 0",
                    "cueDurationMs" to "INTEGER NOT NULL DEFAULT 0",
                    "cueSheetPath" to "TEXT NOT NULL DEFAULT ''"
                )
                for (pair in cols) {
                    val colName = pair.first
                    val colDef = pair.second
                    if (!hasColumn(db, "downloaded_tracks", colName)) {
                        db.execSQL("ALTER TABLE `downloaded_tracks` ADD COLUMN `$colName` $colDef")
                    }
                }

                // Indices for downloaded_tracks
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_localFilePath` ON `downloaded_tracks` (`localFilePath`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_title_artist` ON `downloaded_tracks` (`title`, `artist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_tracks_album` ON `downloaded_tracks` (`album`)")

                // Ensure extensions exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `extensions` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `version` TEXT NOT NULL, `author` TEXT NOT NULL, `description` TEXT NOT NULL, `repoUrl` TEXT NOT NULL, `isEnabled` INTEGER NOT NULL, `isInstalled` INTEGER NOT NULL, `capabilities` TEXT NOT NULL, `pingMs` INTEGER NOT NULL, `sourceProvider` TEXT NOT NULL, `isOfficial` INTEGER NOT NULL, `downloadUrl` TEXT NOT NULL, `category` TEXT NOT NULL DEFAULT 'download', `iconUrl` TEXT, `sha256` TEXT NOT NULL DEFAULT '', `displayName` TEXT NOT NULL DEFAULT '', `minAppVersion` TEXT NOT NULL DEFAULT '2.0.0', PRIMARY KEY(`id`))")
                val extCols = listOf(
                    "category" to "TEXT NOT NULL DEFAULT 'download'",
                    "iconUrl" to "TEXT DEFAULT NULL",
                    "sha256" to "TEXT NOT NULL DEFAULT ''",
                    "displayName" to "TEXT NOT NULL DEFAULT ''",
                    "minAppVersion" to "TEXT NOT NULL DEFAULT '2.0.0'"
                )
                for (pair in extCols) {
                    if (!hasColumn(db, "extensions", pair.first)) {
                        db.execSQL("ALTER TABLE `extensions` ADD COLUMN `${pair.first}` ${pair.second}")
                    }
                }

                // Ensure download_tasks exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `download_tasks` (`taskId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL, `albumArtUrl` TEXT NOT NULL, `quality` TEXT NOT NULL, `progress` REAL NOT NULL, `speedKbps` REAL NOT NULL, `downloadedBytes` INTEGER NOT NULL, `totalBytes` INTEGER NOT NULL, `status` TEXT NOT NULL, `errorMessage` TEXT, `provider` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `lyricsAvailable` INTEGER NOT NULL, `isrc` TEXT NOT NULL)")

                // Ensure search_history exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `search_history` (`query` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`query`))")

                // Ensure playlists exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `playlists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")

                // Ensure playlist_tracks exists
                db.execSQL("CREATE TABLE IF NOT EXISTS `playlist_tracks` (`playlistId` INTEGER NOT NULL, `trackId` INTEGER NOT NULL, `orderIndex` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `trackId`))")

            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.ensureSchemaVersion5")
                throw e
            }
        }

        private fun hasColumn(db: SupportSQLiteDatabase, tableName: String, columnName: String): Boolean {
            var cursor: android.database.Cursor? = null
            try {
                cursor = db.query("PRAGMA table_info($tableName)", emptyArray())
                val nameIndex = cursor.getColumnIndex("name")
                if (nameIndex != -1) {
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex) == columnName) {
                            return true
                        }
                    }
                }
            } catch (e: Exception) {
                com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.hasColumn - attempt")
            } finally {
                cursor?.close()
            }
            return false
        }

        const val UPGRADE_ONLY_POLICY_NOTICE =
            "Upgrade-only schema policy: Auvelis preserves your library, playlists, and settings across app upgrades using explicit migrations. Downgrading to an older APK is blocked to prevent data loss — export a backup first if you ever need to roll back."

        private fun buildDatabase(context: Context, scope: CoroutineScope, dbName: String): AppDatabase {
            var instanceHolder: AppDatabase? = null
            val db = Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                dbName
            )
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(DatabaseCallback(scope) { instanceHolder ?: INSTANCE })
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_6_7, MIGRATION_5_6, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13)
                // Strict data-safety policy: NEVER silently wipe user data on upgrade OR downgrade.
                // Upgrades use explicit MIGRATION_x_y definitions; downgrades are unsupported without backup.
                .fallbackToDestructiveMigration(false)
                .fallbackToDestructiveMigrationOnDowngrade(false)
                .build()
            instanceHolder = db
            return db
        }

        private class DatabaseCallback(
            private val scope: CoroutineScope,
            private val databaseProvider: () -> AppDatabase?
        ) : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                runCatching {
                    db.execSQL("PRAGMA busy_timeout=5000")
                    db.execSQL("PRAGMA synchronous=NORMAL")
                    db.execSQL("PRAGMA temp_store=MEMORY")
                    db.execSQL("PRAGMA cache_size=-4000")
                    db.execSQL("PRAGMA mmap_size=16777216")
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        val database = databaseProvider() ?: return@launch
                        val dao = database.extensionDao()
                        // Single bulk query instead of 12 sequential round-trips on every startup
                        val existingById = dao.getAllExtensionsDirect().associateBy { it.id }
                        val missing = ArrayList<ExtensionItem>()
                        for (ext in DEFAULT_EXTENSIONS) {
                            val existing = existingById[ext.id]
                            if (existing == null) {
                                missing.add(ext)
                            } else if (existing.displayName.isBlank() || existing.name.isBlank()) {
                                dao.updateExtension(
                                    existing.copy(
                                        name = existing.name.ifBlank { ext.name },
                                        displayName = existing.displayName.ifBlank { ext.displayName.ifBlank { ext.name } }
                                    )
                                )
                            }
                        }
                        if (missing.isNotEmpty()) {
                            dao.insertExtensions(missing)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.onOpen - ensureExtensions")
                    }
                }
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                scope.launch(Dispatchers.IO) {
                    try {
                        val database = databaseProvider()
                        if (database != null) {
                            populateInitialData(database)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        com.anuj.obsidian.ObsidianCrashLogger.logException(e, "AppDatabase.onCreate - attempt")
                    }
                }
            }
        }

        val DEFAULT_EXTENSIONS = listOf(
            ExtensionItem(
                id = "spotify-web",
                name = "Spotify Web",
                version = "1.10.4",
                author = "obsidianapp",
                description = "Spotify metadata provider for Auvelis with complete native release, disc, catalog ID, credits, and artwork metadata plus guarded genre enrichment.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/spotify-web.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "spotify, web, streaming, homefeed",
                pingMs = 15,
                sourceProvider = "Spotify Web",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/spotify-web.sflx",
                category = "integration",
                sha256 = "5ccae8a8c236c97500328a22d69ac039c779179a0c9386e8e3b89e152389dbad"
            ),
            ExtensionItem(
                id = "amazon",
                name = "Amazon Music",
                version = "2.3.14",
                author = "obsidianapp",
                description = "Amazon Music metadata & download provider for Auvelis. Includes complete Amazon Web release metadata, original-resolution artwork, lossless audio, and Dolby Atmos.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/amzn.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "amazon, download, lossless, metadata, search",
                pingMs = 20,
                sourceProvider = "Amazon Music HD",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/amzn.sflx",
                category = "download",
                sha256 = "d45e105b4286d4c7ddc062b73b8190c93099e7f6e4d4586b420e0b31dabcb967"
            ),
            ExtensionItem(
                id = "apple-music",
                name = "Apple Music",
                version = "1.4.14",
                author = "obsidianapp",
                description = "Apple Music metadata and lyrics provider for Auvelis with guarded track matching, bounded caching, resilient requests, and complete release metadata.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/apple-music.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "apple, metadata, lyrics, search",
                pingMs = 42,
                sourceProvider = "Apple Music Lossless",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/apple-music.sflx",
                category = "integration",
                sha256 = "6a45c61e608bd59ad6a000ceedc6ee4ef533599408fd30ea8e673669af86ef17"
            ),
            ExtensionItem(
                id = "soundcloud",
                name = "SoundCloud",
                version = "1.0.12",
                author = "obsidianapp",
                description = "SoundCloud metadata and download provider. Search tracks, albums, playlists, artists. Downloads via direct SoundCloud streams.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/soundcloud.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "soundcloud, download, metadata, search",
                pingMs = 48,
                sourceProvider = "SoundCloud",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/soundcloud.sflx",
                category = "download",
                sha256 = "346781455c4c565ff7e8eaac6dcd8dbfbc9f5dd7dedc5b0113be254ed00327af"
            ),
            ExtensionItem(
                id = "ytmusic-spotiflac",
                name = "YouTube Music",
                version = "2.4.4",
                author = "obsidianapp",
                description = "YouTube Music metadata and download provider with native album, artist, explicit, release, and song-credit metadata plus validated catalog enrichment.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/ytmusic-spotiflac.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "youtube, ytmusic, metadata, search, homefeed, download",
                pingMs = 38,
                sourceProvider = "YouTube Music",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/ytmusic-spotiflac.sflx",
                category = "download",
                iconUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/icons/ytmusic-spotiflac.jpg",
                sha256 = "bf88cf556df132402c4235a2660e941e7135c6d052a4aa204f8a51cd812f8c1e"
            ),
            ExtensionItem(
                id = "deezer",
                name = "Deezer",
                version = "1.3.7",
                author = "obsidianapp",
                description = "Deezer metadata and lossless download provider with complete release, disc, barcode, credits, explicit, genre, rights, link, and high-resolution artwork metadata.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/deezer.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "deezer, download, lossless, metadata, search",
                pingMs = 45,
                sourceProvider = "Deezer Lossless",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/deezer.sflx",
                category = "download",
                sha256 = "39868171eee142f21de323b38c2ee5690e44659496f8e70e01554564b464f292"
            ),
            ExtensionItem(
                id = "qobuz-web",
                name = "Qobuz",
                version = "1.2.23",
                author = "obsidianapp",
                description = "Qobuz metadata and download provider for Auvelis with resilient album search and track recovery, complete release metadata, credits, multi-disc totals, and original artwork.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/qobuz-web.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "qobuz, download, lossless, metadata, search",
                pingMs = 28,
                sourceProvider = "Qobuz Studio Master",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/qobuz-web.sflx",
                category = "download",
                sha256 = "054c1d2c40058b49f5ade17a64442014ddf05944663a12c790a17d63ee99985f"
            ),
            ExtensionItem(
                id = "tidal-web",
                name = "Tidal",
                version = "1.2.9",
                author = "obsidianapp",
                description = "TIDAL metadata, search, and download provider for Auvelis with complete release, credits, explicit, and disc metadata from TIDAL Web.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/tidal-web.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "tidal, download, lossless, metadata, search",
                pingMs = 34,
                sourceProvider = "Tidal HiFi Lossless Master",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/tidal-web.sflx",
                category = "download",
                sha256 = "69ce52eabdd9df6464a30b793b802d3d7be32b331082c02a9bf2b25d1d49114d"
            ),
            ExtensionItem(
                id = "bugs-music",
                name = "Bugs Music",
                version = "2.0.4",
                author = "obsidianapp",
                description = "Bugs Music metadata provider with accurate track and album details, artist catalogs, TOP100, genre charts, and URL imports.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/bugs-music.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "bugs, korean, metadata, search, homefeed",
                pingMs = 24,
                sourceProvider = "Bugs Music",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/bugs-music.sflx",
                category = "integration",
                sha256 = "a20fbc9675ef9fae526be360b74631d02e74b785c57590b3494a20297bf4ec6f"
            ),
            ExtensionItem(
                id = "melon-music",
                name = "Melon Music",
                version = "2.0.4",
                author = "obsidianapp",
                description = "Melon Music metadata provider with song search, album and artist catalogs, DJ playlists, separate TOP100 and HOT100 charts, and URL imports.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/melon-music.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "melon, korean, metadata, search, homefeed, playlist",
                pingMs = 26,
                sourceProvider = "Melon Music",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/melon-music.sflx",
                category = "integration",
                sha256 = "b40d17d70bd8c3395dd948e64dc815b0f29425913632b4fa54cc1d781eb3b94f"
            ),
            ExtensionItem(
                id = "genie-music",
                name = "Genie Music",
                version = "2.0.4",
                author = "obsidianapp",
                description = "Genie Music metadata provider with track details, albums, paginated artist catalogs, TOP200, genre charts, and URL imports.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/genie-music.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "genie, korean, metadata, search, homefeed",
                pingMs = 25,
                sourceProvider = "Genie Music",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/genie-music.sflx",
                category = "integration",
                sha256 = "9ae3e2505bd08969575d001a7262e47323b827860682a52cf1253114becca331"
            ),
            ExtensionItem(
                id = "jiosaavn",
                name = "JioSaavn",
                version = "1.0.8",
                author = "obsidianapp",
                description = "Search and download JioSaavn AAC tracks, with album, playlist, artist metadata and a home feed.",
                repoUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/jiosaavn.sflx",
                isEnabled = true,
                isInstalled = true,
                capabilities = "jiosaavn, metadata, search, homefeed, download",
                pingMs = 19,
                sourceProvider = "JioSaavn Lossless",
                isOfficial = true,
                downloadUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/extensions/jiosaavn.sflx",
                category = "download",
                iconUrl = "https://raw.githubusercontent.com/zarzet/SpotiFLAC-Extension/main/icons/jiosaavn.png",
                sha256 = "be9a231337d7c2b8145c806c5a72f2f1052691ff830c612ac2a0d4e344ec0a92"
            )
        )

        private suspend fun populateInitialData(database: AppDatabase) {
            val extensionDao = database.extensionDao()
            extensionDao.insertExtensions(DEFAULT_EXTENSIONS)
            // Initial state starts with a fresh, clean library
        }
    }
}
