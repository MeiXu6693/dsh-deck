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

    suspend fun restoreTimeout(current: Int?, original: Int, write: suspend (Int) -> Boolean): Boolean {
        if (current == null || original <= 0) return false
        val target = timeoutToRestore(current, original, Int.MAX_VALUE) ?: return true
        return write(target)
    }

    /** 当前超时仍是我们写的极大值时才恢复原值;用户改过或读不到时不动。 */
    fun timeoutToRestore(current: Int?, original: Int, maxTimeout: Int): Int? =
        if (original > 0 && current != null && current == maxTimeout && original != maxTimeout) original else null
}

/** One decision per physical press, shared by accessibility and foreground dispatch. */
internal class VolumePresses {
    private data class Press(val time: Long, val owned: Boolean, var released: Boolean = false)
    private val presses = mutableMapOf<Pair<Int, Int>, Press>()

    fun handle(device: Int, key: Int, time: Long, down: Boolean, repeat: Boolean,
               canceled: Boolean, eligible: () -> Boolean, toggle: () -> Unit): Boolean {
        val id = device to key
        val press = presses[id]
        if (press == null || press.time != time) {
            if (!down || repeat) return false
            return eligible().also { presses[id] = Press(time, it) }
        }
        if (!down && !press.released) {
            press.released = true
            if (press.owned && !canceled && eligible()) toggle()
        }
        return press.owned
    }
}
