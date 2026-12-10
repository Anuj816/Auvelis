package com.anuj.obsidian.data.remote.ytdlp

import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.Keep
import androidx.annotation.VisibleForTesting
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Out-of-process isolated V8 bridge backed by Jetpack `androidx.javascriptengine` (`JavaScriptSandbox`)
 * for solving `yt-dlp-ejs` JavaScript signature/`n` challenges strictly OFF the Android main thread.
 *
 * Key design properties:
 * - Zero direct `androidx.javascriptengine.*` references in this class so Android 7.0/7.1 (API 24–25)
 *   never attempts to load or verify API 26+ sandbox classes and gracefully falls back.
 * - Zero Android main-thread JavaScript execution and zero `WebView` UI attachment.
 * - Uses shared-memory evaluation when supported so >1 MB YouTube player scripts (`base.js`)
 *   never trigger Binder `TransactionTooLargeException`.
 * - Enforces explicit timeout and cooperative cancellation by closing the isolated V8 worker.
 * - Surfaces structured runtime errors back to `obsidian_ytdlp.py` so `yt-dlp` reports them cleanly.
 */
@Keep
object AndroidJsBridge {
    private const val TAG = "AndroidJsBridge"

    private val appContextRef = AtomicReference<Context?>(null)
    private val sandboxSupported = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    private val evalLock = Any()

    @Volatile
    private var lastRuntimeError: String? = null

    @Volatile
    private var sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT }

    @Volatile
    private var unitTestDetector: () -> Boolean = {
        val fp = Build.FINGERPRINT.orEmpty()
        fp.equals("robolectric", ignoreCase = true)
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContextRef.compareAndSet(null, appCtx)
        if (!initialized.compareAndSet(false, true)) return

        val sdkInt = sdkIntProvider()
        val underUnitTest = unitTestDetector()
        val supported = !underUnitTest &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            sdkInt >= Build.VERSION_CODES.O &&
            runCatching { Api26JavaScriptSandboxRunner.isSandboxSupported() }.getOrDefault(false)
        sandboxSupported.set(supported)
        if (!supported && !underUnitTest) {
            lastRuntimeError = if (sdkInt < Build.VERSION_CODES.O) {
                "Isolated JS sandbox requires Android 8.0+ (API 26); falling back to client extraction on API $sdkInt"
            } else {
                "Android System WebView / JavaScriptSandbox service unavailable"
            }
        }
    }

    @VisibleForTesting
    internal fun resetForTesting(
        sdkIntOverride: (() -> Int)? = null,
        unitTestOverride: (() -> Boolean)? = null
    ) {
        appContextRef.set(null)
        sandboxSupported.set(false)
        initialized.set(false)
        lastRuntimeError = null
        sdkIntProvider = sdkIntOverride ?: { Build.VERSION.SDK_INT }
        unitTestDetector = unitTestOverride ?: {
            val fp = Build.FINGERPRINT.orEmpty()
            fp.equals("robolectric", ignoreCase = true)
        }
    }

    @Keep
    fun isAvailable(): Boolean =
        sdkIntProvider() >= Build.VERSION_CODES.O &&
            sandboxSupported.get() &&
            appContextRef.get() != null

    @Keep
    fun getLastError(): String = lastRuntimeError.orEmpty()

    @Keep
    fun describeRuntimeStatus(): String {
        val sdkInt = sdkIntProvider()
        return when {
            isAvailable() -> "Isolated V8 JavaScriptSandbox (off-main-thread, EJS ready)"
            unitTestDetector() -> "Client fallback (JVM unit test)"
            sdkInt < Build.VERSION_CODES.O -> "Client fallback (API $sdkInt < 26, sandbox unsupported)"
            else -> "Client fallback (${lastRuntimeError ?: "JavaScriptSandbox unavailable"})"
        }
    }

    /**
     * Evaluates a self-contained `yt-dlp-ejs` script inside an isolated out-of-process V8 sandbox
     * strictly off the Android main thread. Returns the captured `console.log(...)` JSON string,
     * `null` when unavailable (e.g., API 24–25 fallback), or structured error JSON on runtime failure.
     */
    @Keep
    fun evalEjsScript(script: String): String? = evalEjsScript(script, null)

    @Keep
    fun evalEjsScript(script: String, cancelCheck: CancelSignalCallback?): String? {
        if (script.isBlank()) {
            lastRuntimeError = "Empty JS challenge script"
            return null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val msg = "Refused JS challenge evaluation on Android main thread"
            lastRuntimeError = msg
            Log.e(TAG, msg)
            return buildErrorPayload(msg)
        }
        if (cancelCheck?.isCancelled() == true) {
            return buildErrorPayload("JS challenge cancelled")
        }
        val sdkInt = sdkIntProvider()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || sdkInt < Build.VERSION_CODES.O || !isAvailable()) {
            return null
        }
        val ctx = appContextRef.get() ?: return null
        val wrappedJs = buildWrappedEjsScript(script)

        synchronized(evalLock) {
            val outcome = Api26JavaScriptSandboxRunner.evaluateWrappedScript(
                context = ctx,
                wrappedJs = wrappedJs,
                cancelCheck = cancelCheck
            )
            if (outcome.errorMessage != null) {
                if (!outcome.cancelled) {
                    lastRuntimeError = outcome.errorMessage
                }
                return buildErrorPayload(outcome.errorMessage)
            }
            lastRuntimeError = null
            return outcome.rawResult
        }
    }

    internal fun buildErrorPayload(message: String): String {
        return JSONObject().apply {
            put("type", "error")
            put("error", message)
        }.toString()
    }

    internal fun buildWrappedEjsScript(stdin: String): String {
        val safeCatch = JSONObject.quote("JS runtime error: ")
        return """
            (function() {
              var __obsidian_out = "";
              var console = {
                log: function(v) { __obsidian_out = (typeof v === "string") ? v : JSON.stringify(v); },
                info: function() {},
                warn: function() {},
                error: function() {},
                debug: function() {}
              };
              try {
                $stdin
              } catch (__obsidian_err) {
                return JSON.stringify({ type: "error", error: ($safeCatch) + String(__obsidian_err) });
              }
              return __obsidian_out;
            })();
        """.trimIndent()
    }
}
