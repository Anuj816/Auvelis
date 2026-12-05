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
            val remaining = db.pendingScrobbleDao().getAllPending()
            if (remaining.isNotEmpty()) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ObsidianCrashLogger.logException(e, "ScrobbleFlushWorker.doWork")
            Result.retry()
        } finally {
            workerScope.cancel()
        }
    }

    companion object {
        private const val WORK_NAME = "obsidian_scrobble_flush"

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
