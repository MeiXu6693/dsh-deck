package com.meixu6693.dshdeck.core.cap.phone.grant

/** 租约快照：谁占着手机、谁在等。只用于展示与日志，不参与换手判定。 */
data class LeaseState(val owner: String?, val depth: Int, val waiting: List<String>)

/**
 * 手机归属的兼容外壳：真正的状态在 [PhoneControl]，这里只保留旧 API。
 * 新代码请直接用 [PhoneControl] 和它的 snapshot()。
 */
class PhoneOwnership(
    /** 占用者的回合还活着吗。已经结束/崩溃的会话不该无限占着手机。 */
    private val alive: (String) -> Boolean = { true },
) {
    val control = PhoneControl(alive = alive)

    fun owner(): String? = control.owner()

    fun waiting(): List<String> = control.waiting()

    fun claim(wire: String): AutoCloseable? = control.claim(wire)

    fun turn(wire: String, token: String, acquire: Boolean): Boolean = control.turn(wire, token, acquire)

    fun turn(wire: String, token: String, generation: Long, acquire: Boolean): Boolean = control.turn(wire, token, generation, acquire)

    fun owns(wire: String, token: String, generation: Long): Boolean = control.owns(wire, token, generation)

    fun releaseHost(prefix: String) = control.releaseHost(prefix)

    suspend fun await(wire: String, prompt: () -> Unit): AutoCloseable? = control.await(wire, prompt)

    fun grantTakeover(wire: String) = control.grantTakeover(wire)

    fun preempt(by: String): Boolean = control.preempt(by)

    fun settle(wire: String): Boolean = control.settle(wire)

    fun state(): LeaseState = control.snapshot().let { LeaseState(it.lease.owner, it.lease.depth, it.waiting) }
}