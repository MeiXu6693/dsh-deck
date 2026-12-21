package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class WebSessionRegistryTest {
    private val place = WebSessionRegistry.Place(WorkspaceKey.Conversation("chat"), "/workspace")
    private val turn = object : ExternalTurn {
        override val prompt = ""
        override val tools = emptyList<ToolSpec>()
        override fun preview(text: String) = Unit
        override suspend fun approve(request: ConfirmationRequest) = false
        override suspend fun call(name: String, arguments: JsonObject) = error("no phone action expected")
    }

    @Test fun concurrentFirstCallSharesOneTurnAndHostCloseReleasesItOnce() = runBlocking {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val registry = WebSessionRegistry(place) { _, session, workspace ->
            opens.incrementAndGet()
            assertEquals("chat", session)
            assertEquals(place, workspace)
            gate.await()
            WebSessionRegistry.Produced(turn) { closes.incrementAndGet() }
        }
        val wire = registry.hostId + ".chat"
        try {
            assertNull(registry.obtain("other.chat"))
            assertNull(registry.obtain("$wire.extra"))
            val first = async(start = UNDISPATCHED) { registry.obtain(wire) }
            val second = async(start = UNDISPATCHED) { registry.obtain(wire) }
            assertNull(registry.resolve(wire))
            gate.complete(Unit)
            val binding = withTimeout(5_000) { first.await() }!!
            assertSame(binding.turn, second.await()?.turn)
            assertSame(turn, registry.resolve(wire)?.turn)
            assertEquals(1, opens.get())
            registry.close()
            assertFalse(binding.scope.isActive)
            assertNull(registry.resolve(wire))
            assertNull(registry.obtain(wire))
        } finally {
            registry.close()
        }
        assertEquals(1, closes.get())
    }

    @Test fun failedCreationIsRetryableAndLateResultIsReleased() = runBlocking {
        val opens = AtomicInteger()
        val producing = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val registry = WebSessionRegistry(place) { _, _, _ ->
            if (opens.incrementAndGet() == 1) return@WebSessionRegistry null
            withContext(NonCancellable) {
                producing.complete(Unit)
                gate.await()
                WebSessionRegistry.Produced(turn) { released.complete(Unit) }
            }
        }
        val wire = registry.hostId + ".chat"
        try {
            assertNull(registry.obtain(wire))
            val next = async { registry.obtain(wire) }
            withTimeout(5_000) { producing.await() }
            registry.close()
            next.join()
            assertTrue(next.isCancelled)
        } finally {
            registry.close()
            gate.complete(Unit)
        }
        withTimeout(5_000) { released.await() }
        assertNull(registry.resolve(wire))
        assertEquals(2, opens.get())
    }
}
