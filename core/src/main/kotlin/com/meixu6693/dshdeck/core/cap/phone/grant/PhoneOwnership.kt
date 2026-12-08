package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CompletableDeferred

/**
 * 手机归属：同一时刻只归一个 DSH 会话。
 * 别的会话要用就挂起等待（无超时），换手只有两条路：占用者释放，或用户点「强行接管」。
 */
class PhoneOwnership(private val blocked: (String) -> Boolean = { false }) {
    private val lock = Any()
    private var owner: String? = null
    private var depth = 0
    private var turn: String? = null
    private val waiters = LinkedHashMap<String, CompletableDeferred<Unit>>()

    fun owner(): String? = synchronized(lock) { owner }

    /** 正在等手机的会话（接线用：Web 卡片只知道 DSH 会话 id）。 */
    fun waiting(): List<String> = synchronized(lock) { waiters.keys.toList() }

    /** 拿手机；被别的会话占着、或当前被手动控制挡住时返回 null。 */
    fun claim(wire: String): AutoCloseable? = synchronized(lock) {
        val current = owner
        if (current != null && current != wire) return null
        if (blocked(wire)) return null
        owner = wire
        depth++
        AutoCloseable {
            val released = synchronized(lock) {
                if (owner != wire) false
                else if (--depth <= 0 && turn == null) {
                    depth = 0
                    owner = null
                    true
                } else false
            }
            if (released) wake()
        }
    }

    /** 会话的回合令牌：持有期间即使没有正在执行的调用，也继续占着手机。 */
    fun turn(wire: String, token: String, acquire: Boolean): Boolean {
        val released = synchronized(lock) {
            if (acquire) {
                val claim = claim(wire) ?: return false
                turn = token
                claim.close()
                false
            } else if (owner == wire && turn == token) {
                turn = null
                if (depth == 0) {
                    owner = null
                    true
                } else false
            } else false
        }
        if (released) wake()
        return true
    }

    fun releaseHost(prefix: String) {
        val released = synchronized(lock) {
            if (owner?.startsWith(prefix) != true) return
            turn = null
            if (depth == 0) {
                owner = null
                true
            } else false
        }
        if (released) wake()
    }

    /** 等手机：拿不到就一直等，每次等待前调用 [prompt] 让界面亮出「强行接管」。 */
    suspend fun await(wire: String, prompt: () -> Unit): AutoCloseable? {
        while (true) {
            claim(wire)?.let { return it }
            prompt()
            val mine = CompletableDeferred<Unit>()
            val gate = synchronized(lock) { waiters.putIfAbsent(wire, mine) ?: mine }
            try {
                gate.await()
            } finally {
                synchronized(lock) { if (waiters[wire] === mine) waiters.remove(wire) }
            }
        }
    }

    /** 用户点了「强行接管」：把占用者踢下台，放行这个会话。 */
    fun grantTakeover(wire: String) {
        synchronized(lock) {
            if (owner != null && owner != wire) {
                owner = null
                depth = 0
                turn = null
            }
        }
        val gate = synchronized(lock) { waiters[wire] } ?: return
        gate.complete(Unit)
    }

    private fun wake() {
        val gates = synchronized(lock) { waiters.values.toList() }
        gates.forEach { it.complete(Unit) }
    }
}