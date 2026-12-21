package com.meixu6693.dshdeck.harness

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Recovery after an uncertain phone action. DSH owns application permissions. */
internal object PhoneRecoveryPrompt {
    class Request(val session: String, val app: String) {
        internal val result = CompletableDeferred<Boolean>()
    }

    private val pending = MutableStateFlow<Request?>(null)
    val current = pending.asStateFlow()

    suspend fun ask(session: String, app: String): Boolean {
        val request = Request(session, app)
        if (session.isBlank() || !pending.compareAndSet(null, request)) return false
        return try {
            withTimeoutOrNull(15 * 60_000L) { request.result.await() } == true
        } finally {
            pending.compareAndSet(request, null)
        }
    }

    fun answer(request: Request, visibleSession: String?, confirmed: Boolean): Boolean =
        request.session == visibleSession && pending.value === request && request.result.complete(confirmed)
}
