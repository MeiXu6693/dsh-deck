package com.meixu6693.dshdeck.core.cap.phone.channel

/** agent 能感知到的「动作」，永远不含通道信息。 */
enum class PhoneCapability { OBSERVE, SCREENSHOT, INPUT, LAUNCH_APP, SYSTEM_COMMAND }

/** 底层通道。只在 App 内部与设置页诊断里出现，绝不进入工具描述或错误消息。 */
enum class PhoneChannel { Accessibility, Shizuku, WirelessAdb }

/** 某一时刻某条通道的就绪状态与它能做的事。 */
data class ChannelState(
    val channel: PhoneChannel,
    val ready: Boolean,
    val capabilities: Set<PhoneCapability>,
)

/**
 * 通道选路策略（纯函数，便于单测）。
 *
 * 规则见 docs/design/specs/2026-12-08-phone-control-architecture.md §5.2：
 * 1. 只用「已就绪且支持该能力」的通道；
 * 2. 读屏类（OBSERVE/SCREENSHOT）优先无障碍——恢复快、不依赖 shell；
 * 3. 其余动作优先复用上次成功的通道，再按固定顺序兜底；
 * 4. 没有可用通道时返回空列表，由调用方转成 phone_setup_required。
 */
class PhoneChannelPolicy(
    private val fallbackOrder: List<PhoneChannel> = DEFAULT_ORDER,
) {
    fun candidates(
        capability: PhoneCapability,
        states: List<ChannelState>,
        lastSuccess: PhoneChannel? = null,
    ): List<PhoneChannel> {
        val usable = states.filter { it.ready && capability in it.capabilities }.map { it.channel }
        if (usable.isEmpty()) return emptyList()
        val preferred = if (capability == PhoneCapability.OBSERVE || capability == PhoneCapability.SCREENSHOT) {
            listOf(PhoneChannel.Accessibility) + listOfNotNull(lastSuccess) + fallbackOrder
        } else {
            listOfNotNull(lastSuccess) + PhoneChannel.Accessibility + fallbackOrder
        }
        return preferred.distinct().filter { it in usable }
    }

    fun select(
        capability: PhoneCapability,
        states: List<ChannelState>,
        lastSuccess: PhoneChannel? = null,
    ): PhoneChannel? = candidates(capability, states, lastSuccess).firstOrNull()

    companion object {
        val DEFAULT_ORDER = listOf(PhoneChannel.Accessibility, PhoneChannel.Shizuku, PhoneChannel.WirelessAdb)
    }
}