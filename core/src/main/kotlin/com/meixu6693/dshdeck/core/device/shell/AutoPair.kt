package com.meixu6693.dshdeck.core.device.shell

/**
 * 开机以后由谁把配对走完:配对钥匙在,直接重连;无线调试和无障碍都在,打开引导页就能用配对码自动配上(码由无障碍读);
 * 两样缺一样就只能手动。这里只做判断,动作仍由引导页和 [PairingCoordinator] 那条路做。
 */
object AutoPair {
    enum class Step {
        /** 已经配对过:重连即可。 */
        Reconnect,

        /** 无线调试开着、无障碍也在跑:打开引导页就会自动配上,用户不用输码。 */
        AutoPair,

        /** 缺无线调试或无障碍:只能手动填码或改用电脑启动。 */
        Manual,
    }

    fun step(paired: Boolean, wirelessOn: Boolean, accessibility: Boolean): Step = when {
        paired -> Step.Reconnect
        wirelessOn && accessibility -> Step.AutoPair
        else -> Step.Manual
    }
}
