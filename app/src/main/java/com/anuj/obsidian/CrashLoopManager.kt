package com.anuj.obsidian

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashLoopState(
    val isCrashLoopActive: Boolean,
    val crashMessage: String,
    val consecutiveStartupCrashes: Int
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
    private const val CRASH_WINDOW_MS = 30_000L
    private const val CRASH_THRESHOLD = 3
    private val backupTimestampFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

    fun markHealthyLaunch(context: Context) {
        prefs(context).edit()
            .putInt(KEY_CRASH_COUNT, 0)
            .putBoolean(KEY_ACTIVE, false)
            .remove(KEY_MESSAGE)
            .apply()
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

    /**
     * "Reset app data" option: creates a timestamped backup of SharedPreferences and DB files BEFORE
     * clearing the Room database and temporary caches (never wiping arbitrary settings blindly without backup).
     */
    fun backupAndResetAppData(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val appCtx = context.applicationContext
        val stamp = (backupTimestampFormat.get() ?: SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)).format(Date(nowMs))
        val backupDir = File(appCtx.filesDir, "recovery_backups/backup_$stamp").apply { mkdirs() }

        // 1. Back up SharedPreferences XML if present
        val sharedPrefsDir = File(appCtx.dataDirCompat(), "shared_prefs")
        if (sharedPrefsDir.exists() && sharedPrefsDir.isDirectory) {
            val prefsBackupDir = File(backupDir, "shared_prefs").apply { mkdirs() }
            sharedPrefsDir.listFiles()?.forEach { file ->
                if (file.isFile && !file.name.startsWith("obsidian_crash_state")) {
                    runCatching { file.copyTo(File(prefsBackupDir, file.name), overwrite = true) }
                }
            }
        }

        // 2. Back up Room database and WAL/SHM files before deleting database (canonical + legacy names)
        val dbDir = File(appCtx.dataDirCompat(), "databases")
        if (dbDir.exists() && dbDir.isDirectory) {
            val dbBackupDir = File(backupDir, "databases").apply { mkdirs() }
            dbDir.listFiles()?.forEach { file ->
                if (file.isFile && (
                        file.name.startsWith(com.anuj.obsidian.data.local.AppDatabase.DATABASE_NAME) ||
                            file.name.startsWith(com.anuj.obsidian.data.local.AppDatabase.LEGACY_DATABASE_NAME)
                        )
                ) {
                    runCatching { file.copyTo(File(dbBackupDir, file.name), overwrite = true) }
                }
            }
        }

        // 3. Clear Room database + temporary caches only
        runCatching { appCtx.deleteDatabase(com.anuj.obsidian.data.local.AppDatabase.DATABASE_NAME) }
        runCatching { appCtx.deleteDatabase(com.anuj.obsidian.data.local.AppDatabase.LEGACY_DATABASE_NAME) }
        val cacheDirs = listOf("image_cache", "exo_media_cache", "TempMusic", "DirectArtCache")
        for (dirName in cacheDirs) {
            runCatching { File(appCtx.cacheDir, dirName).deleteRecursively() }
        }
        ObsidianCrashLogger.clearLogs()
        restartWithoutWiping(appCtx)

        return backupDir
    }

    fun buildRelaunchIntent(context: Context): Intent? {
        return context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    private fun Context.dataDirCompat(): File = dataDir
}
