package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.run.ChannelPeer
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.wechat.WechatChannel

/**
 * 仅限授权的微信会话和启用本地解锁的界面任务。解锁前重新核对授权。
 * 其他来源不获得解锁授权。
 */
internal fun taskUnlockAuthorization(
    origin: RunOrigin,
    peer: ChannelPeer?,
    localUnlockEnabled: () -> Boolean = { false },
    canUnlockWechat: (ChannelPeer?) -> Boolean,
): (() -> Boolean)? = when {
    origin == RunOrigin.Channel && peer?.channelId == WechatChannel.ID && canUnlockWechat(peer) ->
        ({ canUnlockWechat(peer) })
    origin == RunOrigin.Ui && localUnlockEnabled() -> ({ localUnlockEnabled() })
    else -> null
}
