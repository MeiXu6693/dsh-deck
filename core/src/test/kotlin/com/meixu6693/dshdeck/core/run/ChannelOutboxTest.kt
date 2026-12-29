package com.meixu6693.dshdeck.core.run

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelOutboxTest {
    private val peer = ChannelPeer("fake", "owner-peer", "thread")

    private class FakeChannel : InboundChannel {
        override val id = "fake"
        val sent = mutableListOf<Delivery>()
        val acknowledged = mutableListOf<String>()
        var outcome = SendOutcome.Delivered
        var alive = true
        private var sink: ChannelInputSink? = null
        override fun isAlive(peer: ChannelPeer) = alive
        override fun start(sink: ChannelInputSink): AutoCloseable { this.sink = sink; return AutoCloseable { this.sink = null } }
        override fun acknowledge(messageId: String) { acknowledged += messageId }
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome { sent += delivery; return outcome }
        suspend fun receive(input: ChannelInput) { sink?.receive(input) }
    }

    @Test fun ownerTextCanOnlyStartANewTaskEvenDuringConfirmation() = runBlocking {
        val channel = FakeChannel()
        val outbox = Outbox()
        val owners = MemoryOwnerIdentity().also { it.bind(peer) }
        val received = mutableListOf<ChannelInput>()
        val gateway = ChannelGateway(owners) { sender, id, text -> received += ChannelInput(sender, id, text) }
        val confirm = Delivery.Ask("d2", "thread", "a2", Delivery.Ask.Kind.Confirm, "order?")
        val result = Delivery.Result("d3", "thread", "done")
        val message = ChannelInput(peer, "m1", "yes")
        gateway.start(channel).use {
            assertEquals(DeliveryState.Delivered, outbox.deliver(channel, peer, confirm).state)
            channel.receive(message)
            assertEquals(DeliveryState.Delivered, outbox.deliver(channel, peer, result).state)
        }
        assertEquals(listOf(message), received)
        assertEquals(listOf(confirm, result), channel.sent)
        assertEquals(emptyList<String>(), channel.acknowledged)
    }

    @Test fun rejectUnboundOwnersAndMessagesFromAnotherChannel() = runBlocking {
        val channel = FakeChannel()
        val other = peer.copy(channelId = "other")
        val owners = MemoryOwnerIdentity().also { it.bind(peer); it.bind(other) }
        val gateway = ChannelGateway(owners) { _, _, _ -> error("Untrusted message") }
        gateway.start(channel).use {
            channel.receive(ChannelInput(peer.copy(peerId = "stranger"), "m1", "hello"))
            channel.receive(ChannelInput(other, "m2", "hello"))
            owners.unbind(peer)
            channel.receive(ChannelInput(peer, "m3", "hello"))
        }
        assertEquals(emptyList<String>(), channel.acknowledged)
    }

    @Test fun uncertainSendIsNeverBlindlyRetried() = runBlocking {
        val channel = FakeChannel().apply { outcome = SendOutcome.Uncertain }
        val outbox = Outbox()
        val result = Delivery.Result("one", "thread", "done")
        assertEquals(DeliveryState.Uncertain, outbox.deliver(channel, peer, result).state)
        assertEquals(DeliveryState.Uncertain, outbox.deliver(channel, peer, result).state)
        assertEquals(1, channel.sent.size)
    }

    @Test fun deadSessionIsNotSentTo() = runBlocking {
        val channel = FakeChannel().apply { alive = false }
        val record = Outbox().deliver(channel, peer, Delivery.Notice("n1", "thread", "hello"))
        assertEquals(DeliveryState.Failed, record.state)
        assertEquals(emptyList<Delivery>(), channel.sent)
    }
}
