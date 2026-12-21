package com.meixu6693.dshdeck.webshell

import java.util.UUID

/** Navigation runs on the UI thread. The synchronous bridge reads a single committed ticket. */
class ShellPageAccess {
    private class Ticket(val proof: String)
    @Volatile var ticket: Any? = null
        private set
    private var host: String? = null
    private var proof = ""
    private var navigating = false
    val allowed: Boolean get() = ticket != null

    fun configure(origin: String): String {
        require(ShellOrigin.parse(origin)?.origin == origin)
        revoke()
        host = origin
        proof = UUID.randomUUID().toString()
        return proof
    }

    fun authorized(candidate: String?): Boolean = candidate != null && candidate == (ticket as? Ticket)?.proof
    fun accepts(candidate: Any?): Boolean = candidate != null && candidate === ticket

    fun revoke() {
        ticket = null
        navigating = false
    }

    fun begin(origin: String) {
        revoke()
        navigating = origin == host
    }

    fun commit(callbackUrl: String?, currentUrl: String?): Boolean {
        if (!navigating || ShellOrigin.parse(callbackUrl)?.origin != host ||
            ShellOrigin.parse(currentUrl)?.origin != host) return false
        if (ticket == null) ticket = Ticket(proof)
        return true
    }
}
