package com.anuj.obsidian.ui.haptics

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Semantic playback haptic feedback actions routed through [ObsidianHapticService].
 */
enum class ObsidianHapticEvent {
    PLAY_PAUSE,
    SEEK_START,
    SEEK_DETENT,
    SEEK_COMMIT,
    TRACK_TRANSITION_MANUAL,
    TRACK_TRANSITION_AUTO
}

/**
 * Centralized haptic feedback service for playback controls, seek scrubbing, and track changes.
 *
 * Uses Android's built-in [HapticFeedbackConstants] on an attached host [View] so it respects
 * the user's system "Touch feedback" settings and requires no extra permissions.
 */
object ObsidianHapticService {

    internal const val PLAY_PAUSE_COOLDOWN_MS = 45L
    internal const val SEEK_START_COOLDOWN_MS = 40L
    internal const val SEEK_DETENT_COOLDOWN_MS = 38L
    internal const val SEEK_COMMIT_COOLDOWN_MS = 45L
    internal const val TRACK_TRANSITION_COOLDOWN_MS = 140L
    internal const val SEEK_DETENT_MIN_FRACTION_DELTA = 0.035f

    private val enabled = AtomicBoolean(true)

    @Volatile
    private var hostViewRef: WeakReference<View>? = null

    private val lastPlayPauseMs = AtomicLong(Long.MIN_VALUE / 2)
    private val lastSeekStartMs = AtomicLong(Long.MIN_VALUE / 2)
    private val lastSeekDetentMs = AtomicLong(Long.MIN_VALUE / 2)
    private val lastSeekCommitMs = AtomicLong(Long.MIN_VALUE / 2)
    private val lastTrackTransitionMs = AtomicLong(Long.MIN_VALUE / 2)

    private val scrubLock = Any()
    private var lastScrubFraction: Float = Float.NaN

    @Volatile
    private var dispatchObserver: ((ObsidianHapticEvent, Int, Boolean) -> Unit)? = null

    @Volatile
    internal var clockProvider: () -> Long = { SystemClock.elapsedRealtime() }

    /**
     * Enables or disables centralized playback haptics cleanly.
     */
    fun setEnabled(isEnabled: Boolean) {
        enabled.set(isEnabled)
    }

    fun isEnabled(): Boolean = enabled.get()

    /**
     * Attaches the active Compose host [View] via [WeakReference] so background or ViewModel-driven
     * events (like track auto-advance or media notification actions) can emit subtle haptics safely.
     */
    fun attachHostView(view: View?) {
        hostViewRef = if (view != null) WeakReference(view) else null
    }

    internal fun detachHostViewIfSame(view: View) {
        val current = hostViewRef?.get()
        if (current === view || current == null) {
            hostViewRef = null
        }
    }

    /**
     * Triggers a subtle toggle haptic on play/pause.
     */
    fun onPlayPause(
        isPlayingAfterToggle: Boolean? = null,
        view: View? = null,
        nowMs: Long = clockProvider()
    ): Boolean {
        if (!tryAcquireCooldown(lastPlayPauseMs, nowMs, PLAY_PAUSE_COOLDOWN_MS)) return false
        val constant = resolvePlayPauseConstant(isPlayingAfterToggle)
        return dispatch(ObsidianHapticEvent.PLAY_PAUSE, constant, view)
    }

    /**
     * Triggers a crisp grab tick when the user begins scrubbing a seekbar or waveform.
     */
    fun onSeekStart(
        initialFraction: Float? = null,
        view: View? = null,
        nowMs: Long = clockProvider()
    ): Boolean {
        synchronized(scrubLock) {
            lastScrubFraction = if (initialFraction != null && initialFraction.isFinite()) {
                initialFraction.coerceIn(0f, 1f)
            } else {
                Float.NaN
            }
        }
        if (!tryAcquireCooldown(lastSeekStartMs, nowMs, SEEK_START_COOLDOWN_MS)) return false
        return dispatch(ObsidianHapticEvent.SEEK_START, resolveSeekStartConstant(), view)
    }

    /**
     * Emits rate-limited, notch-quantized scrub ticks while dragging across a timeline so
     * high-refresh-rate displays feel tactile without saturating the vibration motor.
     */
    fun onSeekScrubProgress(
        fraction: Float,
        view: View? = null,
        nowMs: Long = clockProvider()
    ): Boolean {
        if (!fraction.isFinite()) return false
        val clamped = fraction.coerceIn(0f, 1f)
        val shouldEmitDetent = synchronized(scrubLock) {
            val prev = lastScrubFraction
            if (prev.isNaN()) {
                lastScrubFraction = clamped
                false
            } else if (abs(clamped - prev) >= SEEK_DETENT_MIN_FRACTION_DELTA) {
                lastScrubFraction = clamped
                true
            } else {
                false
            }
        }
        if (!shouldEmitDetent) return false
        if (!tryAcquireCooldown(lastSeekDetentMs, nowMs, SEEK_DETENT_COOLDOWN_MS)) return false
        return dispatch(ObsidianHapticEvent.SEEK_DETENT, resolveSeekDetentConstant(), view)
    }

    /**
     * Triggers a subtle confirmation pulse when a seek gesture commits (tap seek, scrub release,
     * TalkBack progress jump, or quick +/-10s skip).
     */
    fun onSeekCommit(
        view: View? = null,
        nowMs: Long = clockProvider()
    ): Boolean {
        synchronized(scrubLock) {
            lastScrubFraction = Float.NaN
        }
        if (!tryAcquireCooldown(lastSeekCommitMs, nowMs, SEEK_COMMIT_COOLDOWN_MS)) return false
        return dispatch(ObsidianHapticEvent.SEEK_COMMIT, resolveSeekCommitConstant(), view)
    }

    /**
     * Resets any active scrub detent state cleanly if a drag is cancelled.
     */
    fun onSeekCancel() {
        synchronized(scrubLock) {
            lastScrubFraction = Float.NaN
        }
    }

    /**
     * Triggers a subtle track-transition tick when switching tracks via buttons, artwork swipes,
     * queue advances, or remote controls. Guarded by a debounce window so combined UI + state-flow
     * observers never double-fire on a single track skip.
     */
    fun onTrackTransition(
        isManual: Boolean = true,
        view: View? = null,
        nowMs: Long = clockProvider()
    ): Boolean {
        if (!tryAcquireCooldown(lastTrackTransitionMs, nowMs, TRACK_TRANSITION_COOLDOWN_MS)) return false
        val event = if (isManual) {
            ObsidianHapticEvent.TRACK_TRANSITION_MANUAL
        } else {
            ObsidianHapticEvent.TRACK_TRANSITION_AUTO
        }
        return dispatch(event, resolveTrackTransitionConstant(isManual), view)
    }

    internal fun resolvePlayPauseConstant(
        isPlayingAfterToggle: Boolean?,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Int {
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return when (isPlayingAfterToggle) {
                true -> HapticFeedbackConstants.TOGGLE_ON
                false -> HapticFeedbackConstants.TOGGLE_OFF
                null -> HapticFeedbackConstants.CONTEXT_CLICK
            }
        }
        return HapticFeedbackConstants.CONTEXT_CLICK
    }

    internal fun resolveSeekStartConstant(
        @Suppress("UNUSED_PARAMETER") sdkInt: Int = Build.VERSION.SDK_INT
    ): Int = HapticFeedbackConstants.CLOCK_TICK

    internal fun resolveSeekDetentConstant(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        return if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
    }

    internal fun resolveSeekCommitConstant(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        return if (sdkInt >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
    }

    internal fun resolveTrackTransitionConstant(
        isManual: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Int {
        if (!isManual) return HapticFeedbackConstants.CLOCK_TICK
        return if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
    }

    private fun tryAcquireCooldown(
        stamp: AtomicLong,
        nowMs: Long,
        cooldownMs: Long
    ): Boolean {
        while (true) {
            val prev = stamp.get()
            if (prev > Long.MIN_VALUE / 4 && (nowMs - prev) in 0 until cooldownMs) {
                return false
            }
            if (stamp.compareAndSet(prev, nowMs)) {
                return true
            }
        }
    }

    private fun dispatch(
        event: ObsidianHapticEvent,
        constant: Int,
        explicitView: View?
    ): Boolean {
        if (!enabled.get()) return false
        val targetView = explicitView ?: hostViewRef?.get()
        if (targetView == null) {
            dispatchObserver?.invoke(event, constant, false)
            return false
        }
        val performed = try {
            targetView.performHapticFeedback(constant)
        } catch (_: Throwable) {
            false
        }
        dispatchObserver?.invoke(event, constant, performed)
        return performed
    }

    @VisibleForTesting
    internal fun setDispatchObserverForTest(observer: ((ObsidianHapticEvent, Int, Boolean) -> Unit)?) {
        dispatchObserver = observer
    }

    @VisibleForTesting
    internal fun resetForTest() {
        enabled.set(true)
        hostViewRef = null
        lastPlayPauseMs.set(Long.MIN_VALUE / 2)
        lastSeekStartMs.set(Long.MIN_VALUE / 2)
        lastSeekDetentMs.set(Long.MIN_VALUE / 2)
        lastSeekCommitMs.set(Long.MIN_VALUE / 2)
        lastTrackTransitionMs.set(Long.MIN_VALUE / 2)
        synchronized(scrubLock) {
            lastScrubFraction = Float.NaN
        }
        dispatchObserver = null
        clockProvider = { SystemClock.elapsedRealtime() }
    }
}

/**
 * Registers the root Compose host [View] with [ObsidianHapticService] for its active lifecycle.
 */
@Composable
fun BindObsidianHapticHostView() {
    val view = LocalView.current
    SideEffect {
        ObsidianHapticService.attachHostView(view)
    }
    DisposableEffect(view) {
        onDispose {
            ObsidianHapticService.detachHostViewIfSame(view)
        }
    }
}
