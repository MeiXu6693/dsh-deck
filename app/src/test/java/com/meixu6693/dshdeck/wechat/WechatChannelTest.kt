package com.meixu6693.dshdeck.wechat

import com.meixu6693.dshdeck.core.run.ChannelGateway
import com.meixu6693.dshdeck.core.run.ChannelInput
import com.meixu6693.dshdeck.core.run.ChannelInputSink
import com.meixu6693.dshdeck.core.run.Delivery
import com.meixu6693.dshdeck.core.run.MemoryOwnerIdentity
import com.meixu6693.dshdeck.core.run.SendOutcome
import com.meixu6693.dshdeck.core.cap.wechat.WechatAccount
import com.meixu6693.dshdeck.core.cap.wechat.WechatApi
import com.meixu6693.dshdeck.settings.KeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class WechatChannelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    private fun response(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test fun pollingJournalsOnlyOwnerTextAndAcknowledgesAfterTaskRegistration() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val received = mutableListOf<ChannelInput>()
            channel.start(ChannelInputSink { received += it })
            server.enqueue(response("""{"get_updates_buf":"next","msgs":[
                {"message_id":1,"from_user_id":"owner","message_type":1,"context_token":"ctx","item_list":[{"type":1,"text_item":{"text":"任务"}}]},
                {"message_id":2,"from_user_id":"stranger","message_type":1,"item_list":[{"type":1,"text_item":{"text":"不收"}}]}
            ]}"""))

            channel.pollOnce()

            val input = received.single()
            assertEquals("1", input.messageId)
            assertEquals("任务", input.text)
            assertEquals("wechat", input.peer.channelId)
            assertEquals("next", store.cursor())
            assertEquals("ctx", store.contextToken("owner"))
            assertEquals(1, store.pending().size)
            channel.acknowledge("1")
            assertEquals(emptyList<PendingWechatMessage>(), store.pending())
        }
    }

    @Test fun pendingTextKeepsIdAcrossReopenAndRedeliversUntilAcknowledged() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val dir = tmp.newFolder()
            val first = WechatStore(dir, cipher)
            first.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            first.setEnabled(true)
            val peer = first.peer("owner")
            assertTrue(first.journal("reply-1", peer, "答案"))
            val store = WechatStore(dir, cipher)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val received = mutableListOf<ChannelInput>()
            channel.start(ChannelInputSink { received += it })
            server.enqueue(response("""{"get_updates_buf":"next","msgs":[]}"""))
            server.enqueue(response("""{"get_updates_buf":"next","msgs":[]}"""))

            channel.pollOnce()
            channel.pollOnce()

            assertEquals(listOf("reply-1", "reply-1"), received.map { it.messageId })
            assertEquals(listOf("答案", "答案"), received.map { it.text })
            channel.acknowledge("reply-1")
            server.enqueue(response("""{"get_updates_buf":"next","msgs":[]}"""))
            channel.pollOnce()
            assertEquals(2, received.size)
        }
    }

    @Test fun gatewayStartsNewTaskAndLeavesReceiptToRegistration() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val peer = store.peer("owner")
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val events = mutableListOf<String>()
            val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }) { sender, id, text ->
                assertEquals(peer, sender)
                assertEquals("reply-1", id)
                events += text
            }
            gateway.start(channel)
            server.enqueue(response("""{"get_updates_buf":"next","msgs":[
                {"message_id":"reply-1","from_user_id":"owner","message_type":1,"item_list":[{"type":1,"text_item":{"text":"答案"}}]}
            ]}"""))

            channel.pollOnce()

            assertEquals(listOf("答案"), events)
            assertEquals("reply-1", store.pending().single().messageId)
            channel.acknowledge("reply-1")
            assertEquals(emptyList<PendingWechatMessage>(), store.pending())
            assertFalse(store.journal("reply-1", peer, "答案"))
        }
    }

    @Test fun acknowledgedMessageIsNotJournaledAgainWhenServerRepeatsItAfterReopen() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val dir = tmp.newFolder()
            val first = WechatStore(dir, cipher)
            first.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            first.setEnabled(true)
            val channel = WechatChannel(first, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val received = mutableListOf<ChannelInput>()
            val sink = ChannelInputSink { received += it }
            channel.start(sink)
            val update = """{"get_updates_buf":"next","msgs":[{"message_id":1,"from_user_id":"owner","message_type":1,"item_list":[{"type":1,"text_item":{"text":"任务"}}]}]}"""
            server.enqueue(response(update))
            channel.pollOnce()
            channel.acknowledge("1")

            val recoveredStore = WechatStore(dir, cipher)
            val recovered = WechatChannel(recoveredStore, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            recovered.start(sink)
            server.enqueue(response(update))
            recovered.pollOnce()

            assertEquals(1, received.size)
            assertEquals("next", recoveredStore.cursor())
        }
    }

    @Test fun emptyPollDoesNotStopLaterMessageDelivery() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val received = mutableListOf<ChannelInput>()
            channel.start(ChannelInputSink { received += it })
            server.enqueue(response("""{"get_updates_buf":"empty","msgs":[]}"""))
            server.enqueue(response("""{"get_updates_buf":"message","msgs":[{"message_id":2,"from_user_id":"owner","message_type":1,"item_list":[{"type":1,"text_item":{"text":"下一条"}}]}]}"""))

            channel.pollOnce()
            channel.pollOnce()

            assertEquals(listOf("2"), received.map { it.messageId })
            assertEquals("message", store.cursor())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun stoppingAndRestartingPollingDoesNotBlockResultDelivery() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val peer = store.peer("owner")
            val sink = ChannelInputSink { }
            val registration = channel.start(sink)
            registration.close()
            server.enqueue(response("""{"ret":0}"""))

            assertEquals(SendOutcome.Delivered, channel.send(peer, Delivery.Result("result:paused", peer.threadId, "暂停时完成")))

            channel.start(sink)
            server.enqueue(response("""{"ret":0}"""))
            assertEquals(SendOutcome.Delivered, channel.send(peer, Delivery.Result("result:resumed", peer.threadId, "恢复后完成")))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun cancellingLongPollCancelsTheHttpCall() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            channel.start(ChannelInputSink { })
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val job = launch(Dispatchers.Default) { channel.pollOnce() }
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))

            withTimeout(1_000) { job.cancelAndJoin() }

            assertTrue(job.isCancelled)
            assertEquals("", store.cursor())
        }
    }

    @Test fun responseFromPreviousAccountCannotAdvanceNewAccountState() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("old-token", server.url("/").toString(), "bot", "old-owner"))
            store.setEnabled(true)
            store.saveCursor("old-cursor")
            val oldPeer = store.peer("old-owner")
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val received = mutableListOf<ChannelInput>()
            channel.start(ChannelInputSink { received += it })
            server.enqueue(response("""{"get_updates_buf":"stale","msgs":[{"message_id":1,"from_user_id":"old-owner","message_type":1,"item_list":[{"type":1,"text_item":{"text":"旧账号"}}]}]}""").setHeadersDelay(300, TimeUnit.MILLISECONDS))
            val oldPoll = launch(Dispatchers.Default) { channel.pollOnce() }
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            store.saveAccount(WechatAccount("new-token", server.url("/").toString(), "bot", "new-owner"))
            store.setEnabled(true)
            oldPoll.join()

            assertEquals("", store.cursor())
            assertEquals(emptyList<ChannelInput>(), received)
            assertFalse(channel.isAlive(oldPeer))
            server.enqueue(response("""{"get_updates_buf":"new","msgs":[{"message_id":2,"from_user_id":"new-owner","message_type":1,"item_list":[{"type":1,"text_item":{"text":"新账号"}}]}]}"""))
            channel.pollOnce()
            assertEquals(listOf("2"), received.map { it.messageId })
            assertEquals("new", store.cursor())
        }
    }

    @Test fun acceptanceNoticeIsSentAsARealMessage() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val peer = store.peer("owner")
            server.enqueue(response("""{"ret":0}"""))

            assertEquals(SendOutcome.Delivered,
                channel.send(peer, Delivery.Notice("accepted:1", peer.threadId, "收到，任务已登记。")))
            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("accepted:1"))
            assertTrue(body.contains("收到，任务已登记。"))
        }
    }

    @Test fun sendDistinguishesRejectionFromUncertainNetworkResult() = runTest {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val store = WechatStore(tmp.newFolder(), cipher)
            store.saveAccount(WechatAccount("token", server.url("/").toString(), "bot", "owner"))
            store.setEnabled(true)
            val channel = WechatChannel(store, WechatApi(OkHttpClient(), "0.1.35"), log = {})
            val peer = store.peer("owner")
            val delivery = Delivery.Result("result:1", peer.threadId, "完成")
            server.enqueue(response("""{"ret":-1,"errmsg":"rejected"}"""))
            assertEquals(SendOutcome.Failed, channel.send(peer, delivery))
            server.enqueue(response("""{"ret":0}""").setResponseCode(500))
            assertEquals(SendOutcome.Uncertain, channel.send(peer, delivery))
        }
    }
}
