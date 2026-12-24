package com.anuj.obsidian.data.repository

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Weekly scheduled auto-backup worker that snapshots Room playlists, favorites, listening history,
 * and non-credential settings to `filesDir/backups/obsidian_auto_backup.json`.
 */
class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (isStopped) return Result.retry()
        return try {
            val file = runBackupNow(applicationContext)
            when {
                isStopped -> Result.retry()
                file != null -> Result.success()
                runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is LinkageError) throw e
            ObsidianCrashLogger.logException(e, "AutoBackupWorker.doWork")
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val WORK_NAME = "obsidian_weekly_auto_backup"
        internal const val MAX_RETRY_ATTEMPTS = 3
        private val backupWriteMutex = kotlinx.coroutines.sync.Mutex()

        suspend fun runBackupNow(context: Context): File? = withContext(Dispatchers.IO) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!backupWriteMutex.tryLock()) {
                // Another backup is already running; wait for it to finish cleanly rather than racing on disk
                backupWriteMutex.lock()
            }
            val workerScope = CoroutineScope(
                SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("AutoBackupWorker")
            )
            try {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                com.anuj.obsidian.util.runCatchingCancellable {
                    val appCtx = context.applicationContext
                    val db = AppDatabase.getDatabase(appCtx, com.anuj.obsidian.ObsidianApplication.applicationScope)
                    // Reuse the singleton repository: a second SettingsRepository has its own
                    // write lock and stale _settings, so its writes get clobbered by (and
                    // clobber) the main instance.
                    val settingsRepo = com.anuj.obsidian.ObsidianApplication.getRepositoryOrNull()?.settingsRepository
                        ?: SettingsRepository(appCtx, db.trackDao(), workerScope)
                    val now = System.currentTimeMillis()
                    val json = ObsidianBackupManager.buildBackupJson(
                        database = db,
                        settings = settingsRepo.settings.value,
                        exportedAtMs = now,
                        context = appCtx
                    )
                    if (json.toByteArray(Charsets.UTF_8).size > ObsidianBackupManager.MAX_BACKUP_BYTES) {
                        throw IllegalStateException("Auto-backup exceeds the ${ObsidianBackupManager.MAX_BACKUP_BYTES / (1024 * 1024)} MB restore limit; skipping write")
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val dir = File(appCtx.filesDir, "backups").apply { mkdirs() }
                    val outFile = File(dir, "obsidian_auto_backup.json")
                    ObsidianBackupManager.writeBackupFileAtomically(outFile, json)
                    settingsRepo.persistAutoBackupConfig(
                        enabled = settingsRepo.settings.value.scheduledAutoBackupEnabled,
                        lastTimestamp = now
                    )
                    outFile
                }.onFailure {
                    ObsidianCrashLogger.logException(it, "AutoBackupWorker.runBackupNow")
                }.getOrNull()
            } finally {
                workerScope.cancel()
                backupWriteMutex.unlock()
            }
        }

        fun scheduleIfEnabled(context: Context, enabled: Boolean) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!enabled) {
                    wm.cancelUniqueWork(WORK_NAME)
                } else {
                    val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(7, TimeUnit.DAYS).build()
                    wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
                }
            }.onFailure {
                ObsidianCrashLogger.logException(it, "AutoBackupWorker.scheduleIfEnabled")
            }
        }
    }
}
