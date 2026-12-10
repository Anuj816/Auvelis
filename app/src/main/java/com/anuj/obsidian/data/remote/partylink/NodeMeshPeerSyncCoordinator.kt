package com.anuj.obsidian.data.remote.partylink

import com.anuj.obsidian.data.remote.unified.DownloadErrorCategory
import com.anuj.obsidian.data.remote.unified.DownloadErrorClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded, optional LAN peer-synchronization coordinator used by [ObsidianPartyLinkManager].
 *
 * Isolation & reliability guarantees:
 * - Bounded per-attempt timeout ([connectTimeoutMs]) so unreachable peers fail promptly as
 *   [DownloadErrorCategory.PEER_TIMEOUT].
 * - Bounded exponential backoff ([maxAttempts], [baseBackoffMs], [maxBackoffMs]) — never runs
 *   unbounded background retry loops.
 * - Deduplicates concurrent sync requests targeting the same peer ID ([DuplicateIgnored]).
 * - Distinguishes partial success from complete failure in batch sync reports.
 * - Strictly optional: peer timeouts or sync failures never throw into or block ordinary
 *   local playback or independent audio downloads.
 */
class NodeMeshPeerSyncCoordinator(
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val backoffDelayFn: suspend (Long) -> Unit = { ms -> delay(ms) }
) {
    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 3_000L
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_BASE_BACKOFF_MS = 350L
        const val DEFAULT_MAX_BACKOFF_MS = 2_500L
        const val DEFAULT_STALE_PEER_MS = 6_000L
    }

    sealed class PeerSyncResult {
        data class Synced(
            val peerId: String,
            val attemptsUsed: Int
        ) : PeerSyncResult()

        data class DuplicateIgnored(
            val peerId: String
        ) : PeerSyncResult()

        data class Failed(
            val peerId: String,
            val errorCategory: DownloadErrorCategory,
            val attemptsUsed: Int,
            val diagnosticMessage: String
        ) : PeerSyncResult()
    }

    data class PeerBatchSyncReport(
        val totalPeers: Int,
        val syncedPeerIds: List<String>,
        val failedPeers: Map<String, DownloadErrorCategory>,
        val duplicateSkippedIds: List<String>,
        val progress: Float
    ) {
        val syncedCount: Int get() = syncedPeerIds.size
        val failedCount: Int get() = failedPeers.size
        val isCompleteSuccess: Boolean get() = totalPeers > 0 && failedCount == 0 && syncedCount == totalPeers
        val isPartialSuccess: Boolean get() = syncedCount > 0 && failedCount > 0
        val isCompleteFailure: Boolean get() = totalPeers > 0 && syncedCount == 0 && failedCount > 0
    }

    private val inFlightPeerIds = ConcurrentHashMap.newKeySet<String>()

    fun isSyncInFlight(peerId: String): Boolean = inFlightPeerIds.contains(peerId.trim())

    /**
     * Synchronizes with a single optional peer using bounded timeout, exponential backoff,
     * and duplicate-request suppression.
     */
    suspend fun syncPeer(
        peerId: String,
        probeAndSync: suspend (attempt: Int) -> Boolean
    ): PeerSyncResult {
        val cleanId = peerId.trim()
        if (cleanId.isBlank()) {
            return PeerSyncResult.Failed(
                peerId = cleanId,
                errorCategory = DownloadErrorCategory.PEER_TIMEOUT,
                attemptsUsed = 0,
                diagnosticMessage = "Invalid empty peer identifier"
            )
        }
        if (!inFlightPeerIds.add(cleanId)) {
            return PeerSyncResult.DuplicateIgnored(cleanId)
        }
        try {
            val boundedMax = maxAttempts.coerceIn(1, 5)
            var lastCategory = DownloadErrorCategory.PEER_TIMEOUT
            var lastDiag = "Peer timed out during sync"
            var attemptsExecuted = 0

            for (attempt in 1..boundedMax) {
                currentCoroutineContext().ensureActive()
                if (attempt > 1) {
                    val delayMs = DownloadErrorClassifier.computeBackoffMs(
                        attempt = attempt - 1,
                        baseDelayMs = baseBackoffMs,
                        maxDelayMs = maxBackoffMs
                    )
                    backoffDelayFn(delayMs)
                    currentCoroutineContext().ensureActive()
                }
                attemptsExecuted = attempt
                try {
                    val ok = withTimeout(connectTimeoutMs.coerceAtLeast(50L)) {
                        probeAndSync(attempt)
                    }
                    if (ok) {
                        return PeerSyncResult.Synced(peerId = cleanId, attemptsUsed = attempt)
                    }
                    lastCategory = DownloadErrorCategory.PEER_TIMEOUT
                    lastDiag = "Peer '$cleanId' did not acknowledge sync within ${connectTimeoutMs}ms"
                } catch (_: TimeoutCancellationException) {
                    // TimeoutCancellationException is a CancellationException subclass, but originates
                    // from our local bounded withTimeout — verify parent coroutine is still active.
                    currentCoroutineContext().ensureActive()
                    lastCategory = DownloadErrorCategory.PEER_TIMEOUT
                    lastDiag = "Peer '$cleanId' timed out after ${connectTimeoutMs}ms"
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val classified = DownloadErrorClassifier.classifyThrowable(t)
                    lastCategory = if (classified == DownloadErrorCategory.CONNECTION_TIMEOUT ||
                        classified == DownloadErrorCategory.UNKNOWN
                    ) {
                        DownloadErrorCategory.PEER_TIMEOUT
                    } else {
                        classified
                    }
                    lastDiag = DownloadErrorClassifier.sanitizeDiagnosticMessage(t.message)
                        .ifBlank { lastCategory.userMessage }
                    if (!lastCategory.isRetryable) {
                        break
                    }
                }
            }

            return PeerSyncResult.Failed(
                peerId = cleanId,
                errorCategory = lastCategory,
                attemptsUsed = attemptsExecuted,
                diagnosticMessage = lastDiag
            )
        } finally {
            inFlightPeerIds.remove(cleanId)
        }
    }

    /**
     * Synchronizes a set of peers sequentially/boundedly and returns an accurate report
     * distinguishing complete success, partial success, and complete failure.
     */
    suspend fun syncPeers(
        peerIds: List<String>,
        onProgress: (Float) -> Unit = {},
        probeAndSync: suspend (peerId: String, attempt: Int) -> Boolean
    ): PeerBatchSyncReport {
        val uniquePeers = peerIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (uniquePeers.isEmpty()) {
            onProgress(1f)
            return PeerBatchSyncReport(
                totalPeers = 0,
                syncedPeerIds = emptyList(),
                failedPeers = emptyMap(),
                duplicateSkippedIds = emptyList(),
                progress = 1f
            )
        }

        val synced = mutableListOf<String>()
        val failed = LinkedHashMap<String, DownloadErrorCategory>()
        val skipped = mutableListOf<String>()

        uniquePeers.forEachIndexed { idx, peerId ->
            currentCoroutineContext().ensureActive()
            when (val res = syncPeer(peerId) { attempt -> probeAndSync(peerId, attempt) }) {
                is PeerSyncResult.Synced -> synced.add(peerId)
                is PeerSyncResult.DuplicateIgnored -> skipped.add(peerId)
                is PeerSyncResult.Failed -> failed[peerId] = res.errorCategory
            }
            onProgress(((idx + 1).toFloat() / uniquePeers.size.toFloat()).coerceIn(0f, 1f))
        }

        val finalProgress = if (synced.isEmpty() && failed.isNotEmpty()) {
            0f
        } else {
            (synced.size.toFloat() / uniquePeers.size.toFloat()).coerceIn(0f, 1f)
        }
        return PeerBatchSyncReport(
            totalPeers = uniquePeers.size,
            syncedPeerIds = synced,
            failedPeers = failed,
            duplicateSkippedIds = skipped,
            progress = finalProgress
        )
    }

    /**
     * Checks whether a peer whose last beacon arrived at [lastSeenEpochMs] has timed out.
     */
    fun isPeerTimedOut(
        lastSeenEpochMs: Long,
        nowEpochMs: Long = System.currentTimeMillis(),
        staleTimeoutMs: Long = DEFAULT_STALE_PEER_MS
    ): Boolean {
        if (lastSeenEpochMs <= 0L) return true
        return (nowEpochMs - lastSeenEpochMs) > staleTimeoutMs.coerceAtLeast(1_000L)
    }
}
