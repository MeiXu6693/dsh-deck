package com.meixu6693.dshdeck.core.cap.phone.channel

/**
 * 每条通道能做什么（设计 §5.1 的能力矩阵）。
 * 无障碍不做启动应用与系统命令；shell 两条通道能力相同。
 */
object PhoneChannelCatalog {
    private val ACCESSIBILITY = setOf(
        PhoneCapability.OBSERVE, PhoneCapability.SCREENSHOT, PhoneCapability.INPUT,
    )
    private val SHELL = setOf(
        PhoneCapability.OBSERVE, PhoneCapability.SCREENSHOT, PhoneCapability.INPUT,
        PhoneCapability.LAUNCH_APP, PhoneCapability.SYSTEM_COMMAND,
    )

    fun capabilities(channel: PhoneChannel): Set<PhoneCapability> = when (channel) {
        PhoneChannel.Accessibility -> ACCESSIBILITY
        PhoneChannel.Shizuku, PhoneChannel.WirelessAdb -> SHELL
    }

    /** 用三路实时就绪状态拼出选路所需的输入。 */
    fun states(
        accessibilityReady: Boolean,
        shizukuReady: Boolean,
        wirelessAdbReady: Boolean,
    ): List<ChannelState> = listOf(
        ChannelState(PhoneChannel.Accessibility, accessibilityReady, capabilities(PhoneChannel.Accessibility)),
        ChannelState(PhoneChannel.Shizuku, shizukuReady, capabilities(PhoneChannel.Shizuku)),
        ChannelState(PhoneChannel.WirelessAdb, wirelessAdbReady, capabilities(PhoneChannel.WirelessAdb)),
    )

    /** 某个动作此刻是否完全无路可走（→ phone_setup_required）。 */
    fun canPerform(
        capability: PhoneCapability,
        accessibilityReady: Boolean,
        shizukuReady: Boolean,
        wirelessAdbReady: Boolean,
    ): Boolean = STATES.containsCapability(capability, accessibilityReady, shizukuReady, wirelessAdbReady)

    private object STATES {
        fun containsCapability(
            capability: PhoneCapability,
            accessibilityReady: Boolean,
            shizukuReady: Boolean,
            wirelessAdbReady: Boolean,
        ): Boolean = states(accessibilityReady, shizukuReady, wirelessAdbReady)
            .any { it.ready && capability in it.capabilities }
    }
}