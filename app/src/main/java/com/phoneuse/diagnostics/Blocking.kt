package com.phoneuse.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Blocking native calls (loading a model, recognising, synthesising) with a time limit, for the check (GOLOS K23). */
internal object Blocking {
    /**
     * Runs [block] on its own thread and waits at most [timeoutMs]: its result, or null when it took longer. A native
     * call cannot be stopped, so a result that comes after the limit goes to [late] (a loaded model is closed there,
     * so nothing keeps its memory). Throws what [block] threw.
     */
    suspend fun <T : Any> within(timeoutMs: Long, late: (T) -> Unit = {}, block: () -> T): T? {
        val result = CompletableDeferred<T>()
        Thread({
            try {
                val value = block()
                if (!result.complete(value)) runCatching { late(value) }
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }, "golos-diagnostics").apply { isDaemon = true }.start()
        val value = withTimeoutOrNull(timeoutMs) { result.await() }
        if (value == null) {
            // Too late from now on. It may have completed between the timeout and the cancel: then it goes to [late] here.
            if (!result.completeExceptionally(java.util.concurrent.TimeoutException("too late"))) {
                runCatching { result.await() }.getOrNull()?.let { runCatching { late(it) } }
            }
        }
        return value
    }

    /** [within] for something that must be closed when it comes too late (a loaded engine). */
    suspend fun <T : AutoCloseable> closing(timeoutMs: Long, block: () -> T): T? = within(timeoutMs, { it.close() }, block)
}
