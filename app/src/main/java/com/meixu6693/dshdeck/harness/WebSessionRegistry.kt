package com.meixu6693.dshdeck.harness

import android.util.Log
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import com.meixu6693.dshdeck.core.harness.LocalPhoneMcp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One registry per Web host. Concurrent first calls share a single Android turn. */
internal class WebSessionRegistry(
    private val place: Place,
    private val producer: SessionProducer,
) : AutoCloseable {
    data class Place(val workspace: WorkspaceKey, val cwd: String) {
        init { require(cwd.startsWith("/")) }
    }

    class Produced(val turn: ExternalTurn, val release: () -> Unit)

    fun interface SessionProducer {
        suspend fun open(hostId: String, sessionId: String, place: Place): Produced?
    }

    private class Session {
        val ready = CompletableDeferred<LocalPhoneMcp.Binding?>()
        var produced: Produced? = null
    }

    val hostId = UUID.randomUUID().toString().replace("-", "")
    private val suffix = Regex("[a-zA-Z0-9_-]{1,128}")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions = mutableMapOf<String, Session>()
    @Volatile private var closed = false

    fun accepts(wire: String) =
        !closed && wire.startsWith("$hostId.") && suffix.matches(wire.substringAfter('.'))

    @Synchronized
    fun resolve(wire: String?): LocalPhoneMcp.Binding? =
        sessions[wire]?.produced?.let { LocalPhoneMcp.Binding(it.turn, scope) }

    suspend fun obtain(wire: String): LocalPhoneMcp.Binding? {
        val session = synchronized(this) {
            if (!accepts(wire)) return null
            sessions[wire] ?: Session().also {
                sessions[wire] = it
                scope.launch { bind(wire, it) }
            }
        }
        return session.ready.await()
    }

    private suspend fun bind(wire: String, session: Session) {
        val produced = try {
            producer.open(hostId, wire.substringAfter('.'), place)
        } catch (cancelled: CancellationException) {
            synchronized(this) { sessions.remove(wire, session) }
            session.ready.cancel(cancelled)
            return
        } catch (failure: Exception) {
            Log.w("DeckPhoneMcp", "turn creation failed: ${failure.javaClass.simpleName}")
            null
        }
        val accepted = synchronized(this) {
            if (closed || produced == null) {
                sessions.remove(wire, session)
                false
            } else {
                session.produced = produced
                true
            }
        }
        if (!accepted) produced?.release?.invoke()
        session.ready.complete(if (accepted) LocalPhoneMcp.Binding(checkNotNull(produced).turn, scope) else null)
    }

    override fun close() {
        val live = synchronized(this) {
            if (closed) return
            closed = true
            sessions.values.toList().also { sessions.clear() }
        }
        scope.cancel()
        for (session in live) {
            session.ready.cancel()
            session.produced?.let { runCatching(it.release) }
        }
    }
}

/** Signed Web phone endpoint owned by a single Harness host. */
internal class WebPhoneBridge private constructor(
    val hostId: String,
    private val registry: WebSessionRegistry,
    private val endpoint: LocalPhoneMcp,
) : AutoCloseable {
    val phoneUrl: String get() = endpoint.url
    val phoneAuthorization: String get() = endpoint.authorization

    override fun close() {
        try {
            registry.close()
        } finally {
            try { endpoint.close() } finally { WebPhoneTurns.releaseHost(hostId) }
        }
    }

    companion object {
        private const val BIND_WAIT_MS = 40_000L
        fun open(
            workspace: WorkspaceKey,
            cwd: String,
            producer: WebSessionRegistry.SessionProducer,
            phoneSettings: PhoneControlSettings,
        ): WebPhoneBridge {
            val registry = WebSessionRegistry(WebSessionRegistry.Place(workspace, cwd), producer)
            val endpoint = LocalPhoneMcp(
                phoneGeneration = phoneSettings::webGeneration,
                availableWebTools = phoneSettings::webTools,
                needsAccessibility = phoneSettings::needsAccessibility,
                terminalStatus = phoneSettings::terminalStatus,
                trackHandoff = WebPhoneTurns::trackHandoff,
                claimPhone = WebPhoneTurns::claimPhone,
                awaitPhone = WebPhoneTurns::awaitPhone,
                updatePhoneTurnGeneration = { wire, token, generation, acquire ->
                    registry.accepts(wire) &&
                        WebPhoneTurns.updatePhoneTurn(wire, token, generation, acquire)
                },
                ownsPhone = { wire, token, generation ->
                    registry.accepts(wire) &&
                        WebPhoneTurns.ownsPhone(wire, token, generation)
                },
                gateTakeover = true,
                unboundTools = harnessPhoneToolSpecs(),
                awaitBinding = { raw -> withTimeoutOrNull(BIND_WAIT_MS) { registry.obtain(raw) } },
                resolve = registry::resolve,
                onError = { failure -> Log.w("DeckPhoneMcp", "request failed: ${failure.javaClass.simpleName}", failure) },
            )
            return WebPhoneBridge(registry.hostId, registry, endpoint)
        }
    }
}
