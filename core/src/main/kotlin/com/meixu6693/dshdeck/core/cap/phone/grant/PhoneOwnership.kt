package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CompletableDeferred

/** 租约快照：谁占着手机、谁在等。只用于展示与日志，不参与换手判定。 */
data class LeaseState(val owner: String?, val depth: Int, val waiting: List<String>)

/**
 * 手机归属：同一时刻只归一个 DSH 会话。
 * 别的会话要用就挂起等待（无超时），换手只有两条路：占用者释放，或用户点「强行接管」。
 */
class PhoneOwnership(
    private val blocked: (String) -> Boolean = { false },
    /** 占用者的回合还活着吗。已经结束/崩溃的会话不该无限占着手机。 */
    private val alive: (String) -> Boolean = { true },
) {
    private val lock = Any()
    private var owner: String? = null
    private var depth = 0
    private var turn: String? = null
    private val waiters = LinkedHashMap<String, CompletableDeferred<Unit>>()

    fun owner(): String? = synchronized(lock) { owner }

    /** 正在等手机的会话（接线用：Web 卡片只知道 DSH 会话 id）。 */
    fun waiting(): List<String> = synchronized(lock) { waiters.keys.toList() }

    /** 占用者的 run 已经没了就把它清掉，返回清掉的是不是它。 */
    private fun reclaim(wire: String) {
        val current = owner ?: return
        if (current == wire || alive(current)) return
        owner = null
        depth = 0
        turn = null
    }

    /** 拿手机；被别的会话占着、或当前被手动控制挡住时返回 null。 */
    fun claim(wire: String): AutoCloseable? = synchronized(lock) {
        reclaim(wire)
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
                reclaim(wire)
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

    /** 租约快照：谁占着、谁在等。只读，不参与换手判定。 */
    fun state(): LeaseState = synchronized(lock) {
        LeaseState(owner = owner, depth = depth, waiting = waiters.keys.toList())
    }

    /**
     * 用户点了「强行接管」：把 [by] 直接抬成占用者，原占用者不再持有手机。
     * 原占用者不会被踢出正在执行的调用；它的**下一次** claim 会拿到 null，
     * 从而进入和普通等待者完全一样的 [await] 阻塞。
     */
    fun preempt(by: String): Boolean {
        val gate = synchronized(lock) {
            if (owner == by) return false
            owner = by
            depth = 0
            turn = null
            waiters.remove(by)
        }
        wake()
        gate?.complete(Unit)
        return true
    }

    /** 会话真的结束了：不等 depth 归零，立刻放掉手机并唤醒队首。 */
    fun settle(wire: String): Boolean {
        val released = synchronized(lock) {
            if (owner != wire) return false
            owner = null
            depth = 0
            turn = null
            true
        }
        if (released) wake()
        return released
    }

    private fun wake() {
        val gates = synchronized(lock) { waiters.values.toList() }
        gates.forEach { it.complete(Unit) }
    }
}