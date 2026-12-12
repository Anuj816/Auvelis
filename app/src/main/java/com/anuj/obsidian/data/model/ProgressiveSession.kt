package com.anuj.obsidian.data.model

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class ProgressiveSessionState {
    DOWNLOADING,
    AVAILABLE_FOR_PLAYBACK,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class ProgressiveSession(
    val trackId: Long,
    val title: String,
    val artist: String,
    val sourceStreamUrl: String,
    val tempFile: File,
    val downloadedBytes: Long,
    val expectedTotalBytes: Long,
    val state: ProgressiveSessionState,
    val error: String? = null
)

object ProgressiveDownloadSessionRegistry {
    private val sessions = ConcurrentHashMap<Long, ProgressiveSession>()
    private val listeners = CopyOnWriteArrayList<(ProgressiveSession) -> Unit>()

    private const val MAX_TERMINAL_SESSIONS = 32

    fun registerSession(session: ProgressiveSession) {
        pruneTerminalSessionsLocked()
        sessions[session.trackId] = session
        notifyListeners(session)
    }

    fun updateSession(trackId: Long, update: (ProgressiveSession) -> ProgressiveSession) {
        val updated = sessions.computeIfPresent(trackId) { _, current -> update(current) } ?: return
        if (updated.state == ProgressiveSessionState.COMPLETED ||
            updated.state == ProgressiveSessionState.FAILED ||
            updated.state == ProgressiveSessionState.CANCELLED
        ) {
            pruneTerminalSessionsLocked()
        }
        notifyListeners(updated)
    }

    private fun pruneTerminalSessionsLocked() {
        if (sessions.size <= MAX_TERMINAL_SESSIONS) return
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext() && sessions.size > MAX_TERMINAL_SESSIONS) {
            val state = iterator.next().value.state
            if (state == ProgressiveSessionState.COMPLETED ||
                state == ProgressiveSessionState.FAILED ||
                state == ProgressiveSessionState.CANCELLED
            ) {
                iterator.remove()
            }
        }
    }

    fun getSession(trackId: Long): ProgressiveSession? = sessions[trackId]

    private fun isActiveState(state: ProgressiveSessionState): Boolean =
        state == ProgressiveSessionState.DOWNLOADING ||
            state == ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK

    internal fun canonicalPathOf(file: File): String =
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

    fun hasActiveDownloads(): Boolean {
        return sessions.values.any { isActiveState(it.state) }
    }

    /**
     * Returns the canonical paths of all temporary download staging files currently owned by
     * active sessions ([ProgressiveSessionState.DOWNLOADING] or [ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK]).
     */
    fun getActiveProtectedCanonicalPaths(): Set<String> {
        if (sessions.isEmpty()) return emptySet()
        val protectedPaths = HashSet<String>()
        for (session in sessions.values) {
            if (isActiveState(session.state)) {
                protectedPaths.add(canonicalPathOf(session.tempFile))
            }
        }
        return protectedPaths
    }

    /**
     * Returns true when [file] matches the canonical path (or an active sidecar such as `.part`/`.ytdl`)
     * of a session currently in [ProgressiveSessionState.DOWNLOADING] or
     * [ProgressiveSessionState.AVAILABLE_FOR_PLAYBACK].
     *
     * Sessions in COMPLETED, FAILED, or CANCELLED states are never protected so abandoned files
     * remain eligible for safe cleanup.
     */
    fun isFileProtected(file: File): Boolean {
        if (sessions.isEmpty()) return false
        val targetCanonical = canonicalPathOf(file)
        for (session in sessions.values) {
            if (!isActiveState(session.state)) continue
            val sessionCanonical = canonicalPathOf(session.tempFile)
            if (targetCanonical == sessionCanonical ||
                targetCanonical.startsWith("$sessionCanonical.")
            ) {
                return true
            }
        }
        return false
    }

    fun findSession(trackId: Long, title: String, artist: String): ProgressiveSession? {
        val byId = sessions[trackId]?.takeIf {
            it.state != ProgressiveSessionState.FAILED && it.state != ProgressiveSessionState.CANCELLED
        }
        if (byId != null) return byId
        return sessions.values.firstOrNull {
            it.state != ProgressiveSessionState.FAILED &&
                it.state != ProgressiveSessionState.CANCELLED &&
                it.title.equals(title, ignoreCase = true) &&
                it.artist.equals(artist, ignoreCase = true)
        }
    }

    fun removeSession(trackId: Long) {
        sessions.remove(trackId)
    }

    fun addListener(listener: (ProgressiveSession) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (ProgressiveSession) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(session: ProgressiveSession) {
        listeners.forEach { listener ->
            try {
                listener(session)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("ProgressiveRegistry", "Listener failed: ${e.message}")
            }
        }
    }
}
