package com.anuj.obsidian.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

fun CoroutineScope.safeLaunch(
    tag: String = "Coroutine",
    context: CoroutineContext = EmptyCoroutineContext,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    block: suspend CoroutineScope.() -> Unit
): Job {
    return this.launch(context, start) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException ||
                e is VirtualMachineError ||
                e is LinkageError
            ) {
                throw e
            }
            com.anuj.obsidian.ObsidianCrashLogger.logException(e, "SafeLaunch caught exception in $tag")
        }
    }
}

/**
 * Coroutine-safe alternative to [kotlin.runCatching] for `suspend` / async blocks.
 * Propagates [kotlinx.coroutines.CancellationException] and fatal JVM errors ([VirtualMachineError],
 * [LinkageError]) so structured cancellation is never silently swallowed.
 */
inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException ||
            e is VirtualMachineError ||
            e is LinkageError
        ) {
            throw e
        }
        Result.failure(e)
    }
}
