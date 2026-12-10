package com.anuj.obsidian.data.remote.ytdlp

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptException
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Isolated API 26+ wrapper for Jetpack `androidx.javascriptengine`.
 *
 * Kept in a dedicated `@RequiresApi(Build.VERSION_CODES.O)` class so ART on Android 7.0/7.1
 * (API 24–25) never verifies or resolves any `androidx.javascriptengine.*` symbols when
 * [AndroidJsBridge] is loaded or invoked.
 */
@RequiresApi(Build.VERSION_CODES.O)
internal object Api26JavaScriptSandboxRunner {
    private const val TAG = "Api26JsSandboxRunner"
    private const val SANDBOX_CONNECT_TIMEOUT_MS = 6_000L
    private const val EVAL_TIMEOUT_MS = 20_000L
    private const val CANCEL_POLL_INTERVAL_MS = 150L
    private const val ISOLATE_MAX_HEAP_BYTES = 128L * 1024L * 1024L
    private const val MAX_EVAL_RETURN_BYTES = 8 * 1024 * 1024
    private const val BINDER_SAFE_SCRIPT_BYTES = 700_000

    data class EvalOutcome(
        val rawResult: String?,
        val errorMessage: String? = null,
        val cancelled: Boolean = false
    )

    fun isSandboxSupported(): Boolean {
        return runCatching { JavaScriptSandbox.isSupported() }.getOrDefault(false)
    }

    fun evaluateWrappedScript(
        context: Context,
        wrappedJs: String,
        cancelCheck: CancelSignalCallback?
    ): EvalOutcome {
        val wrappedBytes = wrappedJs.toByteArray(StandardCharsets.UTF_8)
        var sandbox: JavaScriptSandbox? = null
        var isolate: JavaScriptIsolate? = null
        try {
            if (cancelCheck?.isCancelled() == true) {
                return EvalOutcome(rawResult = null, errorMessage = "JS challenge cancelled", cancelled = true)
            }

            sandbox = JavaScriptSandbox.createConnectedInstanceAsync(context)
                .get(SANDBOX_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)

            val supportsLargeScripts = sandbox.isFeatureSupported(
                JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT
            )
            if (!supportsLargeScripts && wrappedBytes.size > BINDER_SAFE_SCRIPT_BYTES) {
                val msg = "Android JavaScriptSandbox lacks shared-memory large script support (${wrappedBytes.size} bytes)"
                Log.w(TAG, msg)
                return EvalOutcome(rawResult = null, errorMessage = msg)
            }

            val params = IsolateStartupParameters()
            if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) {
                params.maxHeapSizeBytes = ISOLATE_MAX_HEAP_BYTES
            }
            if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) {
                params.maxEvaluationReturnSizeBytes = MAX_EVAL_RETURN_BYTES
            }

            isolate = sandbox.createIsolate(params)
            val future = isolate.evaluateJavaScriptAsync(wrappedJs)

            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EVAL_TIMEOUT_MS)
            while (true) {
                if (cancelCheck?.isCancelled() == true) {
                    future.cancel(true)
                    runCatching { isolate.close() }
                    return EvalOutcome(rawResult = null, errorMessage = "JS challenge cancelled", cancelled = true)
                }
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                if (remainingMs <= 0L) {
                    future.cancel(true)
                    runCatching { isolate.close() }
                    val msg = "JavaScriptSandbox evaluation timed out after ${EVAL_TIMEOUT_MS}ms"
                    Log.w(TAG, msg)
                    return EvalOutcome(rawResult = null, errorMessage = msg)
                }
                try {
                    val raw = future.get(minOf(remainingMs, CANCEL_POLL_INTERVAL_MS), TimeUnit.MILLISECONDS)
                    return EvalOutcome(rawResult = raw.takeIf { it.isNotBlank() }, errorMessage = null)
                } catch (_: TimeoutException) {
                    // Poll loop continues to observe cancellation promptly
                }
            }
        } catch (e: ExecutionException) {
            val cause = e.cause
            val detail = when (cause) {
                is JavaScriptException -> "JS execution error: ${cause.message}"
                else -> "JavaScriptSandbox execution error: ${cause?.message ?: e.message}"
            }
            Log.w(TAG, detail)
            return EvalOutcome(rawResult = null, errorMessage = detail)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return EvalOutcome(rawResult = null, errorMessage = "JS challenge interrupted", cancelled = true)
        } catch (t: Throwable) {
            val msg = "JavaScriptSandbox unavailable or failed: ${t.message ?: t::class.java.simpleName}"
            Log.w(TAG, msg)
            return EvalOutcome(rawResult = null, errorMessage = msg)
        } finally {
            runCatching { isolate?.close() }
            runCatching { sandbox?.close() }
        }
    }
}
