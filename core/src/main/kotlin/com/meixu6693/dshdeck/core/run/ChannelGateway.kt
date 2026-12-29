package com.meixu6693.dshdeck.core.run

/** 核对消息来源。收到消息后由任务登记方负责确认，防止登记前丢消息。 */
class ChannelGateway(
    private val owners: OwnerIdentity,
    private val newTask: suspend (ChannelPeer, String, String) -> Unit,
) {
    fun start(channel: InboundChannel): AutoCloseable = channel.start(ChannelInputSink { input ->
        if (input.peer.channelId == channel.id && owners.isOwner(input.peer)) {
            newTask(input.peer, input.messageId, input.text)
        }
    })
}
