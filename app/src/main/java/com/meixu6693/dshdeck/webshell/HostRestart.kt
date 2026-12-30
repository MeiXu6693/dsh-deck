package com.meixu6693.dshdeck.webshell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Access from the keeper lock. Cleanup belongs to the IO scope, never to a cancellable retry. */
internal class HostRestart(private val scope: CoroutineScope) {
    var owner: Job? = null
        private set
    private var cleanup: Deferred<Unit>? = null
    val stopping get() = cleanup?.isCompleted == false

    fun stop(close: suspend () -> Unit): Deferred<Unit> {
        val previous = cleanup
        val running = owner
        owner = null
        return scope.async {
            running?.cancel()
            previous?.await()
            running?.join()
            close()
        }.also { cleanup = it }
    }

    fun start(onTimeout: (Job) -> Unit, run: suspend () -> Unit) {
        val previous = cleanup
        owner = scope.launch {
            if (previous != null && withTimeoutOrNull(10_000L) { previous.await() } == null) {
                onTimeout(requireNotNull(coroutineContext[Job]))
                return@launch
            }
            run()
        }
    }
}
