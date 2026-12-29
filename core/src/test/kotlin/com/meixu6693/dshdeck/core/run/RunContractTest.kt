package com.meixu6693.dshdeck.core.run

import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunContractTest {
    @Test fun eventBusFansOutDespiteOneBrokenSubscriber() {
        val bus = RunEventBus()
        val received = mutableListOf<RunEvent>()
        val broken = bus.subscribe(object : RunSink { override fun event(e: RunEvent) { error("broken") } })
        val healthy = bus.subscribe(object : RunSink { override fun event(e: RunEvent) { received += e } })
        val e = RunEvent.State(1, "running", "")
        bus.event(e)
        assertEquals(listOf(e), received)
        healthy.close()
        broken.close()
        bus.event(e)
        assertEquals(1, received.size)
    }

    @Test fun stopBypassesQueuedSteersAndLateSteerBecomesNextTask() = runTest {
        val inbox = RunInbox()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("a", "一")))
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("b", "二")))
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Cancel))
        assertTrue(inbox.wasCancelled)
        assertEquals(listOf("一", "二"), inbox.takeSteers().map { it.text })
        inbox.close()
        assertEquals(InputReceipt.NextTask, inbox.send(RunInput.Steer("c", "三")))
        assertFalse(inbox.nextTaskMessages().any { it.text == "三" })
    }
}
