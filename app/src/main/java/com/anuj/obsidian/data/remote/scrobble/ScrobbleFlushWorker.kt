package com.anuj.obsidian.data.remote.scrobble

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AppDatabase
import com.anuj.obsidian.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Flushes offline-queued Last.fm and ListenBrainz scrobbles once network connectivity returns.
 */
class ScrobbleFlushWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (isStopped) return Result.retry()
        val workerScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ScrobbleFlushWorker")
        )
        return try {
            val db = AppDatabase.getDatabase(applicationContext, workerScope)
            val settingsRepo = SettingsRepository(applicationContext, db.trackDao(), workerScope)
            ScrobbleManager.flushPendingScrobbles(
                pendingDao = db.pendingScrobbleDao(),
                settings = settingsRepo.settings.value
            )
            if (isStopped) return Result.retry()
            val remaining = db.pendingScrobbleDao().getAllPending()
            when {
                remaining.isEmpty() -> Result.success()
                runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is LinkageError) throw e
            ObsidianCrashLogger.logException(e, "ScrobbleFlushWorker.doWork")
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        } finally {
            workerScope.cancel()
        }
    }

    companion object {
        private const val WORK_NAME = "obsidian_scrobble_flush"
        internal const val MAX_RETRY_ATTEMPTS = 5

        fun enqueue(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<ScrobbleFlushWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, req)
            }.onFailure {
                ObsidianCrashLogger.logException(it, "ScrobbleFlushWorker.enqueue")
            }
        }
    }
}
