package com.meixu6693.dshdeck.cap.phone.a11y

/** 全局音量键熄屏的纯判断,便于单测;不碰 Android。 */
internal object VolumeKeyDarkScreenRules {
    /**
     * 这次音量键要不要接管:总开关开着,并且要么已经暗着(允许按键亮屏),
     * 要么屏幕可操作且此刻有可用通道。
     */
    fun takeOver(
        switchOn: Boolean,
        screenUsable: Boolean,
        available: Boolean,
        dark: Boolean,
    ): Boolean = switchOn && (dark || (screenUsable && available))

    suspend fun restoreTimeout(current: Int?, original: Int, write: suspend (Int) -> Boolean): Boolean {
        if (current == null || original <= 0) return false
        val target = timeoutToRestore(current, original, Int.MAX_VALUE) ?: return true
        return write(target)
    }

    /** 当前超时仍是我们写的极大值时才恢复原值;用户改过或读不到时不动。 */
    fun timeoutToRestore(current: Int?, original: Int, maxTimeout: Int): Int? =
        if (original > 0 && current != null && current == maxTimeout && original != maxTimeout) original else null
}

/**
 * One decision per physical press, shared by accessibility and foreground dispatch.
 *
 * A consumed down event never reaches a window, so the platform does not synthesize key repeats for it.
 * When a press is owned we therefore run the platform repeat timing ourselves: a short press toggles the
 * dark screen on release, while holding past [longPressTimeout] switches to repeated volume adjustment
 * until release and never toggles the screen.
 */
internal class VolumePresses(
    private val longPressTimeout: Long = 500L,
    private val repeatDelay: Long = 50L,
    private val schedule: (delayMs: Long, action: () -> Unit) -> Unit = { _, _ -> },
) {
    private data class Press(
        val key: Int,
        val time: Long,
        val owned: Boolean,
        var long: Boolean = false,
        var released: Boolean = false,
    )

    private val presses = mutableMapOf<Pair<Int, Int>, Press>()

    fun handle(
        device: Int,
        key: Int,
        downTime: Long,
        eventTime: Long,
        down: Boolean,
        repeat: Boolean,
        canceled: Boolean,
        eligible: () -> Boolean,
        toggle: () -> Unit,
        volume: (Int) -> Unit = {},
    ): Boolean {
        val id = device to key
        val press = presses[id]
        if (press == null || press.time != downTime) {
            if (!down || repeat) return false
            val owned = eligible()
            val created = Press(key, downTime, owned)
            presses[id] = created
            if (owned) {
                schedule(longPressTimeout) { repeatWhileHeld(id, created, volume) }
            }
            return owned
        }
        if (press.released) return press.owned
        if (down) return press.owned

        press.released = true
        if (!press.owned) return false
        if (canceled) return true
        if (press.long) return true
        // The timer can lose a race with a key-up delivered right at the threshold.
        if (eventTime - press.time >= longPressTimeout) {
            press.long = true
            volume(press.key)
        } else if (eligible()) {
            toggle()
        }
        return true
    }

    private fun repeatWhileHeld(id: Pair<Int, Int>, press: Press, volume: (Int) -> Unit) {
        if (press.released || !press.owned || presses[id] !== press) return
        press.long = true
        volume(press.key)
        schedule(repeatDelay) { repeatWhileHeld(id, press, volume) }
    }

    /** Stop any held press that is still generating volume repeats. */
    fun cancel() {
        presses.values.forEach { it.released = true }
        presses.clear()
    }
}
