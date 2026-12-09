package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CompletableDeferred

/**
 * 「谁在控制手机」的单一真相源。
 *
 * 三层原来各有一份状态（设备租约 PhoneOwnership、手动控制 ManualControl、接管 Takeover），
 * 这里收敛成一台机器：
 *  - [lease] 设备归谁（owner / turn token / 排队）
 *  - [manual] 本次运行的自动/手动相（Automatic / Requesting / Manual）
 *  - [takeover] App 是否已交到用户手上（None / Waiting / HandedOver）
 *
 * 上层（通知、副屏、插件）只读 [snapshot]，不再各自推断。本类不碰 Android API。
 */
class PhoneControl(
    /** 占用者还活着吗；已经结束的会话不该一直占着手机。 */
    private val alive: (String) -> Boolean = { true },
    /** 当前是否被手动控制挡住（ManualControl.Requesting/Manual）。 */
    private val blocked: (String) -> Boolean = { false },
) {
    enum class Manual { Automatic, Requesting, Manual }
    enum class Takeover { None, Waiting, HandedOver }

    data class TakeoverInfo(val key: String, val session: String, val since: Long)

    data class Snapshot(
        val owner: String?,
        val depth: Int,
        val turn: String?,
        val waiting: List<String>,
        val manual: Manual,
        val manualSession: String?,
        val takeover: Takeover,
        val takeoverInfo: TakeoverInfo?,
    ) {
        /** 手机现在能不能被自动操作。 */
        val automatic: Boolean get() = manual == Manual.Automatic && takeover != Takeover.HandedOver
    }

    private val lock = Any()
    private var owner: String? = null
    private var depth = 0
    private var turn: String? = null
    private val waiters = LinkedHashMap<String, CompletableDeferred<Unit>>()
    private var manual = Manual.Automatic
    private var manualSession: String? = null
    private var takeover = Takeover.None
    private var takeoverInfo: TakeoverInfo? = null
    private val listeners = LinkedHashSet<(Snapshot) -> Unit>()

    fun onChange(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.add(listener); listener(snapshot()) }
    }

    fun offChange(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    private fun publish() {
        val targets = synchronized(lock) { listeners.toList() }
        val snap = snapshot()
        targets.forEach { runCatching { it(snap) } }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(owner, depth, turn, waiters.keys.toList(), manual, manualSession, takeover, takeoverInfo)
    }

    fun owner(): String? = synchronized(lock) { owner }
    fun waiting(): List<String> = synchronized(lock) { waiters.keys.toList() }

    private fun reclaim(wire: String) {
        val current = owner ?: return
        if (current == wire || alive(current)) return
        owner = null
        depth = 0
        turn = null
    }

    /** 拿手机；被占用/被手动控制挡住返回 null。 */
    fun claim(wire: String): AutoCloseable? = synchronized(lock) {
        reclaim(wire)
        val current = owner
        if (current != null && current != wire) return null
        if (blocked(wire)) return null
        owner = wire
        depth++
        val released = AutoCloseable {
            val freed = synchronized(lock) {
                if (owner != wire) false
                else if (--depth <= 0 && turn == null) { depth = 0; owner = null; true } else false
            }
            if (freed) wake()
        }
        released
    }.also { publish() }

    /** 回合令牌：持有期间即使没有正在执行的调用也继续占着手机。 */
    fun turn(wire: String, token: String, acquire: Boolean): Boolean {
        val freed = synchronized(lock) {
            if (acquire) {
                reclaim(wire)
                val current = owner
                if (current != null && current != wire) return false
                if (blocked(wire)) return false
                owner = wire
                turn = token
                false
            } else if (owner == wire && turn == token) {
                turn = null
                if (depth <= 0) { owner = null; true } else false
            } else false
        }
        if (freed) wake()
        publish()
        return true
    }

    fun releaseHost(prefix: String) {
        val freed = synchronized(lock) {
            if (owner?.startsWith(prefix) != true) return
            turn = null
            if (depth <= 0) { owner = null; true } else false
        }
        if (freed) wake()
        publish()
    }

    /** 等手机：拿不到就一直等，每次等待前调用 [prompt] 亮出「强行接管」。 */
    suspend fun await(wire: String, prompt: () -> Unit): AutoCloseable? {
        while (true) {
            val held = claim(wire)
            if (held != null) return held
            prompt()
            val mine = CompletableDeferred<Unit>()
            val gate = synchronized(lock) { waiters.putIfAbsent(wire, mine) ?: mine }
            publish()
            try {
                gate.await()
            } finally {
                synchronized(lock) { if (waiters[wire] === mine) waiters.remove(wire) }
                publish()
            }
        }
    }

    /** 放行某个等待者（不换占用者）。 */
    fun grantTakeover(wire: String) {
        synchronized(lock) { if (owner != null && owner != wire) { owner = null; depth = 0; turn = null } }
        val gate = synchronized(lock) { waiters[wire] } ?: return publish()
        gate.complete(Unit)
        publish()
    }

    /** 强行接管：直接把 [by] 抬成占用者；原占用者下一次 claim 会转等待。 */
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
        publish()
        return true
    }

    /** 会话结束：不等 depth 归零，立刻释放并唤醒队首。 */
    fun settle(wire: String): Boolean {
        val freed = synchronized(lock) {
            if (owner != wire) return false
            owner = null
            depth = 0
            turn = null
            true
        }
        if (freed) wake()
        publish()
        return freed
    }

    /** 手动控制相：Automatic / Requesting / Manual。 */
    fun setManual(session: String?, phase: Manual) {
        synchronized(lock) {
            if (manual == phase && manualSession == session) return
            manual = phase
            manualSession = session
        }
        publish()
    }

    /** 接管相：None / Waiting(key) / HandedOver(key)。 */
    fun setTakeover(session: String?, phase: Takeover, key: String? = null, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val nextInfo = if (phase == Takeover.None || key == null) null else TakeoverInfo(key, session.orEmpty(), now)
            if (takeover == phase && takeoverInfo == nextInfo) return
            takeover = phase
            takeoverInfo = nextInfo
        }
        publish()
    }

    private fun wake() {
        val gates = synchronized(lock) { waiters.values.toList() }
        gates.forEach { it.complete(Unit) }
    }
}