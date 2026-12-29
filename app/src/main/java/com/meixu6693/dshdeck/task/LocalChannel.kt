package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.run.Channel
import com.meixu6693.dshdeck.core.run.ChannelPeer
import com.meixu6693.dshdeck.core.run.Delivery
import com.meixu6693.dshdeck.core.run.SendOutcome

/** 手机上的任务卡片和通知：任务服务仍绘制现有界面，此适配器承接送达账本。 */
class LocalChannel(private val deliverLocal: suspend (ChannelPeer, Delivery) -> SendOutcome) : Channel {
    override val id = ID

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome =
        if (delivery is Delivery.Image) SendOutcome.Failed else deliverLocal(peer, delivery)

    companion object { const val ID = "local" }
}
