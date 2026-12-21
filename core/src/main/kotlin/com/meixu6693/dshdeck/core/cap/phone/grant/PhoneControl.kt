package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CompletableDeferred

/**
 * 手机控制权的唯一真相源。
 *
 * 状态含义
 *  lease    设备执行权：owner / depth / turn / paused
 *  waiting  等待执行权的会话，用户可指定其中一个接管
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
    private var leaseId = 0L
    private var turn: String? = null
    private var turnGeneration: Long = 0L
    private class Waiter {
        val requestId = java.util.UUID.randomUUID().toString()
        val ready = CompletableDeferred<Unit>()
    }
    private val waiters = LinkedHashMap<String, Waiter>()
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

    private fun clearOwner() {
        leaseId++
        owner = null
        depth = 0
        turn = null
        turnGeneration = 0L
    }

    private fun reclaim(wire: String) {
        val current = owner ?: return
        // A Web turn may reserve the device before the first call starts its TaskRun.
        if (current != wire && turn == null && current !in waiters && !alive(current)) clearOwner()
    }

    private fun unblocked(wire: String): Boolean =
        handoff?.phase != HandoffPhase.HandedOver &&
            runGates.none { (run, gate) -> run != wire && gate != RunGate.Automatic }

    private fun canClaim(wire: String) = (owner == null || owner == wire) && unblocked(wire)

    fun claim(wire: String): AutoCloseable? = claim(wire, null)

    private fun claim(wire: String, gate: Waiter?): AutoCloseable? {
        val id = synchronized(lock) {
            if (gate != null && waiters[wire] !== gate) return null
            reclaim(wire)
            if (!canClaim(wire)) return null
            owner = wire
            depth++
            leaseId
        }
        publish()
        var closed = false
        return AutoCloseable {
            val freed = synchronized(lock) {
                if (closed || leaseId != id) return@AutoCloseable
                closed = true
                val release = --depth == 0 && turn == null
                if (release) clearOwner()
                release
            }
            if (freed) wake()
            publish()
        }
    }

    fun turn(wire: String, token: String, acquire: Boolean): Boolean =
        turn(wire, token, 0L, acquire)

    fun turn(wire: String, token: String, generation: Long, acquire: Boolean): Boolean {
        synchronized(lock) {
            if (acquire) {
                reclaim(wire)
                if (!canClaim(wire)) return false
                if (turn != null && (turn != token || turnGeneration != generation)) return false
                owner = wire
                turn = token
                turnGeneration = generation
            } else {
                if (owner != wire || turn != token) return false
                turn = null
                turnGeneration = 0L
                if (depth == 0) clearOwner()
            }
        }
        if (!acquire) wake()
        publish()
        return true
    }

    /** Re-check that the same wire, turn token and settings generation still owns the device. */
    fun owns(wire: String, token: String, generation: Long): Boolean = synchronized(lock) {
        if (owner != wire || turn != token || turnGeneration != generation) return false
        if (handoff?.phase == HandoffPhase.HandedOver) return false
        canClaim(wire)
    }

    fun releaseHost(prefix: String) {
        val cancelled = synchronized(lock) {
            if (owner?.startsWith(prefix) == true) {
                turn = null
                turnGeneration = 0L
                if (depth == 0) clearOwner()
            }
            waiters.keys.filter { it.startsWith(prefix) }.mapNotNull(waiters::remove)
        }
        cancelled.forEach { it.ready.cancel() }
        wake()
        publish()
    }

    suspend fun await(wire: String, prompt: () -> Unit): AutoCloseable? {
        while (true) {
            claim(wire)?.let { return it }
            val gate = Waiter()
            val queued = synchronized(lock) {
                // Register before prompting. A release between claim() and registration
                // must either wake this gate or let us retry without suspending.
                if (canClaim(wire)) false else {
                    if (waiters.putIfAbsent(wire, gate) != null) return null
                    true
                }
            }
            if (!queued) continue
            try {
                publish()
                prompt()
                gate.ready.await()
                claim(wire, gate)?.let { return it }
                if (synchronized(lock) { waiters[wire] !== gate }) return null
            } finally {
                val freed = synchronized(lock) {
                    // A cancelled waiter may already have been selected for takeover.
                    val reserved = waiters.remove(wire, gate) && owner == wire && depth == 0 && turn == null
                    if (reserved) clearOwner()
                    reserved
                }
                if (freed) wake()
                publish()
            }
        }
    }

    private fun eligible(wire: String): Waiter? =
        waiters[wire]?.takeIf { owner != null && owner != wire && !it.ready.isCompleted && unblocked(wire) }

    fun takeoverId(wire: String): String? = synchronized(lock) { eligible(wire)?.requestId }

    fun preempt(by: String, requestId: String): Boolean {
        val gate = synchronized(lock) {
            val selected = eligible(by)?.takeIf { it.requestId == requestId } ?: return false
            clearOwner()
            owner = by
            selected
        }
        gate.ready.complete(Unit)
        publish()
        return true
    }

    fun settle(wire: String): Boolean {
        val gate = synchronized(lock) {
            val pending = waiters.remove(wire)
            if (owner == wire) clearOwner() else if (pending == null) return false
            pending
        }
        gate?.ready?.cancel()
        wake()
        publish()
        return true
    }

    /** 运行闸门相变化（按 run）。 */
    fun setRunGate(wire: String, phase: RunGate) {
        synchronized(lock) {
            if (phase == RunGate.Automatic) runGates.remove(wire) else runGates[wire] = phase
        }
        if (phase == RunGate.Automatic) wake()
        publish()
    }

    fun clearRunGate(wire: String) = setRunGate(wire, RunGate.Automatic)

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
        val gates = synchronized(lock) { waiters.filterKeys(::canClaim).values.toList() }
        gates.forEach { it.ready.complete(Unit) }
    }
}