package com.meixu6693.dshdeck.core.run

import kotlinx.serialization.Serializable

@Serializable
data class ChannelPeer(val channelId: String, val peerId: String, val threadId: String)

sealed interface Delivery {
    val id: String
    val threadId: String

    data class Ask(
        override val id: String, override val threadId: String, val askId: String,
        val kind: Kind, val text: String,
    ) : Delivery {
        enum class Kind { Input, Confirm, Takeover }
    }

    data class Result(
        override val id: String, override val threadId: String, val text: String,
        val restored: Boolean = false, val title: String = "Deck 任务结果",
    ) : Delivery
    /** A file explicitly exported by this task; hosts resolve the opaque URI, never a model-supplied path. */
    data class Image(
        override val id: String, override val threadId: String,
        val uri: String, val name: String, val size: Long, val sha256: String? = null,
    ) : Delivery
    data class Progress(override val id: String, override val threadId: String, val text: String) : Delivery
    data class Notice(override val id: String, override val threadId: String, val text: String) : Delivery
}

/** 机主发来的普通消息只能新建任务，无法批准或取消运行中的操作。 */
data class ChannelInput(val peer: ChannelPeer, val messageId: String, val text: String)

interface InboundChannel : Channel {
    fun start(sink: ChannelInputSink): AutoCloseable
}

fun interface ChannelInputSink { suspend fun receive(input: ChannelInput) }

enum class SendOutcome { Delivered, Failed, Uncertain }

/** 渠道负责收发，不决定谁是主人、谁能批准。 */
interface Channel {
    val id: String
    val supportsImages: Boolean get() = false
    fun isAlive(peer: ChannelPeer): Boolean = true
    /** 入站消息已持久化为任务后确认；没有待处理账本的渠道无需实现。 */
    fun acknowledge(messageId: String) = Unit
    suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome
}

/** 配对不等于主人；只有已绑定的 peer 才能给 Run 发消息。 */
interface OwnerIdentity {
    fun isOwner(peer: ChannelPeer): Boolean
}

class MemoryOwnerIdentity : OwnerIdentity {
    private val owners = mutableSetOf<Pair<String, String>>()
    @Synchronized fun bind(peer: ChannelPeer) { owners += peer.channelId to peer.peerId }
    @Synchronized fun unbind(peer: ChannelPeer) { owners -= peer.channelId to peer.peerId }
    @Synchronized override fun isOwner(peer: ChannelPeer): Boolean = peer.channelId to peer.peerId in owners
}
