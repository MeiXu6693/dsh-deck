package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CompletableDeferred

/**
 * 手机控制权的唯一真相源。
 *
 * 词表（与 docs/design/specs/2026-12-09-phone-control.md 一致）：
 *  lease    设备执行权：owner / depth / turn / paused
 *  waiting  排队会话（先来先得，永不超时）
 *  runGate  本次运行能不能自动操作：Automatic / Requesting / Manual
 *  handoff  有没有一个等用户处理的具体请求：null / waiting / handedOver(problem?)
 *
 * 租约与接管逻辑互斥、身份保留：handoff 处于 handedOver 时 lease.paused=true，
 * 任何人都拿不到执行权（含 owner 自己），交还成功后原 owner 直接恢复。
 * 本类不碰 Android API；动作（挪 App、浮窗）由上层命令门面执行。
 */
class PhoneControl(
    private val alive: (String) -> Boolean = { true },
) {
    enum class RunGate { Automatic, Requesting, Manual }
    enum class HandoffPhase { Waiting, HandedOver }
    enum class HandoffProblem { MoveToMainFailed, MoveBackFailed, WebBusy }

    data class Lease(val owner: String?, val depth: Int, val turn: String?, val paused: Boolean)

    data class Handoff(
        val key: String,
        val session: String,
        val callId: String,
        val phase: HandoffPhase,
        val since: Long,
        val problem: HandoffProblem?,
    )

    data class Snapshot(
        val lease: Lease,
        val waiting: List<String>,
        val runGate: RunGate,
        val runGates: Map<String, RunGate>,
        val handoff: Handoff?,
    ) {
        val automatic: Boolean
            get() = runGate == RunGate.Automatic && handoff?.phase != HandoffPhase.HandedOver
        val paused: Boolean get() = lease.paused
    }

    private val lock = Any()
    private var owner: String? = null
    private var depth = 0
    private var turn: String? = null
    private var turnGeneration: Long = 0L
    private val waiters = LinkedHashMap<String, CompletableDeferred<Unit>>()
    /** 每个 run 自己的闸门：只挡**别人**，不挡自己（原有语义）。 */
    private val runGates = LinkedHashMap<String, RunGate>()
    private var handoff: Handoff? = null
    private val listeners = LinkedHashSet<(Snapshot) -> Unit>()

    fun onChange(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.add(listener); listener(snapshot()) }
    }

    fun offChange(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            lease = Lease(owner, depth, turn, handoff?.phase == HandoffPhase.HandedOver),
            waiting = waiters.keys.toList(),
            runGate = runGates[owner] ?: RunGate.Automatic,
            runGates = runGates.toMap(),
            handoff = handoff,
        )
    }

    fun owner(): String? = synchronized(lock) { owner }
    fun waiting(): List<String> = synchronized(lock) { waiters.keys.toList() }

    private fun publish() {
        val targets = synchronized(lock) { listeners.toList() }
        val snap = snapshot()
        targets.forEach { runCatching { it(snap) } }
    }

    private fun reclaim(wire: String) {
        val current = owner ?: return
        // Web reserves the turn before the first tools/call creates a TaskRun.
        // Only releaseTurn, settle, host disposal or explicit takeover can end it.
        if (current == wire || turn != null || alive(current)) return
        owner = null
        depth = 0
        turn = null
        turnGeneration = 0L
    }

    private fun canClaim(wire: String): Boolean {
        // 接管期间所有人都别动；否则只被**别的** run 的手动控制挡住。
        if (handoff?.phase == HandoffPhase.HandedOver) return false
        if (runGates.any { (owner, gate) -> owner != wire && gate != RunGate.Automatic }) return false
        val current = owner ?: return true
        return current == wire
    }

    fun claim(wire: String): AutoCloseable? {
        val acquired = synchronized(lock) {
            reclaim(wire)
            if (!canClaim(wire)) return null
            owner = wire
            depth++
            true
        }
        publish()
        return AutoCloseable {
            val freed = synchronized(lock) {
                if (owner != wire) false
                else if (--depth <= 0 && turn == null) { depth = 0; owner = null; true } else false
            }
            if (freed) wake()
            publish()
        }
    }

    fun turn(wire: String, token: String, acquire: Boolean): Boolean =
        turn(wire, token, 0L, acquire)

    fun turn(wire: String, token: String, generation: Long, acquire: Boolean): Boolean {
        val changed = synchronized(lock) {
            if (acquire) {
                reclaim(wire)
                if (!canClaim(wire)) return false
                if (turn != null && (turn != token || turnGeneration != generation)) return false
                owner = wire
                turn = token
                turnGeneration = generation
                true
            } else if (owner == wire && turn == token) {
                turn = null
                turnGeneration = 0L
                if (depth <= 0) { owner = null; true } else true
            } else false
        }
        publish()
        return changed
    }

    /** Re-check that the same wire, turn token and settings generation still owns the device. */
    fun owns(wire: String, token: String, generation: Long): Boolean = synchronized(lock) {
        if (owner != wire || turn != token || turnGeneration != generation) return false
        if (handoff?.phase == HandoffPhase.HandedOver) return false
        canClaim(wire)
    }

    fun releaseHost(prefix: String) {
        synchronized(lock) {
            if (owner?.startsWith(prefix) != true) return
            turn = null
            turnGeneration = 0L
            if (depth <= 0) owner = null
        }
        wake()
        publish()
    }

    suspend fun await(wire: String, prompt: () -> Unit): AutoCloseable? {
        while (true) {
            claim(wire)?.let { return it }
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

    fun grantTakeover(wire: String) {
        synchronized(lock) { if (owner != null && owner != wire) { owner = null; depth = 0; turn = null; turnGeneration = 0L } }
        wake()
        publish()
    }

    fun preempt(by: String): Boolean {
        val gate = synchronized(lock) {
            if (owner == by) return false
            owner = by
            depth = 0
            turn = null
            turnGeneration = 0L
            waiters.remove(by)
        }
        // 只放行被抬上来的这个会话，其他等待者继续等（避免空转）。
        gate?.complete(Unit)
        publish()
        return true
    }

    fun settle(wire: String): Boolean {
        val freed = synchronized(lock) {
            if (owner != wire) return false
            owner = null
            depth = 0
            turn = null
            turnGeneration = 0L
            waiters.remove(wire)
            true
        }
        wake()
        publish()
        return freed
    }

    /** 运行闸门相变化（按 run）。 */
    fun setRunGate(wire: String, phase: RunGate) {
        synchronized(lock) {
            if (phase == RunGate.Automatic) runGates.remove(wire) else runGates[wire] = phase
        }
        publish()
    }

    fun clearRunGate(wire: String) {
        synchronized(lock) { runGates.remove(wire) }
        publish()
    }

    /** 打开一次接管等待：null → waiting。 */
    fun openHandoff(key: String, session: String, callId: String, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            handoff = Handoff(key, session, callId, HandoffPhase.Waiting, now, null)
        }
        publish()
    }

    /** 界面已交到用户手上：waiting → handedOver（lease 进入 paused）。 */
    fun confirmHandoff(key: String) {
        synchronized(lock) {
            val current = handoff ?: return
            if (current.key != key || current.phase != HandoffPhase.Waiting) return
            handoff = current.copy(phase = HandoffPhase.HandedOver, problem = null)
        }
        publish()
    }

    /** 交还失败：保持 handedOver，只记录原因，按钮仍可点（重试）。 */
    fun failHandoff(key: String, problem: HandoffProblem) {
        synchronized(lock) {
            val current = handoff ?: return
            if (current.key != key || current.phase != HandoffPhase.HandedOver) return
            handoff = current.copy(problem = problem)
        }
        publish()
    }

    /** 只清掉属于这个会话的接管（run 结束兜底）。 */
    fun clearHandoffFor(session: String) {
        synchronized(lock) {
            if (handoff?.session != session) return
            handoff = null
        }
        wake()
        publish()
    }

    /** 用户交还/跳过后清空；paused 随之解除，原 owner 恢复。 */
    fun clearHandoff() {
        synchronized(lock) { if (handoff == null) return else handoff = null }
        wake()
        publish()
    }

    private fun wake() {
        val gates = synchronized(lock) { waiters.values.toList() }
        gates.forEach { it.complete(Unit) }
    }
}