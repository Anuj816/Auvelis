package com.anuj.obsidian.data.remote.ytdlp

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.anuj.obsidian.ObsidianCrashLogger
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Silent periodic background worker that checks PyPI for newer pure-Python `yt-dlp` and
 * `yt-dlp-ejs` releases and installs them transparently with zero notifications, dialogs,
 * or foreground UI interruptions.
 *
 * Enforces [YtDlpRuntimePolicy]:
 * - Default policy ([YtDlpAutoUpdatePolicy.UNMETERED_ONLY]) requires [NetworkType.UNMETERED].
 * - [YtDlpAutoUpdatePolicy.ANY_NETWORK] requires [NetworkType.CONNECTED].
 * - [YtDlpAutoUpdatePolicy.DISABLED] cancels unique work and schedules nothing.
 * - Never initializes Python/Chaquopy on low-RAM, battery-saver, or background-restricted devices.
 */
class YtDlpAutoUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (isStopped) return Result.retry()
        return try {
            val gateDecision = YtDlpRuntimePolicy.evaluateAutomaticUpdateGate(applicationContext)
            if (gateDecision is AutoUpdateGateDecision.Denied) {
                if (gateDecision.reason == AutoUpdateDenyReason.DISABLED) {
                    return Result.failure()
                }
                return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
            }

            val outcome = YtDlpUpdater.checkAndInstallSilentlyIfAvailable(applicationContext)
            if (isStopped) Result.retry() else mapOutcomeToWorkResult(outcome, runAttemptCount)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is LinkageError) throw t
            ObsidianCrashLogger.logException(t, "YtDlpAutoUpdateWorker.doWork")
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "YtDlpAutoUpdateWorker"
        internal const val WORK_NAME = "obsidian_ytdlp_silent_auto_update"
        internal const val REPEAT_INTERVAL_HOURS = 12L
        internal const val FLEX_INTERVAL_HOURS = 3L
        internal const val MAX_RETRY_ATTEMPTS = 3

        internal fun mapOutcomeToWorkResult(
            outcome: YtDlpUpdater.SilentAutoUpdateResult,
            runAttemptCount: Int
        ): Result {
            return when (outcome) {
                is YtDlpUpdater.SilentAutoUpdateResult.Updated -> {
                    Log.i(TAG, "Background auto-update applied: ${outcome.previousVersion} -> ${outcome.newVersion}")
                    Result.success()
                }
                is YtDlpUpdater.SilentAutoUpdateResult.Failed -> {
                    Log.d(TAG, "Background auto-update failed: ${outcome.reason}")
                    if (outcome.isRetryable && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure()
                    }
                }
                is YtDlpUpdater.SilentAutoUpdateResult.SkippedPolicy -> {
                    if (outcome.reason == AutoUpdateDenyReason.DISABLED) {
                        Result.failure()
                    } else if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure()
                    }
                }
                else -> Result.success()
            }
        }

        internal fun requiredNetworkTypeForPolicy(policy: YtDlpAutoUpdatePolicy): NetworkType? {
            return when (policy) {
                YtDlpAutoUpdatePolicy.UNMETERED_ONLY -> NetworkType.UNMETERED
                YtDlpAutoUpdatePolicy.ANY_NETWORK -> NetworkType.CONNECTED
                YtDlpAutoUpdatePolicy.DISABLED -> null
            }
        }

        internal fun buildPeriodicWorkRequest(
            policy: YtDlpAutoUpdatePolicy = YtDlpAutoUpdatePolicy.UNMETERED_ONLY
        ): PeriodicWorkRequest? {
            val networkType = requiredNetworkTypeForPolicy(policy) ?: return null
            return PeriodicWorkRequestBuilder<YtDlpAutoUpdateWorker>(
                REPEAT_INTERVAL_HOURS,
                TimeUnit.HOURS,
                FLEX_INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(networkType)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .build()
        }

        fun scheduleForCurrentPolicy(context: Context, replaceExisting: Boolean = false) {
            val appCtx = context.applicationContext ?: context
            val policy = YtDlpRuntimePolicy.getAutoUpdatePolicy(appCtx)
            scheduleForPolicy(appCtx, policy, replaceExisting = replaceExisting)
        }

        fun scheduleForPolicy(
            context: Context,
            policy: YtDlpAutoUpdatePolicy,
            replaceExisting: Boolean = false
        ) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                val request = buildPeriodicWorkRequest(policy)
                if (request == null) {
                    wm.cancelUniqueWork(WORK_NAME)
                    return@runCatching
                }
                val existingPolicy = if (replaceExisting) {
                    ExistingPeriodicWorkPolicy.UPDATE
                } else {
                    ExistingPeriodicWorkPolicy.KEEP
                }
                wm.enqueueUniquePeriodicWork(WORK_NAME, existingPolicy, request)
            }.onFailure {
                ObsidianCrashLogger.logException(it, "YtDlpAutoUpdateWorker.scheduleForPolicy")
            }
        }

        fun schedule(context: Context) {
            scheduleForCurrentPolicy(context, replaceExisting = false)
        }
    }
}
