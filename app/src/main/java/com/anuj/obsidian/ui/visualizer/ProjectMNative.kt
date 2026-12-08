package com.anuj.obsidian.ui.visualizer

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PresetLoadEvent(
    val name: String,
    val ok: Boolean,
    val message: String?,
    val path: String? = null
)

object ProjectMNative {
    private const val TAG = "ProjectMNative"
    private const val MAX_LIVE_SESSIONS = 64

    @Volatile
    private var nativeLibraryLoaded = false

    @Volatile
    internal var isLoadedOverrideForTesting: Boolean? = null

    val isLoaded: Boolean
        get() = isLoadedOverrideForTesting ?: nativeLibraryLoaded

    val presetEvents = MutableSharedFlow<PresetLoadEvent>(extraBufferCapacity = 8)

    private val _isActiveFlow = MutableStateFlow(false)
    val isActiveFlow: StateFlow<Boolean> = _isActiveFlow.asStateFlow()

    @Volatile
    var isNativeInitialized = false
        private set

    internal interface NativeBridge {
        fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean
        fun nativeResize(width: Int, height: Int)
        fun nativeRender()
        fun nativeAddPcmF32(samples: FloatArray, channels: Int)
        fun nativeSetTextureSearchPaths(paths: Array<String>) = Unit
        fun nativeSetTextureSearchPaths(paths: Array<String>, force: Boolean) = nativeSetTextureSearchPaths(paths)
        fun nativeLoadPreset(path: String, smooth: Boolean): Boolean
        fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean
        fun nativeSetBeatSensitivity(value: Float)
        fun nativeSetMeshSize(width: Int, height: Int)
        fun nativeSetSoftCutDuration(seconds: Double)
        fun nativeGetLastPresetError(): String?
        fun nativeDestroy()
    }

    private var lastAppliedTexturePaths: List<String>? = null

    @Volatile
    internal var nativeBridgeOverride: NativeBridge? = null

    private var nextSessionCounter = 0

    @Volatile
    private var activeSessionId = 0

    // All allocated sessions that have NOT been permanently destroyed (survives temporary detach/reattach)
    private val liveSessions = LinkedHashSet<Int>()

    // Currently attached sessions in recency order; top of stack owns activeSessionId
    private val attachedSessions = ArrayDeque<Int>()
    private var totalSessionUnregistrations = 0

    // Lock hierarchy: nativeLock -> pcmLock (pcmLock NEVER acquires nativeLock).
    private val nativeLock = Any()
    private val pcmLock = Any()

    init {
        try {
            System.loadLibrary("c++_shared")
            Log.d(TAG, "Loaded c++_shared successfully")
        } catch (e: Throwable) {
            Log.d(TAG, "c++_shared load notice: ${e.message}")
        }

        try {
            System.loadLibrary("obsidian_projectm")
            nativeLibraryLoaded = true
            Log.i(TAG, "Successfully loaded obsidian_projectm JNI library")
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "Failed to load obsidian_projectm: ${e.message}. Trying debug variant...")
            try {
                System.loadLibrary("obsidian_projectmd")
                nativeLibraryLoaded = true
                Log.i(TAG, "Successfully loaded obsidian_projectmd JNI library fallback")
            } catch (e2: Throwable) {
                Log.e(TAG, "Failed to load obsidian_projectm / obsidian_projectmd: ${e2.message}", e2)
                nativeLibraryLoaded = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading obsidian_projectm: ${e.message}", e)
            nativeLibraryLoaded = false
        }
    }

    private fun pruneStaleDetachedSessionsLocked() {
        if (liveSessions.size <= MAX_LIVE_SESSIONS) return
        val iterator = liveSessions.iterator()
        while (liveSessions.size > MAX_LIVE_SESSIONS && iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate != activeSessionId && !attachedSessions.contains(candidate)) {
                iterator.remove()
            }
        }
    }

    fun createSession(): Int {
        synchronized(nativeLock) {
            val newId = ++nextSessionCounter
            liveSessions.add(newId)
            attachedSessions.addLast(newId)
            activeSessionId = newId
            pruneStaleDetachedSessionsLocked()
            return newId
        }
    }

    /**
     * Re-attaches a previously detached live session so a reused view can regain native ownership
     * after [onAttachedToWindow]. Returns false if the session was permanently destroyed.
     */
    fun attachSession(sessionId: Int): Boolean {
        synchronized(nativeLock) {
            if (sessionId <= 0 || !liveSessions.contains(sessionId)) {
                return false
            }
            attachedSessions.remove(sessionId)
            attachedSessions.addLast(sessionId)
            activeSessionId = sessionId
            return true
        }
    }

    /**
     * Temporarily detaches [sessionId] (e.g. during [onDetachedFromWindow]): releases native GL
     * resources if this session currently owns them and hands active ownership to any remaining
     * attached view, while keeping [sessionId] live for a future [attachSession] on reattachment.
     */
    fun detachSession(sessionId: Int) {
        synchronized(nativeLock) {
            if (sessionId <= 0) return
            attachedSessions.remove(sessionId)
            if (sessionId == activeSessionId) {
                safeDestroyLocked()
                activeSessionId = attachedSessions.lastOrNull() ?: 0
            }
        }
    }

    fun isSessionActive(sessionId: Int): Boolean {
        synchronized(nativeLock) {
            return sessionId == 0 || sessionId == activeSessionId
        }
    }

    /**
     * Destroys only the active native GL instance if [sessionId] is the current owner, while
     * keeping [sessionId] live and attached so a subsequent [surfaceCreated] (e.g. after
     * ON_STOP/ON_RESUME or EGL context loss) can re-initialize projectM cleanly.
     */
    fun destroyNativeInstanceForSession(sessionId: Int) {
        synchronized(nativeLock) {
            if (sessionId == 0 || sessionId == activeSessionId) {
                safeDestroyLocked()
            }
        }
    }

    /**
     * Permanently unregisters [sessionId] exactly once. Returns true if this call unregistered the
     * session, or false if it was already unregistered or unknown.
     */
    fun destroySession(sessionId: Int): Boolean {
        synchronized(nativeLock) {
            val wasLive = liveSessions.remove(sessionId)
            attachedSessions.remove(sessionId)
            if (sessionId == activeSessionId) {
                safeDestroyLocked()
                activeSessionId = attachedSessions.lastOrNull() ?: 0
            }
            if (wasLive) {
                totalSessionUnregistrations++
            }
            return wasLive
        }
    }

    internal fun activeSessionIdForTesting(): Int = synchronized(nativeLock) { activeSessionId }

    internal fun registeredSessionCountForTesting(): Int = synchronized(nativeLock) { liveSessions.size }

    internal fun attachedSessionCountForTesting(): Int = synchronized(nativeLock) { attachedSessions.size }

    internal fun isSessionLiveForTesting(sessionId: Int): Boolean =
        synchronized(nativeLock) { liveSessions.contains(sessionId) }

    internal fun totalSessionUnregistrationsForTesting(): Int =
        synchronized(nativeLock) { totalSessionUnregistrations }

    internal fun resetSessionsForTesting() {
        synchronized(nativeLock) {
            isNativeInitialized = false
            _isActiveFlow.value = false
            synchronized(pcmLock) {
                // Drain any concurrent test PCM writer before resetting
            }
            liveSessions.clear()
            attachedSessions.clear()
            activeSessionId = 0
            nextSessionCounter = 0
            totalSessionUnregistrations = 0
            lastAppliedTexturePaths = null
            nativeBridgeOverride = null
            isLoadedOverrideForTesting = null
        }
    }

    private fun invokeInit(width: Int, height: Int, presetPath: String?): Boolean {
        return nativeBridgeOverride?.nativeInit(width, height, presetPath)
            ?: nativeInit(width, height, presetPath)
    }

    private fun invokeResize(width: Int, height: Int) {
        nativeBridgeOverride?.nativeResize(width, height) ?: nativeResize(width, height)
    }

    private fun invokeRender() {
        nativeBridgeOverride?.nativeRender() ?: nativeRender()
    }

    private fun invokeAddPcmF32(samples: FloatArray, channels: Int) {
        nativeBridgeOverride?.nativeAddPcmF32(samples, channels) ?: nativeAddPcmF32(samples, channels)
    }

    private fun invokeSetTextureSearchPaths(paths: Array<String>, force: Boolean) {
        nativeBridgeOverride?.nativeSetTextureSearchPaths(paths, force) ?: nativeSetTextureSearchPaths(paths, force)
    }

    private fun invokeLoadPreset(path: String, smooth: Boolean): Boolean {
        return nativeBridgeOverride?.nativeLoadPreset(path, smooth) ?: nativeLoadPreset(path, smooth)
    }

    private fun invokeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean {
        return nativeBridgeOverride?.nativeLoadPresetDataSmooth(data, smooth)
            ?: nativeLoadPresetDataSmooth(data, smooth)
    }

    private fun invokeSetBeatSensitivity(value: Float) {
        nativeBridgeOverride?.nativeSetBeatSensitivity(value) ?: nativeSetBeatSensitivity(value)
    }

    private fun invokeSetMeshSize(width: Int, height: Int) {
        nativeBridgeOverride?.nativeSetMeshSize(width, height) ?: nativeSetMeshSize(width, height)
    }

    private fun invokeSetSoftCutDuration(seconds: Double) {
        nativeBridgeOverride?.nativeSetSoftCutDuration(seconds) ?: nativeSetSoftCutDuration(seconds)
    }

    private fun invokeGetLastPresetError(): String? {
        return nativeBridgeOverride?.nativeGetLastPresetError() ?: nativeGetLastPresetError()
    }

    private fun invokeDestroy() {
        nativeBridgeOverride?.nativeDestroy() ?: nativeDestroy()
    }

    fun safeInit(width: Int, height: Int, presetPath: String?, sessionId: Int = 0): Boolean {
        synchronized(nativeLock) {
            if (!isLoaded) return false
            if (sessionId != 0 && sessionId != activeSessionId) return false
            return try {
                val result = invokeInit(width.coerceAtLeast(64), height.coerceAtLeast(64), presetPath)
                isNativeInitialized = result
                _isActiveFlow.value = result
                result
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.e(TAG, "nativeInit threw: ${t.message}", t)
                isNativeInitialized = false
                _isActiveFlow.value = false
                false
            }
        }
    }

    fun safeResize(width: Int, height: Int, sessionId: Int = 0) {
        synchronized(nativeLock) {
            if (!isLoaded || !isNativeInitialized) return
            if (sessionId != 0 && sessionId != activeSessionId) return
            try {
                invokeResize(width.coerceAtLeast(64), height.coerceAtLeast(64))
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeResize threw: ${t.message}")
            }
        }
    }

    fun safeRender(sessionId: Int = 0) {
        synchronized(nativeLock) {
            if (!isLoaded || !isNativeInitialized) return
            if (sessionId != 0 && sessionId != activeSessionId) return
            try {
                invokeRender()
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.e(TAG, "nativeRender threw: ${t.message}", t)
            }
        }
    }

    fun safeAddPcmF32(samples: FloatArray, channels: Int, sessionId: Int = 0) {
        if (!isLoaded || !isNativeInitialized || samples.isEmpty()) return
        if (sessionId != 0 && sessionId != activeSessionId) return
        synchronized(pcmLock) {
            if (!isLoaded || !isNativeInitialized || samples.isEmpty()) return
            if (sessionId != 0 && sessionId != activeSessionId) return
            try {
                invokeAddPcmF32(samples, channels.coerceIn(1, 32))
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeAddPcmF32 threw: ${t.message}")
            }
        }
    }

    fun safeSetTexturePaths(paths: List<String>, force: Boolean = false) {
        synchronized(nativeLock) {
            if (!isLoaded) return
            val cleaned = paths.filter { it.isNotBlank() }
            if (!force && cleaned == lastAppliedTexturePaths) return
            lastAppliedTexturePaths = cleaned
            try {
                invokeSetTextureSearchPaths(cleaned.toTypedArray(), force)
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeSetTextureSearchPaths threw: ${t.message}")
            }
        }
    }

    fun safeLoadPreset(path: String, smooth: Boolean = false, sessionId: Int = 0): Boolean {
        synchronized(nativeLock) {
            if (!isLoaded || !isNativeInitialized || path.isBlank()) return false
            if (sessionId != 0 && sessionId != activeSessionId) return false
            return try {
                invokeLoadPreset(path, smooth)
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.e(TAG, "nativeLoadPreset threw: ${t.message}", t)
                false
            }
        }
    }

    fun safeLoadPresetData(data: String, sessionId: Int = 0): Boolean {
        return safeLoadPresetDataSmooth(data, smooth = false, sessionId = sessionId)
    }

    fun safeLoadPresetDataSmooth(data: String, smooth: Boolean, sessionId: Int = 0): Boolean {
        synchronized(nativeLock) {
            if (!isLoaded || !isNativeInitialized || data.isBlank()) return false
            if (sessionId != 0 && sessionId != activeSessionId) return false
            return try {
                invokeLoadPresetDataSmooth(data, smooth)
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.e(TAG, "nativeLoadPresetDataSmooth threw: ${t.message}", t)
                false
            }
        }
    }

    fun safeSetBeatSensitivity(value: Float) {
        synchronized(nativeLock) {
            if (!isLoaded) return
            val safeValue = if (value.isFinite()) value.coerceIn(0.1f, 5.0f) else 1.0f
            try {
                invokeSetBeatSensitivity(safeValue)
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeSetBeatSensitivity threw: ${t.message}")
            }
        }
    }

    fun safeSetMeshSize(width: Int, height: Int) {
        synchronized(nativeLock) {
            if (!isLoaded) return
            try {
                invokeSetMeshSize(width.coerceIn(16, 64), height.coerceIn(12, 48))
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeSetMeshSize threw: ${t.message}")
            }
        }
    }

    fun safeSetSoftCutDuration(seconds: Double) {
        synchronized(nativeLock) {
            if (!isLoaded) return
            val safeSeconds = if (seconds.isFinite()) seconds.coerceIn(0.0, 15.0) else 2.5
            try {
                invokeSetSoftCutDuration(safeSeconds)
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeSetSoftCutDuration threw: ${t.message}")
            }
        }
    }

    fun safeGetLastPresetError(): String? {
        synchronized(nativeLock) {
            if (!isLoaded) return null
            return try {
                invokeGetLastPresetError()
            } catch (t: Throwable) {
                if (t is VirtualMachineError) throw t
                Log.w(TAG, "nativeGetLastPresetError threw: ${t.message}")
                null
            }
        }
    }

    fun safeDestroy() {
        synchronized(nativeLock) {
            safeDestroyLocked()
        }
    }

    private fun safeDestroyLocked() {
        if (!isLoaded || !isNativeInitialized) return
        // Flip initialized state BEFORE draining PCM or calling JNI destroy so concurrent PCM
        // writers immediately bail out on the volatile check and never race teardown.
        isNativeInitialized = false
        _isActiveFlow.value = false
        lastAppliedTexturePaths = null
        // Fence: wait for any in-flight nativeAddPcmF32 call to exit before destroying native state.
        // Deadlock-free because safeAddPcmF32 acquires only pcmLock and never nativeLock.
        synchronized(pcmLock) {
            // Drain barrier only
        }
        try {
            invokeDestroy()
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            Log.w(TAG, "nativeDestroy threw: ${t.message}")
        }
    }

    private external fun nativeInit(width: Int, height: Int, presetPath: String?): Boolean
    private external fun nativeResize(width: Int, height: Int)
    private external fun nativeRender()
    private external fun nativeAddPcmF32(samples: FloatArray, channels: Int)
    private external fun nativeSetTextureSearchPaths(paths: Array<String>, force: Boolean)
    private external fun nativeLoadPreset(path: String, smooth: Boolean): Boolean
    private external fun nativeLoadPresetData(data: String): Boolean
    private external fun nativeLoadPresetDataSmooth(data: String, smooth: Boolean): Boolean
    private external fun nativeSetBeatSensitivity(value: Float)
    private external fun nativeSetMeshSize(width: Int, height: Int)
    private external fun nativeSetSoftCutDuration(seconds: Double)
    private external fun nativeGetLastPresetError(): String?
    private external fun nativeDestroy()
}
