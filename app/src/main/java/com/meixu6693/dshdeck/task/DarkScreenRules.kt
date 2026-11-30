package com.meixu6693.dshdeck.task

/** 熄屏的纯判断,便于单测;不碰 Android。 */
internal object DarkScreenRules {
    /**
     * 这次音量键要不要接管:开关开着、有任务在跑、屏幕可操作,并且要么已经暗着、要么授权探测认为可用。
     */
    fun takeOver(
        switchOn: Boolean,
        hasRunningTask: Boolean,
        screenUsable: Boolean,
        available: Boolean,
        dark: Boolean,
    ): Boolean = switchOn && hasRunningTask && screenUsable && (dark || available)

    /** 当前超时仍是我们写的极大值时才恢复原值;用户改过或读不到时不动。 */
    fun timeoutToRestore(current: Int?, original: Int, maxTimeout: Int): Int? =
        if (original > 0 && current != null && current >= maxTimeout) original else null
}
