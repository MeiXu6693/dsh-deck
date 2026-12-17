package com.meixu6693.dshdeck.harness

import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class PhoneApp(val packageName: String, val user: Int) {
    val key: String get() = "$packageName@$user"
}

/** Native dispatch permit carried through the existing tool runner and its pacing/screen checks. */
internal class PhoneDispatch(
    val target: PhoneApp?,
    val command: Boolean,
    private val permitted: () -> Boolean,
    private val connected: () -> Boolean,
    private val journal: () -> Boolean,
) : AbstractCoroutineContextElement(Key), ThreadContextElement<PhoneDispatch?> {
    /** Extra ownership re-check (for example Android Use PhoneControl.owns). */
    internal var ownsCheck: () -> Boolean = { true }
    var sent = false
        private set
    var refusal: String? = null
        private set

    fun check(code: String? = null) {
        val error = code ?: when {
            !permitted() || !ownsCheck() -> "phone_permission_changed"
            !connected() -> "phone_connection_lost"
            else -> null
        }
        if (error != null) {
            refusal = error
            throw Refused(error)
        }
    }

    fun checkTarget(packageName: String?, user: Int?, requireForeground: Boolean) {
        check()
        val expected = target
        if (expected == null || packageName == null || packageName != expected.packageName ||
            (user != null && user >= 0 && user != expected.user)
        ) check(if (requireForeground) "phone_target_changed" else "phone_permission_changed")
    }

    fun mark() {
        check()
        if (!sent && !journal()) check("phone_action_journal_unavailable")
        check()
        sent = true
    }

    override fun updateThreadContext(context: CoroutineContext): PhoneDispatch? =
        threadPermit.get().also { threadPermit.set(this) }

    override fun restoreThreadContext(context: CoroutineContext, oldState: PhoneDispatch?) {
        if (oldState == null) threadPermit.remove() else threadPermit.set(oldState)
    }

    class Refused(val code: String) : Exception(code)

    companion object Key : CoroutineContext.Key<PhoneDispatch> {
        private val threadPermit = ThreadLocal<PhoneDispatch>()
        fun currentOnThread(): PhoneDispatch? = threadPermit.get()?.also { it.check() }

        suspend fun current(): PhoneDispatch? = currentCoroutineContext()[Key]?.also {
            currentCoroutineContext().ensureActive()
            it.check()
        }
    }
}
