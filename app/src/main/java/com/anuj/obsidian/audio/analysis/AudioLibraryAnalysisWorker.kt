package com.anuj.obsidian.audio.analysis

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.yield

/**
 * Background WorkManager worker that scans local tracks missing EBU R128 loudness,
 * BPM, or Musical Key telemetry and persists results into Room.
 */
class AudioLibraryAnalysisWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (isStopped) return Result.retry()
        return try {
            // Never run heavy MediaCodec PCM decoding while song extraction/tag sync or active audio playback is running
            val isExtractingNow = runCatching {
                com.anuj.obsidian.ObsidianApplication.repository.libraryExtractionStatus.value.isExtracting
            }.getOrDefault(false)
            val isPlayingNow = runCatching {
                com.anuj.obsidian.ObsidianApplication.playerManager.isPlaying()
            }.getOrDefault(false)
            if (isExtractingNow || isPlayingNow) {
                return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            }

            val db = AppDatabase.getDatabase(
                applicationContext,
                com.anuj.obsidian.ObsidianApplication.applicationScope
            )
            val dao = db.trackDao()
            val pending = dao.getTracksNeedingAnalysis(limit = 12)
            var deferredMidBatch = false

            for (track in pending) {
                if (isStopped) {
                    deferredMidBatch = true
                    break
                }
                val busyNow = runCatching {
                    com.anuj.obsidian.ObsidianApplication.getRepositoryOrNull()?.libraryExtractionStatus?.value?.isExtracting == true ||
                        com.anuj.obsidian.ObsidianApplication.getPlayerManagerOrNull()?.isPlaying() == true
                }.getOrDefault(false)
                if (busyNow) {
                    deferredMidBatch = true
                    break
                }

                try {
                    val metrics = AudioAnalysisScanner.analyzeFile(applicationContext, track)
                    if (metrics != null) {
                        dao.updateAnalysisMetrics(
                            id = track.id,
                            loudnessLufs = metrics.loudnessLufs,
                            truePeakDb = metrics.truePeakDb,
                            bpm = metrics.bpm,
                            musicalKey = metrics.musicalKey
                        )
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException || e is VirtualMachineError || e is LinkageError) throw e
                    ObsidianCrashLogger.logException(e, "AudioLibraryAnalysisWorker.track.${track.id}")
                }
                kotlinx.coroutines.delay(250L)
                yield()
            }
            if (deferredMidBatch) {
                if (isStopped || runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            } else {
                Result.success()
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException || e is VirtualMachineError || e is LinkageError) throw e
            ObsidianCrashLogger.logException(e, "AudioLibraryAnalysisWorker.doWork")
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val WORK_NAME = "obsidian_audio_library_analysis"
        internal const val MAX_RETRY_ATTEMPTS = 4

        fun enqueue(context: Context, expedited: Boolean = false) {
            runCatching {
                val builder = OneTimeWorkRequestBuilder<AudioLibraryAnalysisWorker>()
                if (expedited) {
                    builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                } else {
                    val constraintsBuilder = androidx.work.Constraints.Builder()
                        .setRequiresCharging(true)
                        .setRequiresBatteryNotLow(true)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        constraintsBuilder.setRequiresDeviceIdle(true)
                    }
                    builder.setConstraints(constraintsBuilder.build())
                }
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, builder.build())
            }.onFailure {
                ObsidianCrashLogger.logException(it, "AudioLibraryAnalysisWorker.enqueue")
            }
        }
    }
}
