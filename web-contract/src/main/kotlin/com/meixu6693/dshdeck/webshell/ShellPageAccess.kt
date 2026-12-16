package com.meixu6693.dshdeck.webshell

/** Navigation is serialized on the UI thread. JS calls can only observe the active ticket. */
class ShellPageAccess {
    @Volatile var ticket: Any? = null
        private set
    private var expected: String? = null
    val allowed: Boolean get() = ticket != null

    fun accepts(candidate: Any?): Boolean = candidate != null && candidate === ticket

    fun revoke() {
        ticket = null
        expected = null
    }

    fun begin(origin: String) {
        revoke()
        expected = origin
    }

    fun commit(callbackUrl: String?, currentUrl: String?): Boolean {
        val target = expected ?: return false
        if (ShellOrigin.parse(callbackUrl)?.origin != target || ShellOrigin.parse(currentUrl)?.origin != target) {
            return false
        }
        if (ticket == null) ticket = Any()
        return true
    }
}
