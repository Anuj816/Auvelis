package com.anuj.obsidian.audio.fingerprint

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WorkManager background worker for non-playback metadata scraping, acoustic fingerprinting,
 * and artwork/lyrics caching. Replaces dataSync foreground service execution to comply with
 * Android 14+ foreground service execution limits.
 */
class MetadataEnrichmentWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (isStopped) {
                return@withContext Result.retry()
            }
            val isExtractingNow = runCatching {
                ObsidianApplication.repository.libraryExtractionStatus.value.isExtracting
            }.getOrDefault(false)
            if (isExtractingNow) {
                return@withContext if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            }

            val autoApply = inputData.getBoolean(KEY_AUTO_APPLY, true)
            val trackIds = inputData.getLongArray(KEY_TRACK_IDS)
            val enricher = ObsidianApplication.repository.libraryMetadataEnricher

            enricher.executePagedEnrichmentBlocking(
                trackIds = trackIds,
                autoApply = autoApply,
                isStoppedCheck = { isStopped }
            )

            if (isStopped) Result.retry() else Result.success()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException ||
                e is VirtualMachineError ||
                e is LinkageError
            ) {
                throw e
            }
            ObsidianCrashLogger.logException(e, "MetadataEnrichmentWorker.doWork")
            Log.e(TAG, "Background metadata enrichment worker failed", e)
            if (e is SecurityException || e is IllegalArgumentException) {
                Result.failure()
            } else if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "MetadataEnrichmentWorker"
        const val UNIQUE_WORK_NAME = "obsidian_metadata_enrichment_work"
        const val KEY_AUTO_APPLY = "auto_apply"
        const val KEY_TRACK_IDS = "track_ids"
        internal const val MAX_RETRY_ATTEMPTS = 3

        fun enqueue(
            context: Context,
            trackIds: LongArray? = null,
            autoApply: Boolean = true
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val dataBuilder = workDataOf(
                KEY_AUTO_APPLY to autoApply
            )
            // Keep WorkManager Data well under its 10KB payload limit; for >200 tracks,
            // let the worker scan all tracks needing enrichment page-by-page instead of truncating.
            val inputData = if (trackIds != null && trackIds.isNotEmpty() && trackIds.size <= 200) {
                androidx.work.Data.Builder()
                    .putBoolean(KEY_AUTO_APPLY, autoApply)
                    .putLongArray(KEY_TRACK_IDS, trackIds)
                    .build()
            } else {
                dataBuilder
            }

            val request = OneTimeWorkRequestBuilder<MetadataEnrichmentWorker>()
                .setConstraints(constraints)
                .setInputData(inputData)
                .addTag(UNIQUE_WORK_NAME)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel WorkManager metadata enrichment: ${e.message}")
            }
        }
    }
}
